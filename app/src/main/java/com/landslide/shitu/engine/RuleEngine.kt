package com.landslide.shitu.engine

import com.landslide.shitu.core.FileStability
import com.landslide.shitu.core.LoopGuard
import com.landslide.shitu.core.MinuteWindow
import com.landslide.shitu.core.NamePolicy
import com.landslide.shitu.core.RateLimiter
import com.landslide.shitu.core.ScanFilter
import com.landslide.shitu.data.Settings
import com.landslide.shitu.data.db.ItemEntity
import com.landslide.shitu.data.db.ItemStatus
import com.landslide.shitu.data.db.LogResult
import com.landslide.shitu.data.db.Mode
import com.landslide.shitu.data.db.RuleEntity
import com.landslide.shitu.data.db.RuleState
import com.landslide.shitu.shizuku.FileBridge
import com.landslide.shitu.shizuku.RemoteFile

/**
 * 一轮 Run 的编排（规格 §6.3 / §9.1）：
 * 扫描（时间预算 + 游标分页）→ 过滤 → 按 mtime 升序 → 三重限速 → 单文件事务 → 记账 → 收尾。
 */
class RuleEngine(
    private val bridge: FileBridge,
    private val namePolicy: NamePolicy = NamePolicy(),
    private val settings: Settings,
    private val now: () -> Long = System::currentTimeMillis,
    private val sourceAppLabel: (srcPath: String, ruleName: String) -> String = { _, rule -> rule },
    /**
     * 「写完就搬」：同一个文件两次观察到 size/mtime 都没变就可以搬，不必等满固定稳定期。
     * 为 null（单测默认 / 设置里关掉）时退回"固定稳定期"口径。
     */
    private val stability: FileStability? = null,
    /**
     * 「已经复制过的内容」账本：复制模式的规则靠它跳过重复内容。
     * 为 null 时退回只看目标目录的老口径。
     */
    private val ledger: ContentLedger? = null,
    /**
     * 「每分钟最多搬 N 张」的跨轮窗口。应用层持有同一个窗口并传给每一轮；
     * 不传时本轮自己用一个新的（单测里同一次引擎调用仍能生效）。
     */
    private val minuteWindow: MinuteWindow = MinuteWindow(),
) {
    /** 扫描出口 */
    companion object {
        const val PAGE_SIZE = 500

        /**
         * 目标目录（及其子目录）里的文件一律不当候选。
         *
         * 否则"目标目录在源目录里面"这种配法会把刚搬进去的文件再搬一次：
         * 每轮给同一个文件加一次后缀，名字越滚越长（files/x.png → x_标签.png → x_标签_标签.png …）。
         */
        fun isInside(path: String, dir: String): Boolean =
            dir.isNotEmpty() && (path == dir || path.startsWith("$dir/"))

        /**
         * 目标子目录名：App 显示名可能带 `/`、`:`、换行之类非法字符，直接拼进路径会建出奇怪的目录或失败。
         * 统一替换成 `_`，并按 code point 截断（避免把 emoji 的代理对切成半个字符）。
         */
        fun safeDirName(label: String): String {
            // 先去掉首尾空白（App 名里偶尔带换行/制表符），再替换中间的非法字符；
            // 如果先替换，首尾的制表符会变成 "_"，trim 掉不掉。
            val trimmed = label.trim()
            if (trimmed.isEmpty()) return "app"
            val cleaned = trimmed.map { ch ->
                if (ch.code < 0x20 || ch in "/\\:*?\"<>|") '_' else ch
            }.joinToString("")
            if (cleaned.codePointCount(0, cleaned.length) <= 40) return cleaned
            return cleaned.substring(0, cleaned.offsetByCodePoints(0, 40))
        }
    }

    var lastState: RuleState = RuleState.IDLE
        private set

    data class RunResult(
        val scanned: Int = 0,
        /** 符合扩展名/大小/天数/不在目标目录这些条件的文件数（含还没过稳定期的） */
        val eligible: Int = 0,
        val moved: Int = 0,
        val failed: Int = 0,
        val skipped: Int = 0,
        /** 命中白名单、但还没过稳定期（正在写入）的文件数；为 0 时不需要很快重查。 */
        val waiting: Int = 0,
        val loopSuspected: Boolean = false,
        val error: String? = null,
        val durationMs: Long = 0,
    )

    /** 记账出口；由 ShituApp 用 RuleRepository 适配，单测可不传。 */
    interface Recorder {
        suspend fun onItem(item: ItemEntity)

        suspend fun onLog(
            result: LogResult,
            ruleId: Long?,
            srcPath: String?,
            dstPath: String?,
            durationMs: Long,
            message: String?,
        )
    }

    suspend fun runOnce(rule: RuleEntity, guard: LoopGuard, recorder: Recorder? = null): RunResult {
        val t0 = now()
        val led = ledger
        val filter = ScanFilter(
            extensions = rule.extensions.split(',').toSet(),
            stableSeconds = settings.stableSec,
            maxAgeDays = rule.minAgeDays,
            minSizeKb = rule.minSizeKb,
        )
        val limiter = RateLimiter(
            settings.maxPerRun,
            settings.maxPerMinute,
            settings.maxRunSec * 1000L,
            minuteWindow,
        )
        val executor = TransferExecutor(bridge, namePolicy)
        val srcRoot = rule.srcPath.trimEnd('/')

        // ---- 1) 扫描（迭代 DFS + 游标分页，受时间预算约束）----
        val candidates = ArrayList<RemoteFile>()
        var scanned = 0
        var waiting = 0
        var scanError: String? = null
        val deadline = t0 + settings.scanBudgetSec * 1000L
        val dstRoot = rule.dstPath.trimEnd('/')
        var after: String? = null
        try {
            do {
                val page = bridge.list(srcRoot, rule.includeSubdirs, rule.maxDepth ?: 0, PAGE_SIZE, after)
                if (page.isEmpty()) break
                scanned += page.size
                after = page.last().path
                // 逐个分类：能搬的进候选；命中白名单但还没写完的只计数（快速检测据此安排重查）；
                // 扩展名/大小/天数不符、或在目标目录里的，直接不关心。
                val t = now()
                for (f in page) {
                    if (!filter.matches(f, t) || isInside(f.path, dstRoot)) continue
                    val stable = filter.isStable(f, t) ||
                        (settings.settleDetect &&
                            stability?.settled(f.path, f.size, f.mtimeMillis, t) == true)
                    if (stable) candidates += f else waiting++
                }
            } while (page.size == PAGE_SIZE && now() < deadline)
        } catch (t: Throwable) {
            scanError = "扫描失败：${t.message}"
            recorder?.onLog(LogResult.INFO, rule.id, srcRoot, null, 0, scanError)
        }

        // ---- 2) 排序（老的先搬）→ 3) 限速执行 ----
        var moved = 0
        var failed = 0
        var skipped = 0
        var loop = false

        for (src in candidates.sortedBy { it.mtimeMillis }) {
            // 这个源文件以前已经成功搬走/复制过（同规则 + 同路径 + 同大小 + 同 mtime）→ 静默跳过。
            // 放在算内容指纹之前：复制模式的源文件会一直留在原地、每轮都被重扫，
            // 不先挡掉就要每次重算一遍 SHA-256。
            // 也放在限额之前：跳过不是搬运，不该占掉单轮的搬运配额（否则大目录里新图永远轮不到）。
            // 跳过只计数，不写日志、不写条目。
            val handled = rule.mode == Mode.COPY && led != null && runCatching {
                led.handledBefore(rule.id, src.path, src.size, src.mtimeMillis)
            }.getOrDefault(false)
            if (handled) {
                skipped++
                continue
            }

            if (!limiter.tryAcquire(now())) break
            val fileStart = now()

            val appLabel = sourceAppLabel(src.path, rule.name)
            val tag = com.landslide.shitu.core.AppLabel.expandSuffix(rule.suffix, appLabel)
            // 「目标按 App 分子目录」：DCIM/起点读书/…；App 名取不到就退回原目标目录
            val dstDir = if (rule.dstSubdirApp && appLabel.isNotBlank()) {
                rule.dstPath.trimEnd('/') + "/" + safeDirName(appLabel)
            } else {
                rule.dstPath
            }
            // 复制模式要按内容查重、开了「按内容命名」也要用，故这两种情况都算一次内容指纹；
            // 算不出来（极少数）就退回原名 / 不做查重，绝不因此不搬。
            val needFingerprint = rule.contentRename || (rule.mode == Mode.COPY && led != null)
            val fingerprint = if (needFingerprint) {
                val got = runCatching { bridge.contentName(src.path) }
                val name = got.getOrDefault("")
                if (name.isBlank()) {
                    val why = got.exceptionOrNull()?.message ?: "算不出内容编号"
                    recorder?.onLog(
                        LogResult.INFO, rule.id, src.path, null, 0,
                        if (rule.contentRename) "按内容命名失败，这次用原名（$why）"
                        else "算不出内容编号，这次不做去重（$why）",
                    )
                }
                name.ifBlank { null }
            } else {
                null
            }

            // 复制模式：这份内容以前复制过 → 跳过。
            // 与"它现在还在不在目标目录、被你移到了哪里、有没有改名"全都无关。
            // 跳过对用户没有信息量（源目录每轮重扫都会命中），只计数，不再往日志/条目表里塞记录。
            if (rule.mode == Mode.COPY && led != null && fingerprint != null &&
                runCatching { led.seen(fingerprint) }.getOrDefault(false)
            ) {
                skipped++
                continue
            }

            val item = executor.transfer(
                src = src,
                srcPath = src.path,
                dstDir = dstDir,
                suffixTag = tag,
                mode = rule.mode,
                ruleId = rule.id,
                now = fileStart,
                contentBase = if (rule.contentRename) fingerprint else null,
            )
            val cost = now() - fileStart
            when (item.status) {
                ItemStatus.MOVED, ItemStatus.COPIED -> {
                    recorder?.onItem(item)
                    moved++
                    recorder?.onLog(
                        if (item.status == ItemStatus.MOVED) LogResult.MOVED else LogResult.COPIED,
                        rule.id, src.path, item.dstPath, cost, item.lastError,
                    )
                    // 复制成功就记账：以后再遇到同一份内容（任何规则、任何源目录）都不再复制
                    if (item.status == ItemStatus.COPIED && led != null && fingerprint != null) {
                        runCatching { led.remember(fingerprint, rule.id, item.dstPath, fileStart) }
                    }
                    if (guard.record(src.name, fileStart)) loop = true
                }
                ItemStatus.SKIPPED -> {
                    // 目标里已经有同内容文件 = 什么都没变。跳过不是结果，不写日志、不写条目，只计数。
                    skipped++
                }
                ItemStatus.FAILED -> {
                    recorder?.onItem(item)
                    failed++
                    recorder?.onLog(LogResult.FAILED, rule.id, src.path, item.dstPath, cost, item.lastError)
                }
                else -> recorder?.onItem(item)
            }
            if (loop) break
        }
        limiter.endRun()

        lastState = if (loop) RuleState.PAUSED_LOOP else RuleState.IDLE
        return RunResult(
            scanned = scanned,
            eligible = candidates.size + waiting,
            moved = moved,
            failed = failed,
            skipped = skipped,
            waiting = waiting,
            loopSuspected = loop,
            error = scanError,
            durationMs = now() - t0,
        )
    }
}
