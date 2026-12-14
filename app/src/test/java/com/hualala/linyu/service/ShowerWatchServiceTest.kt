package com.hualala.linyu.service

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.data.*
import com.hualala.linyu.model.DeviceInfo
import com.hualala.linyu.utils.PrefsHelper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CopyOnWriteArrayList

/** 整条前台服务路径使用内存中的响应，不登录、不访问网络、不连接水表。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShowerWatchServiceTest {
    private val meter = DeviceInfo(1, "浴室", "TEST-03", "test", 5.0, 1)
    private val sn = meter.snCode
    private val controller = Robolectric.buildService(ShowerWatchService::class.java)
    private val calls = CopyOnWriteArrayList<String>()
    private lateinit var http: OkHttpClient
    private lateinit var original: List<Interceptor>
    private var oldPrefs: SharedPreferences? = null
    private var onCloseRequest: (() -> Unit)? = null
    private var openResult = """{"success":true,"data":{"orderNo":"O","autoDisConTime":420}}"""
    private var running = """{"success":true,"data":{"orderNo":"O","snCode":"TEST-03","isOwner":true}}"""

    @Before fun setUp() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test", Context.MODE_PRIVATE)
        oldPrefs = ReflectionHelpers.getStaticField(PrefsHelper::class.java, "prefs")
        ReflectionHelpers.setStaticField(PrefsHelper::class.java, "prefs", prefs)
        http = ReflectionHelpers.getStaticField(NetworkModule::class.java, "okHttpClient")
        original = http.interceptors
        val offline = Interceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            calls += path
            val json = when (path) {
                "/order/tcpDevice/query/rateOrder/using" -> running
                "/order/tcpDevice/downRate/rateOrder" ->
                    """{"success":true,"data":{"orderNo":"O","autoDisConTime":900}}"""
                "/order/tcpDevice/query/downRateResult" -> openResult
                "/order/tcpDevice/closeOrder" -> {
                    onCloseRequest?.invoke()
                    running = """{"success":true,"data":null}"""
                    """{"success":true}"""
                }
                "/order/consumeOrder/result/query" -> """{"success":true,"data":{"consumeMoney":125}}"""
                else -> """{"success":false}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(json.toResponseBody()).build()
        }
        ReflectionHelpers.setField(http, "interceptors", listOf(offline))
        assertSame(offline, http.interceptors.single())
        PrefsHelper.saveAuth("test", "1", "2", "3", "test")
        NetworkModule.restoreFromPrefs()
        ProjectAuthRepository.rememberDevice(meter)
        controller.create()
    }

    @After fun tearDown() {
        controller.destroy()
        ReflectionHelpers.setField(http, "interceptors", original)
        PrefsHelper.clear()
        ReflectionHelpers.setStaticField(PrefsHelper::class.java, "prefs", oldPrefs)
    }

    private fun start(orderNo: String = "O", at: Long = System.currentTimeMillis() - 61_000L): ShowerOrderTarget {
        ShowerController.ensureActiveOrder(sn, orderNo, meter, newOrderStartedAtMs = at, deviceSeconds = 60)
        return requireNotNull(ShowerOrderTarget.capture(sn))
    }

    private suspend fun <T> restartAndWaitFor(event: suspend () -> T): T = withTimeout(8_000L) {
        val result = async(start = CoroutineStart.UNDISPATCHED) { event() }
        controller.get().onStartCommand(null, 0, 1)
        val value = result.await()
        ShowerEvents.stopping.first { sn !in it }
        value
    }

    @Test fun overdueOrderClosesOnceAndWaitsForConfirmationBeforeBilling() = runBlocking {
        val target = start()
        val event = restartAndWaitFor { ShowerEvents.finished.first() }
        assertTrue(event.autoClosed)
        assertEquals(target, event.target)
        assertEquals(0.125, event.money!!, 0.00001)
        assertEquals(listOf("using", "closeOrder", "using", "query"), calls.map { it.substringAfterLast('/') })
        assertFalse(ShowerController.isRunning(sn))
        assertEquals(0L, PrefsHelper.autoDisconDeadline(sn))
    }

    @Test fun confirmedMeterTimeIsTheOnlySourceOfTheDeadline() = runBlocking {
        running = """{"success":true,"data":null}"""
        assertTrue(ShowerController.openValve(sn, meter) is OpenOutcome.Opened)
        assertEquals(420_000L, PrefsHelper.autoDisconDeadline(sn) - PrefsHelper.getStartedAt(sn))
        ShowerController.clearClosedTarget(sn, requireNotNull(ShowerOrderTarget.capture(sn)))
        openResult = """{"success":true,"data":{"orderNo":"O","autoDisConTime":0}}"""
        assertTrue(ShowerController.openValve(sn, meter) is OpenOutcome.Opened)
        assertEquals(0L, PrefsHelper.autoDisconDeadline(sn))
    }

    @Test fun notificationStopDuringTimeoutDoesNotInterruptOrRepeatClose() = runBlocking {
        val target = start()
        onCloseRequest = {
            val intent = Intent(ShowerWatchService.ACTION_FINISH)
                .putExtra(ShowerWatchService.EXTRA_SNCODE, sn)
            target.putInto(intent)
            controller.get().onStartCommand(intent, 0, 2)
        }
        restartAndWaitFor { ShowerEvents.finished.first() }
        assertEquals(1, calls.count { it.endsWith("closeOrder") })
        assertEquals(1, calls.count { it.endsWith("consumeOrder/result/query") })
    }

    @Test fun missingBleSessionNeverFallsBackToCloudOrClearsActiveOrder() = runBlocking {
        val target = start("")
        PrefsHelper.markBleDevice(sn)
        restartAndWaitFor { ShowerEvents.ordersRestored.first() }
        assertNotNull(target.currentOrder())
        assertTrue(calls.isEmpty())
    }

    @Test fun replacementIsNeverStoppedOrBilledAsTheOriginal() = runBlocking {
        start()
        running = """{"success":true,"data":{"orderNo":"OTHER","isOwner":false}}"""
        val event = restartAndWaitFor { ShowerEvents.finished.first() }
        assertFalse(event.autoClosed)
        assertEquals(false, event.replacingOrderOwner)
        assertTrue(calls.none { it.endsWith("closeOrder") })
    }

    @Test fun unknownStatusPreservesOrderAndRetryBudgetWithoutSettling() = runBlocking {
        val target = start()
        running = """{"success":false}"""
        restartAndWaitFor { ShowerEvents.ordersRestored.first() }
        assertEquals(1, target.currentOrder()?.stopAttempts)
        assertEquals(-1, PrefsHelper.getAutoDisconRemain(sn))
        assertFalse(ShowerController.claimTimeout(target, System.currentTimeMillis()))
        assertEquals(listOf("/order/tcpDevice/query/rateOrder/using"), calls.toList())
    }

    @Test fun noAutomaticStopForUnknownOriginalOrderNumber() = runBlocking {
        val target = start("")
        ShowerController.rememberOpeningNumber(target, "TOO-LATE")
        restartAndWaitFor { ShowerEvents.ordersRestored.first() }
        assertEquals("", target.currentOrder()?.orderNo)
        assertTrue(calls.isEmpty())
    }

    @Test fun fillingInAnOrderNumberAndResumingNeverExtendTheDeadline() {
        val now = System.currentTimeMillis()
        val target = start("", now - 10_000L)
        ShowerController.rememberOpeningNumber(target, "O")
        ShowerController.ensureActiveOrder(sn, "O", meter)
        assertEquals("O", target.currentOrder()?.orderNo)
        assertEquals(now + 50_000L, PrefsHelper.autoDisconDeadline(sn))
        assertFalse(ShowerController.claimTimeout(target, now))
        val next = start("NEW", now)
        assertFalse(ShowerController.claimTimeout(target, now + 60_000L))
        assertTrue(ShowerController.claimTimeout(next, now + 60_000L))
        assertFalse(ShowerController.claimTimeout(next, now + 60_000L))
        assertTrue(ShowerController.claimTimeout(next, now + 90_000L))
        assertTrue(ShowerController.claimTimeout(next, now + 120_000L))
        assertFalse(ShowerController.claimTimeout(next, now + 150_000L))
    }

    @Test fun switchingAccountsCannotClaimOrStopAnOldOrder() {
        val old = start()
        NetworkModule.updateAuth("next", "4", "5", "6", "other")
        assertFalse(ShowerController.claimTimeout(old, System.currentTimeMillis()))
        assertNull(ShowerOrderTarget.capture(sn))
        assertTrue(ShowerController.isRunning(sn))
        assertTrue(calls.isEmpty())
    }

    @Test fun noMeterTimeoutNeverInheritsThePreviousDeadline() {
        val target = start()
        assertTrue(ShowerController.clearClosedTarget(sn, target))
        val now = System.currentTimeMillis()
        ShowerController.ensureActiveOrder(sn, "NEW", meter, newOrderStartedAtMs = now)
        val current = requireNotNull(ShowerOrderTarget.capture(sn))
        assertEquals(0L, PrefsHelper.autoDisconDeadline(sn))
        assertEquals(0, PrefsHelper.getAutoDisconRemain(sn))
        assertFalse(ShowerController.claimTimeout(current, now + 86_400_000L))
        assertTrue(ShowerController.isRunning(sn))
        assertTrue(calls.isEmpty())
    }
}
