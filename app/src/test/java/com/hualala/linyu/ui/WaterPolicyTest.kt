package com.hualala.linyu.ui

import com.hualala.linyu.model.DeviceInfo
import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class WaterPolicyTest {
    private val meter = DeviceInfo(1, "热水表 03", "example", "example", 5.0, 1)

    @Test fun onlyExplicitIdleCandidateCanStart() {
        for (bits in 0 until 128) {
            fun flag(n: Int) = bits and (1 shl n) != 0
            val action = meterAction(flag(0), flag(1), flag(2), flag(3), flag(4), flag(5), flag(6))
            if (action == MeterAction.OPEN)
                assertTrue(flag(0) && !flag(1) && flag(2) && !flag(3) && !flag(5) && !flag(6))
            if (action == MeterAction.RESUME) assertTrue(flag(5))
            if (flag(3) && !flag(4)) assertTrue(action in listOf(MeterAction.CHECKING, MeterAction.IN_USE))
        }
        assertEquals(MeterAction.OPEN, meterAction(true, false, true, false, false, false, false))
    }

    @Test fun activeOrderOrUnknownStatusNeverCreatesANewOrder() {
        assertEquals(MeterAction.OTHER_ORDER, meterAction(true, false, true, false, false, false, true))
        assertEquals(MeterAction.RETRY, meterAction(true, false, false, false, false, false, false))
        assertEquals(MeterAction.RESUME, meterAction(true, false, false, true, true, true, false))
        assertEquals(MeterAction.IN_USE, meterAction(true, false, true, true, false, true, false))
        assertEquals(MeterAction.UNSUPPORTED, meterAction(false, false, true, false, false, false, false))
    }

    @Test fun rejectsUnrelatedMetersAndInvalidCharges() {
        assertTrue(meter.isBathMeter())
        assertTrue(meter.copy(deviceName = "热水变 - 浴室").isBathMeter())
        listOf("洗衣机", "饮水机", "洗手台", "吹风机", "烘干机", "开水机", "充电桩").forEach {
            assertFalse(it, meter.copy(deviceName = it).isBathMeter())
        }
        assertFalse(meter.copy(macAddress = "").isBathMeter())
        assertFalse(meter.copy(snCode = "").isBathMeter())
        assertFalse(meter.copy(withholdMoney = Double.NaN).isBathMeter())
        assertFalse(meter.copy(withholdMoney = -1.0).isBathMeter())
    }

    @Test fun malformedDeviceMetadataCannotAuthorizeAnOrder() {
        val invalid = com.google.gson.Gson().fromJson(
            """{"snCode":"test", "macAddress":"local", "deviceName":null}""", DeviceInfo::class.java)
        assertFalse(invalid.hasDeviceIdentity)
        assertFalse(invalid.isBathMeter())
        assertFalse(meter.copy(deviceName = "  ").isBathMeter())
        assertFalse(meter.copy(withholdMoney = Double.POSITIVE_INFINITY).isBathMeter())
    }

    @Test fun elapsedTimeDoesNotWrapAtOneHour() {
        assertEquals("00:00", elapsedLabel(-1))
        assertEquals("00:09", elapsedLabel(9))
        assertEquals("59:59", elapsedLabel(3599))
        assertEquals("1:00:01", elapsedLabel(3601))
    }

    @Test fun inputFilteringAndMasking() {
        val testNumber = "10000000000"
        assertEquals(testNumber, filterPhone("100 0000-0000"))
        assertEquals("100 ···· 0000", shortPhone(testNumber))
        assertEquals("我的账号", shortPhone("missing"))
        assertTrue(canSubmit(testNumber, "000000", true))
        assertFalse(canSubmit(testNumber, "", true))
        assertFalse(canSubmit(testNumber, "abcde", true))
        assertFalse(canSubmit(testNumber, "012345678", true))
        assertFalse(canSubmit(testNumber, "  ", false))
        assertFalse(canSubmit("", "pass", false))
    }

    @Test fun miniProgramRoutesDoNotContainPaymentOrAccountParameters() {
        assertEquals(2, WalletRoute.entries.size)
        WalletRoute.entries.forEach {
            val uri = URI(it.uri)
            val allowed = when (it) {
                WalletRoute.ALIPAY -> {
                    assertEquals("com.eg.android.AlipayGphone", it.pkg)
                    assertEquals("alipays", uri.scheme)
                    assertEquals("platformapi", uri.host)
                    assertEquals("/startapp", uri.path)
                    assertEquals("appId=2018090661238647&page=pages/recharge/recharge", uri.query)
                    setOf("appId","page")
                }
                WalletRoute.WECHAT -> {
                    assertEquals("com.tencent.mm", it.pkg)
                    assertEquals("weixin", uri.scheme)
                    assertEquals("dl", uri.host)
                    assertEquals("/business/", uri.path)
                    assertEquals("appid=wx2ded7c2a06ef15ea&path=pages/index/index&env_version=release", uri.query)
                    setOf("appid","path","env_version")
                }
            }
            assertEquals(allowed, uri.query.split('&').map { part -> part.substringBefore('=') }.toSet())
            assertNull(uri.fragment)
            assertNull(uri.userInfo)
        }
    }
}
