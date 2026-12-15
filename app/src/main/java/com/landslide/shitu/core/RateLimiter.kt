package com.landslide.shitu.core

/**
 * 跨轮共享的「每分钟最多搬 N 张」滑动窗口。
 *
 * 单轮的 RateLimiter 每次都会重建，所以分钟窗口必须独立出来、由应用层持有并传给每一轮；
 * 否则「每分钟上限」只能在单轮内生效，下一轮窗口又是空的（等于没有这个限制）。
 * 窗口本身带同步：手动「立即运行」与后台调度即使短暂重叠，也不会把计数写乱。
 */
class MinuteWindow {
    private val recent = ArrayDeque<Long>()

    /** t 为毫秒（单调时钟）。允许则记下这一次并返回 true；超限返回 false 且不记录。 */
    @Synchronized
    fun tryAcquire(t: Long, maxPerMinute: Int): Boolean {
        while (recent.isNotEmpty() && t - recent.first() >= 60_000) recent.removeFirst()
        if (recent.size >= maxPerMinute) return false
        recent.addLast(t)
        return true
    }

    @Synchronized
    fun clear() = recent.clear()
}

/**
 * 三重限速闸门（规格 §9.4）：单轮数量、单轮时长、每分钟数量。
 * t 单位为毫秒（单调时钟）。任一触发即返回 false，本轮结束。
 *
 * @param minuteWindow 跨轮共享的分钟窗口；不传时使用本次限速器自己的窗口（方便单测）。
 */
class RateLimiter(
    private val maxPerRun: Int,
    private val maxPerMinute: Int,
    private val maxRunMillis: Long,
    private val minuteWindow: MinuteWindow = MinuteWindow(),
) {
    private var runStart = -1L
    private var runCount = 0

    fun tryAcquire(t: Long): Boolean {
        if (runStart < 0) {
            runStart = t
            runCount = 0
        }
        if (t - runStart > maxRunMillis) return false
        if (runCount >= maxPerRun) return false
        if (!minuteWindow.tryAcquire(t, maxPerMinute)) return false
        runCount++
        return true
    }

    fun endRun() {
        runStart = -1L
        runCount = 0
    }
}
