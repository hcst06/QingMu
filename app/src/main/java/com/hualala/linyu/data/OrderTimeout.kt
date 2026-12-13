package com.hualala.linyu.data

import com.hualala.linyu.model.ActiveOrder

/** 只有新开的订单才设定截止时间。恢复订单时直接读取原时间，不能重置倒计时。 */
internal object OrderTimeout {
    const val POLL_MS = 15_000L
    private const val RETRY_MS = 30_000L
    private const val MAX_ATTEMPTS = 3

    /** 只使用开水响应明确返回的自动关停秒数，缺省或无效时不设应用时限。 */
    fun deadlineMs(startedAtMs: Long, deviceSeconds: Int?): Long {
        if (startedAtMs <= 0 || deviceSeconds == null || deviceSeconds <= 0) return 0
        return startedAtMs + deviceSeconds * 1_000L
    }

    /** 0 表示没有定时，-1 表示已到期但未确认停水。最后不足一秒仍显示 1。 */
    fun remainingSeconds(deadlineMs: Long, nowMs: Long): Int = when {
        deadlineMs <= 0 -> 0
        nowMs >= deadlineMs -> -1
        else -> ((deadlineMs - nowMs + 999) / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** 到期时直接尝试。失败退避，超过上限后只查单，保留手动停水。 */
    fun watchDelayMs(order: ActiveOrder, deadlineMs: Long, nowMs: Long): Long {
        if (deadlineMs <= 0 || order.stopAttempts >= MAX_ATTEMPTS) return POLL_MS
        val retryAt = if (order.stopAttempts == 0) 0 else order.lastStopAttemptMs + RETRY_MS
        return (maxOf(deadlineMs, retryAt) - nowMs).coerceIn(0L, POLL_MS)
    }
}
