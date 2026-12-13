package com.hualala.linyu

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.data.InvitationGate
import com.hualala.linyu.data.ShowerOrderTarget
import com.hualala.linyu.model.ActiveOrder
import com.hualala.linyu.service.ShowerWatchService
import com.hualala.linyu.utils.PrefsHelper
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.util.UUID

/** 在 MainActivity.onCreate 前注入隔离的本机存储。所有用例均未登录校园账号。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivityInvitationTest {
    @get:Rule val screen = createEmptyComposeRule()
    private var oldPrefs: SharedPreferences? = null
    private lateinit var prefs: SharedPreferences

    @Before fun setup() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("invitation-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        oldPrefs = ReflectionHelpers.getStaticField(PrefsHelper::class.java, "prefs")
        ReflectionHelpers.setStaticField(PrefsHelper::class.java, "prefs", prefs)
    }

    @After fun restore() {
        NetworkModule.updateAuth("", "", "", "", "")
        ReflectionHelpers.setStaticField(PrefsHelper::class.java, "prefs", oldPrefs)
    }

    private fun entry() = Intent(RuntimeEnvironment.getApplication(), MainActivity::class.java)
    private fun notification() = entry().putExtra(MainActivity.EXTRA_SHOW_SHOWER, true)
        .putExtra(MainActivity.EXTRA_TAB, 1)

    private fun assertGated() {
        screen.onNodeWithText("邀请验证").assertExists()
        screen.onNodeWithText("验证码登录").assertDoesNotExist()
        screen.onNodeWithText("登录").assertDoesNotExist()
        screen.onNodeWithText("只想充值？打开趣智校园小程序").assertDoesNotExist()
        screen.onNodeWithText("蓝牙搜设备").assertDoesNotExist()
        assertFalse(InvitationGate().accepted)
    }

    @Test fun firstLaunchRequiresInvitation() {
        ActivityScenario.launch<MainActivity>(entry()).use {
            assertGated()
            screen.onNodeWithText("验证并进入").assertIsNotEnabled()
        }
    }

    @Test fun notificationCannotSkipInvitationOnLaunchOrNewIntent() {
        ActivityScenario.launch<MainActivity>(notification()).use { scenario ->
            assertGated()
            scenario.onActivity {
                InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, notification())
            }
            assertGated()
        }
    }

    @Test fun rejectedInputDoesNotUnlockLoginOrPersistAcrossRecreation() {
        val invalid = UUID.randomUUID().toString()
        ActivityScenario.launch<MainActivity>(entry()).use { scenario ->
            screen.onNode(hasSetTextAction()).performTextInput(invalid)
            screen.onNodeWithText("验证并进入").performScrollTo().performClick()
            screen.onNodeWithText("邀请码不正确，请重试").assertExists()
            assertGated()
            assertTrue(PrefsHelper.verifiedInvitation.isEmpty())
            assertFalse(invalid in prefs.all.values)
            scenario.recreate()
            assertGated()
            screen.onNodeWithText("验证并进入").assertIsNotEnabled()
        }
    }

    @Test fun previouslyVerifiedInstallationOpensSignIn() {
        PrefsHelper.verifiedInvitation = InvitationGate.DIGEST
        ActivityScenario.launch<MainActivity>(entry()).use {
            screen.onNodeWithText("邀请验证").assertDoesNotExist()
            screen.onNodeWithText("验证码登录").assertIsDisplayed()
            screen.onNodeWithText("登录").assertIsNotEnabled()
        }
    }

    @Test fun upgradeKeepsOnlyTheOriginalOrderStopActionAvailable() {
        PrefsHelper.saveAuth("local", "1", "2", "3", "test")
        val order = ActiveOrder("TEST-03", "order-1", "测试设备", "", "", 5.0)
        PrefsHelper.saveActiveOrders(listOf(order))
        val app = shadowOf(RuntimeEnvironment.getApplication())
        ActivityScenario.launch<MainActivity>(notification()).use {
            assertGated()
            val target = requireNotNull(ShowerOrderTarget.capture(order))
            val monitor = requireNotNull(app.nextStartedService)
            assertTrue(ShowerOrderTarget.fromIntent(monitor) == target)
            assertFalse(monitor.action == ShowerWatchService.ACTION_FINISH)
            screen.onNodeWithText("停止当前用水").performScrollTo().performClick()
            screen.onNodeWithText("确认停止 · TEST-03").performClick()
            assertGated()
            val stop = requireNotNull(app.nextStartedService)
            assertTrue(stop.action == ShowerWatchService.ACTION_FINISH)
            assertTrue(ShowerOrderTarget.fromIntent(stop) == target)
        }
    }

    @Test fun verificationSurvivesAccountLogoutButNotInvitationRotation() {
        val testGate = InvitationGate("uzEK5160p3Qh6g1SuduaENk74UkYUSbL/a2jXVXJcOk=")
        assertTrue(testGate.verify(" test-only "))
        assertTrue(testGate.accepted)
        PrefsHelper.clear()
        assertTrue(testGate.accepted)
        assertFalse(InvitationGate().accepted)
    }
}
