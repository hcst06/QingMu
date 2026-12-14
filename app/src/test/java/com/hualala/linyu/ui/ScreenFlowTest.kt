package com.hualala.linyu.ui

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.hualala.linyu.model.DeviceInfo
import com.hualala.linyu.model.NearbyDevice
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Host-only fixtures for layout checks. No account, live requests, Bluetooth or payment apps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenFlowTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    @Test fun invitationRejectsBlankAndWrongInputAndAllowsRetryWithKeyboard() {
        val entered = mutableStateOf(false)
        val window = screen.activity.window
        fun protected() = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        screen.setContent {
            WaterTheme {
                if (!entered.value) InvitationScreen(onVerify = {
                    entered.value = it == "test-only"
                    entered.value
                })
            }
        }
        val submit = screen.onNodeWithText("验证并进入")
        val field = screen.onNode(hasSetTextAction())
        screen.onNodeWithText("停止当前用水").assertDoesNotExist()
        submit.assertIsDisplayed().assertIsNotEnabled()
        saveForReview("invite")
        field.performTextInput("   ")
        submit.assertIsNotEnabled()
        field.performTextReplacement("wrong")
        screen.runOnIdle { assertTrue(protected()) }
        screen.onNodeWithText("查看").performClick()
        submit.performClick()
        screen.onNodeWithText("邀请码不正确，请重试").assertIsDisplayed()
        screen.onNodeWithText("查看").assertExists()
        field.performTextReplacement("  test-only  ")
        screen.onNodeWithText("邀请码不正确，请重试").assertDoesNotExist()
        field.performImeAction()
        submit.assertDoesNotExist()
        screen.runOnIdle { assertTrue(entered.value); assertFalse(protected()) }
    }

    private fun withSignIn(recharge: () -> Unit = {}): LoginViewModel {
        val vm = LoginViewModel()
        val window = screen.activity.window
        screen.setContent {
            WaterTheme { SignIn({ fail("No sign-in expected") }, recharge, {}, window, vm) }
        }
        return vm
    }

    @Test fun emptyLoginHasSeparateManualRecharge() {
        var payments = 0
        withSignIn { payments++ }
        screen.onNodeWithText("获取验证码").assertIsNotEnabled()
        screen.onNodeWithText("登录").assertIsNotEnabled()
        screen.onNodeWithText("确认开水").assertDoesNotExist()
        screen.onNodeWithText("只想充值？打开趣智校园小程序").performScrollTo().performClick()
        screen.runOnIdle { assertEquals(1, payments) }
    }

    @Test fun sensitiveInputIsProtectedAndModeSwitchClearsSecrets() {
        val vm = withSignIn()
        val window = screen.activity.window
        fun protected() = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        screen.runOnIdle { assertFalse(protected()); vm.updatePhone("000"); vm.smsCode = "00" }
        screen.runOnIdle { assertTrue(protected()) }
        screen.onNodeWithText("用密码登录").performClick()
        screen.runOnIdle { assertEquals("", vm.smsCode); vm.password = "local-input" }
        screen.onNodeWithText("用验证码登录").performClick()
        screen.runOnIdle { assertEquals("", vm.password); vm.updatePhone("") }
        screen.runOnIdle { assertFalse(protected()) }
    }

    @Test fun sampleHomeAndActiveOrderBothHaveVisibleControls() {
        val meter = DeviceInfo(1, "东区浴室 03", "TEST-03", "local", 5.0, 1)
        val second = meter.copy(deviceName = "东区浴室 04", snCode = "TEST-04", macAddress = "sample")
        val data = HomeData("演示校区", 8.35, false, false, Scan.FOUND,
            listOf(NearbyDevice("示例", "local", -59, meter), NearbyDevice("示例", "sample", -74, second)),
            setOf("TEST-04"), emptyList(), 0, false)
        val using = mutableStateOf(false)
        screen.setContent {
            WaterTheme {
                if (!using.value) WaterHome(data, {}, {}, {}, {}, {}, {}, {}, {})
                else InUse("东区浴室 03", "TEST-03", 188, 1612, 5.0, false, true, {}, {})
            }
        }
        screen.onNodeWithText("蓝牙搜设备").assertIsDisplayed()
        screen.onNodeWithText("扫设备码").assertIsDisplayed()
        screen.onNodeWithText("去充值").assertIsDisplayed()
        saveForReview("home")
        screen.runOnIdle { using.value = true }
        screen.onNodeWithText("停止并结算").assertIsDisplayed()
        screen.onNodeWithText("03:08").assertExists()
        screen.onNodeWithText("26:52 后尝试停水结算").assertIsDisplayed()
        screen.onNodeWithText("确认开水").assertDoesNotExist()
        saveForReview("order")
    }

    private fun saveForReview(name: String) {
        val destination = File("build/reports/preview").apply { mkdirs() }
        val image = screen.runOnIdle {
            val content = screen.activity.findViewById<android.view.View>(android.R.id.content)
            Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also {
                content.draw(Canvas(it))
            }
        }
        assertTrue(image.width > 0 && image.height > 0)
        File(destination, "$name.png").outputStream().use { out ->
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
    }
}
