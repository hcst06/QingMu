package com.hualala.linyu.ui

import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.hualala.linyu.model.ActiveOrder
import com.hualala.linyu.model.DeviceInfo
import com.hualala.linyu.model.NearbyDevice
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Offline composable tests. No login, radio, live QR codes, or payment provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h760dp-xhdpi")
class BathUiTest {
    @get:Rule val screen = createComposeRule()
    private val meter = DeviceInfo(1, "浴室 03", "TEST-03", "local", 5.0, 1)
    private val row = NearbyDevice("示例", "local", -60, meter)
    private val idle = HomeData("演示校区", 8.35, false, false, Scan.FOUND,
        listOf(row), emptySet(), emptyList(), 0, false)
    private val order = ActiveOrder("TEST-03", "TEST", "浴室 03", "local", "", 5.0)

    @Test fun idleDeviceOnlyRequestsReview() {
        var picked: NearbyDevice? = null
        var other = 0
        val count: () -> Unit = { other++ }
        screen.setContent {
            WaterTheme { WaterHome(idle, count, count, count, count, count,
                { picked = it }, { other++ }, { other++ }) }
        }
        screen.onNodeWithText("设备号 TEST-03").performScrollTo().performClick()
        screen.runOnIdle {
            assertEquals(row, picked)
            assertEquals(0, other)
        }
    }

    @Test fun onlyTheConfirmationButtonRequestsWater() {
        var opens = 0
        var dismisses = 0
        screen.setContent {
            WaterTheme { ConfirmDevice(meter, MeterAction.OPEN, { opens++ }, { dismisses++ }) }
        }
        screen.onNodeWithText("¥5.00").assertExists()
        screen.onNodeWithText("取消").performClick()
        screen.runOnIdle { assertEquals(0, opens); assertEquals(1, dismisses) }
        screen.onNodeWithText("确认开水").performClick()
        screen.runOnIdle { assertEquals(1, opens) }
    }

    @Test fun occupiedOrUnconfirmedDeviceCannotOpen() {
        val action = mutableStateOf(MeterAction.IN_USE)
        screen.setContent { WaterTheme { ConfirmDevice(meter, action.value, { fail("no action expected") }, {}) } }
        screen.onNodeWithText("确认开水").assertDoesNotExist()
        screen.onNodeWithText("返回").assertExists()
        screen.runOnIdle { action.value = MeterAction.RETRY }
        screen.onNodeWithText("重新查询").assertExists()
        screen.onNodeWithText("确认开水").assertDoesNotExist()
    }

    @Test fun existingOrderOffersRecoveryAndHidesNewOrders() {
        var selected: ActiveOrder? = null
        screen.setContent {
            WaterTheme { WaterHome(idle.copy(orders = listOf(order)), {}, {}, {}, {}, {}, {},
                { selected = it }, { fail("no stop requested") }) }
        }
        screen.onNodeWithText("蓝牙搜设备").assertDoesNotExist()
        screen.onNodeWithText("扫设备码").assertDoesNotExist()
        screen.onNodeWithText("查看订单").performClick()
        screen.runOnIdle { assertEquals(order, selected) }
    }

    @Test fun stopCannotBeSubmittedTwiceWhilePending() {
        var taps = 0
        val pending = mutableStateOf(false)
        screen.setContent { WaterTheme {
            InUse("示例", "TEST-03", 121, 0, 5.0, pending.value, false, {}, { taps++; pending.value = true })
        } }
        screen.onNodeWithText("02:01").assertExists()
        screen.onNodeWithText("停止并结算").performScrollTo().performClick()
        screen.onNodeWithText("正在核对停水状态").assertIsNotEnabled()
        screen.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun passingDeadlineAllowsManualStopUntilClosureConfirmed() {
        val remaining = mutableStateOf(61)
        val stopping = mutableStateOf(false)
        screen.setContent { WaterTheme {
            InUse("示例", "TEST-03", 121, remaining.value, 5.0, stopping.value, false, {}, { stopping.value = true })
        } }
        screen.onNodeWithText("01:01 后尝试停水结算").assertExists()
        screen.runOnIdle { remaining.value = 0 }
        screen.onNodeWithText("后尝试停水结算", substring = true).assertDoesNotExist()
        screen.onNodeWithText("已超时", substring = true).assertDoesNotExist()
        screen.runOnIdle { remaining.value = -1 }
        screen.onNodeWithText("已超时，停水尚未确认").assertExists()
        screen.onNodeWithText("手动重试", substring = true).assertExists()
        screen.onNodeWithText("停止并结算").performScrollTo().performClick()
        screen.onNodeWithText("手动重试", substring = true).assertDoesNotExist()
        screen.onNodeWithText("正在核对停水状态").assertIsNotEnabled()
    }

    @Test fun rechargeDoesNotOpenExternalAppsUntilUserChooses() {
        var launches = 0
        screen.setContent { WaterTheme { RechargeSheet({}, { launches++ }) } }
        screen.onNodeWithText("支付宝").assertExists()
        screen.onNodeWithText("微信").assertExists()
        screen.runOnIdle { assertEquals(0, launches) }
        WalletRoute.entries.forEach {
            val intent = walletIntent(it)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(it.pkg, intent.`package`)
            assertEquals(it.uri, intent.dataString)
            assertNull(intent.extras)
            assertNull(intent.clipData)
            assertEquals(0, intent.flags)
        }
    }

    @Test fun failureIsNotPresentedAsZeroBalanceOrSuccessfulPayment() {
        var refresh = 0
        screen.setContent {
            WaterTheme { WaterHome(idle.copy(stale = true, balance = null), {}, { refresh++ },
                {}, {}, {}, {}, {}, {}) }
        }
        screen.onNodeWithText("¥0.00").assertDoesNotExist()
        screen.onNodeWithText("暂时查不到余额").assertExists()
        screen.onNodeWithText("充值成功").assertDoesNotExist()
        screen.onNodeWithContentDescription("刷新余额").performClick()
        screen.runOnIdle { assertEquals(1, refresh) }
    }
}
