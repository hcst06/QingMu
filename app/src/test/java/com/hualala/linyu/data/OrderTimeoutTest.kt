package com.hualala.linyu.data

import com.hualala.linyu.model.ActiveOrder
import org.junit.Assert.*
import org.junit.Test

class OrderTimeoutTest {
    private val order = ActiveOrder("S", "O", "浴室", "test", "", 5.0)

    @Test fun onlyPositiveSecondsFromTheMeterSetADeadline() {
        val start = 1_000L
        assertEquals(601_000L, OrderTimeout.deadlineMs(start, 600))
        assertEquals(3_601_000L, OrderTimeout.deadlineMs(start, 3_600))
        assertEquals(0L, OrderTimeout.deadlineMs(start, null))
        assertEquals(0L, OrderTimeout.deadlineMs(start, 0))
        assertEquals(0L, OrderTimeout.deadlineMs(start, -1))
        assertEquals(0L, OrderTimeout.deadlineMs(0L, 600))
    }

    @Test fun bluetoothResponseHasNoImplicitTimeLimit() {
        val gson = com.google.gson.Gson()
        fun read(json: String) = gson.fromJson(json, com.hualala.linyu.model.BleDownRateData::class.java)
        assertNull(read("{}").autoDisConTime)
        assertEquals(900, read("""{"autoDisConTime":900}""").autoDisConTime)
    }

    @Test fun countdownDistinguishesDisabledLastMillisecondAndOverdue() {
        assertEquals(0, OrderTimeout.remainingSeconds(0, 2_000))
        assertEquals(2, OrderTimeout.remainingSeconds(3_001, 2_000))
        assertEquals(1, OrderTimeout.remainingSeconds(2_001, 2_000))
        assertEquals(-1, OrderTimeout.remainingSeconds(2_000, 2_000))
        assertEquals(-1, OrderTimeout.remainingSeconds(1_000, 2_000))
    }

    @Test fun watcherWaitsOnlyUntilTheDeadlineAndRestartsOverdueImmediately() {
        assertEquals(15_000L, OrderTimeout.watchDelayMs(order, 0, 2_000))
        assertEquals(15_000L, OrderTimeout.watchDelayMs(order, 100_000, 2_000))
        assertEquals(14_999L, OrderTimeout.watchDelayMs(order, 16_999, 2_000))
        assertEquals(1L, OrderTimeout.watchDelayMs(order, 2_001, 2_000))
        assertEquals(0L, OrderTimeout.watchDelayMs(order, 2_000, 2_000))
        assertEquals(0L, OrderTimeout.watchDelayMs(order, 2_000, 5_000))
    }

    @Test fun failedStopBacksOffAndThenOnlyObserves() {
        val failed = order.copy(stopAttempts = 1, lastStopAttemptMs = 10_000L)
        assertEquals(15_000L, OrderTimeout.watchDelayMs(failed, 9_000, 10_100))
        assertEquals(1L, OrderTimeout.watchDelayMs(failed, 9_000, 39_999))
        assertEquals(0L, OrderTimeout.watchDelayMs(failed, 9_000, 40_000))
        assertEquals(15_000L, OrderTimeout.watchDelayMs(failed.copy(stopAttempts = 3), 9_000, 120_000))
    }

    @Test fun simultaneousStopsHaveOneOwnerPerDevice() {
        try {
            assertTrue(ShowerEvents.beginStop("S"))
            assertFalse(ShowerEvents.beginStop("S"))
            assertTrue(ShowerEvents.beginStop("T"))
            ShowerEvents.endStop("S")
            assertTrue(ShowerEvents.beginStop("S"))
        } finally {
            ShowerEvents.endStop("S")
            ShowerEvents.endStop("T")
        }
    }
}
