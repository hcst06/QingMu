package com.hualala.linyu.data

import com.google.gson.Gson
import com.hualala.linyu.data.BleShowerController.Session
import com.hualala.linyu.model.ActiveOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleOrderStopTest {
    private val target = ShowerOrderTarget("A", "", 123L, "owner")
    private val order = ActiveOrder("A", "", "水表", "001122334455", "", 5.0, "p", "a", "owner")
    private val session = Session("A", "C01122334455", "20", "0123", "date", "",
        "p", "a", "owner", 123L, verifiedConnection = true)

    @Test fun missingOrderNumberRequiresSameStartOwnerAndDeviceAccount() {
        assertTrue(session.matchesOrder(target, order))
        assertTrue(session.matchesOrder(target, order.copy(orderNo = "late")))
        assertFalse(session.matchesOrder(target.copy(startedAtMs = 124L), order))
        assertFalse(session.matchesOrder(target.copy(owner = "other"), order))
        assertFalse(session.matchesOrder(target, order.copy(snCode = "B")))
        assertFalse(session.matchesOrder(target, order.copy(accountId = "other")))
        assertFalse(session.matchesOrder(target, order.copy(projectId = "other")))
        assertFalse(session.matchesOrder(target, order.copy(authOwner = "other")))
        assertFalse(session.copy(startedAtMs = 0L).matchesOrder(target, order))
    }

    @Test fun olderSessionsMustCarryTheExactOrderNumber() {
        val old = session.copy(startedAtMs = 0L, orderNo = "first")
        assertTrue(old.matchesOrder(target, order.copy(orderNo = "first")))
        assertFalse(old.matchesOrder(target, order.copy(orderNo = "second")))
        assertFalse(old.matchesOrder(target.copy(orderNo = "second"), order.copy(orderNo = "first")))
    }

    @Test fun processRestartPreservesIdentityButCannotRestoreALiveConnection() {
        val gson = Gson()
        val restored = gson.fromJson(gson.toJson(session), Session::class.java)
        assertTrue(restored.matchesOrder(target, order))
        assertFalse(restored.verifiedConnection)
    }

    @Test fun originalBleConnectionNeedsNoCloudOrderAndPendingRecordsAreNotClosedTwice() = runBlocking {
        suspend fun decide(state: Int) = bleStopAction(state, true, true, "") {
            error("Original BLE connection should not use a cloud order query")
        }
        assertEquals(BleStopAction.IDLE, decide(0))
        assertEquals(BleStopAction.CLOSE, decide(1))
        assertEquals(BleStopAction.COLLECT, decide(3))
        assertEquals(BleStopAction.COLLECT, decide(6))
        assertEquals(BleStopAction.UNCONFIRMED, decide(2))
    }

    @Test fun unattendedReconnectRequiresPositiveOwnershipEvenForPendingUploads() = runBlocking {
        for (state in listOf(1, 3, 6)) {
            assertEquals(BleStopAction.UNCONFIRMED, bleStopAction(state, true, false, "") { error("No order") })
            assertEquals(BleStopAction.UNCONFIRMED, bleStopAction(state, true, false, "a") { "" })
            assertEquals(BleStopAction.UNCONFIRMED, bleStopAction(state, true, false, "a") { "b" })
            assertEquals(if (state == 1) BleStopAction.CLOSE else BleStopAction.COLLECT,
                bleStopAction(state, true, false, "a") { "a" })
        }
        assertEquals(BleStopAction.IDLE, bleStopAction(0, true, false, "") { error("Already idle") })
    }

    @Test fun userCanStillStopAReconnectedMeterWithoutCloudOrderNumber() = runBlocking {
        assertEquals(BleStopAction.CLOSE, bleStopAction(1, false, false, "") { error("Manual stop") })
        assertEquals(BleStopAction.UNCONFIRMED, bleStopAction(9, false, false, "") { error("Unknown state") })
    }
}
