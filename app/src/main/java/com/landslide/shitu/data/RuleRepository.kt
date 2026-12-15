package com.landslide.shitu.data

import com.landslide.shitu.data.db.AppDatabase
import com.landslide.shitu.data.db.ItemEntity
import com.landslide.shitu.data.db.ItemStatus
import com.landslide.shitu.data.db.LogEntity
import com.landslide.shitu.data.db.LogResult
import com.landslide.shitu.data.db.RuleEntity
import com.landslide.shitu.data.db.RuleState

/** 规则 / 条目 / 日志的统一入口；只读写自己的数据库，不做文件操作。 */
class RuleRepository(private val db: AppDatabase) {

    private val ruleDao = db.ruleDao()
    private val itemDao = db.itemDao()
    private val logDao = db.logDao()

    // ---------- 规则 ----------

    suspend fun allRules(): List<RuleEntity> = ruleDao.all()

    suspend fun enabledRules(): List<RuleEntity> = ruleDao.enabledRules()

    suspend fun ruleById(id: Long): RuleEntity? = ruleDao.byId(id)

    suspend fun insertRule(rule: RuleEntity): Long = ruleDao.insert(rule)

    /** 编辑页保存：只写用户能改的字段，不覆盖后台刚更新的统计与运行状态。 */
    suspend fun updateEditable(rule: RuleEntity) = ruleDao.updateEditable(
        id = rule.id,
        name = rule.name,
        srcPath = rule.srcPath,
        includeSubdirs = rule.includeSubdirs,
        maxDepth = rule.maxDepth,
        dstPath = rule.dstPath,
        mode = rule.mode,
        intervalMinutes = rule.intervalMinutes,
        extensions = rule.extensions,
        suffix = rule.suffix,
        contentRename = rule.contentRename,
        dstSubdirApp = rule.dstSubdirApp,
        minAgeDays = rule.minAgeDays,
        minSizeKb = rule.minSizeKb,
        updatedAt = System.currentTimeMillis(),
    )

    /** 启停规则（只改开关相关字段，不拿整份旧对象写回）。 */
    suspend fun setRuleEnabled(id: Long, enabled: Boolean) = ruleDao.setEnabled(
        id = id,
        enabled = enabled,
        state = if (enabled) RuleState.IDLE else RuleState.PAUSED_MANUAL,
        reason = if (enabled) null else "已手动停用",
        now = System.currentTimeMillis(),
    )

    /** 一轮结束后的局部写回；详见 [com.landslide.shitu.data.db.RuleDao.recordRunResult]。 */
    suspend fun recordRunResult(
        id: Long,
        state: RuleState,
        reason: String?,
        lastRunAt: Long,
        lastMoved: Int,
        lastFailed: Int,
        movedDelta: Int,
        failedDelta: Int,
        scanned: Int,
        eligible: Int,
        waiting: Int,
        skipped: Int,
        scanError: String?,
        consecutiveFailures: Int,
        now: Long,
    ) = ruleDao.recordRunResult(
        id = id,
        state = state,
        reason = reason,
        lastRunAt = lastRunAt,
        lastMoved = lastMoved,
        lastFailed = lastFailed,
        movedDelta = movedDelta,
        failedDelta = failedDelta,
        scanned = scanned,
        eligible = eligible,
        waiting = waiting,
        skipped = skipped,
        scanError = scanError,
        consecutiveFailures = consecutiveFailures,
        now = now,
    )

    suspend fun setRuleState(id: Long, state: RuleState, reason: String?) =
        ruleDao.setState(id, state, reason, System.currentTimeMillis())

    suspend fun deleteRule(id: Long) {
        ruleDao.delete(id)
        itemDao.pruneForRule(id)
        logDao.pruneForRule(id)
    }

    /** 删规则前把它的条目与日志抄一份出来，配合 [restoreDeleted] 做「撤销删除」。 */
    suspend fun snapshotForRule(id: Long): Pair<List<ItemEntity>, List<LogEntity>> =
        itemDao.allForRule(id) to logDao.filtered(limit = 100_000, ruleId = id, result = null)

    /** 把 [snapshotForRule] 抄下来的东西原样放回去（连同原来的 id，好让撤回还能认出搬过哪些文件）。 */
    suspend fun restoreDeleted(rule: RuleEntity, snapshot: Pair<List<ItemEntity>, List<LogEntity>>) {
        val (items, logs) = snapshot
        ruleDao.insert(rule)
        items.forEach { itemDao.upsert(it) }
        logs.forEach { logDao.insert(it) }
    }

    // ---------- 条目 ----------

    suspend fun recordItem(item: ItemEntity): Long = itemDao.upsert(item)

    suspend fun item(ruleId: Long, srcPath: String): ItemEntity? = itemDao.find(ruleId, srcPath)

    suspend fun itemById(id: Long): ItemEntity? = itemDao.byId(id)

    suspend fun countItems(ruleId: Long): Int = itemDao.countForRule(ruleId)

    suspend fun recentDone(limit: Int = 200): List<ItemEntity> = itemDao.recentDone(limit)

    suspend fun recentDoneForRule(ruleId: Long, limit: Int = 500): List<ItemEntity> =
        itemDao.recentDoneForRule(ruleId, limit)

    suspend fun deleteItem(id: Long) = itemDao.delete(id)

    /** 最近 7 天失败次数（统计卡用）。 */
    suspend fun countFailedSince(since: Long): Int = itemDao.countFailedSince(since)

    // ---------- 日志 ----------

    suspend fun log(
        result: LogResult,
        ruleId: Long? = null,
        srcPath: String? = null,
        dstPath: String? = null,
        durationMs: Long = 0,
        message: String? = null,
        ts: Long = System.currentTimeMillis(),
    ) = logDao.insert(
        LogEntity(
            ts = ts, ruleId = ruleId, srcPath = srcPath, dstPath = dstPath,
            result = result, durationMs = durationMs, message = message,
        ),
    )

    suspend fun recentLogs(limit: Int = 500): List<LogEntity> = logDao.recent(limit)

    suspend fun filteredLogs(limit: Int, ruleId: Long?, result: LogResult?): List<LogEntity> =
        logDao.filtered(limit, ruleId, result?.name)

    suspend fun logCount(): Int = logDao.count()

    /** 日志页「全部清除」：只删日志记录，规则与图片文件都不动。 */
    suspend fun clearLogs() = logDao.clearAll()

    /**
     * 清空「复制记录」账本时，把复制模式的完成条目也清掉。
     * 这些条目会让「同路径 + 同大小 + 同 mtime 就跳过」的快速判定继续命中，
     * 于是账本都清空了、图片却还是不会重新复制——用户看到的就是"清空没生效"。
     */
    suspend fun clearCopyDoneItems(): Int = itemDao.deleteDoneForCopyRules()

    suspend fun allLogs(limit: Int = 50_000): List<LogEntity> = logDao.recent(limit)

    /** 容量控制（规格 §7）：日志 30 天 / 5 万条先到者为准；SKIPPED 条目 7 天后清理。 */
    suspend fun prune(keepDays: Int, keepCount: Int, now: Long = System.currentTimeMillis()) {
        logDao.pruneBefore(now - keepDays * 24L * 3600_000L)
        logDao.pruneToCount(keepCount)
        itemDao.pruneSkipped(now - 7L * 24 * 3600_000L)
    }
}
