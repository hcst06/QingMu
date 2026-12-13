package com.hualala.linyu.ui

import java.util.Locale

/** Only water meters that have been selected and checked may reach the confirmation button. */
internal enum class MeterAction { CHECKING, RETRY, IN_USE, OPEN, RESUME, OTHER_ORDER, UNSUPPORTED }

internal fun meterAction(
    supported: Boolean,
    checking: Boolean,
    checked: Boolean,
    occupied: Boolean,
    mine: Boolean,
    recoverable: Boolean,
    anotherOrder: Boolean
): MeterAction = when {
    checking -> MeterAction.CHECKING
    occupied && !mine -> MeterAction.IN_USE
    recoverable -> MeterAction.RESUME
    occupied -> MeterAction.RETRY
    !supported -> MeterAction.UNSUPPORTED
    anotherOrder -> MeterAction.OTHER_ORDER
    !checked -> MeterAction.RETRY
    else -> MeterAction.OPEN
}

internal fun elapsedLabel(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s/3600, s/60%60, s%60)
    else String.format(Locale.ROOT, "%02d:%02d", s/60, s%60)
}

internal fun filterPhone(text: String) = text.filter { it in '0'..'9' }.take(11)

internal fun shortPhone(text: String) = if (text.length == 11 && text.all { it in '0'..'9' })
    text.take(3) + " ···· " + text.takeLast(4) else "我的账号"

internal fun canSubmit(phone: String, code: String, sms: Boolean) =
    phone.length == 11 && phone == filterPhone(phone) &&
        if (sms) code.isNotEmpty() && code.length <= 8 && code.all { it in '0'..'9' }
        else code.isNotBlank()

/** Public routes only. Never add account identifiers, device data, payment amounts or order details. */
internal enum class WalletRoute(val label: String, val pkg: String, val uri: String, val step: String) {
    ALIPAY(
        "支付宝", "com.eg.android.AlipayGphone",
        "alipays://platformapi/startapp?appId=2018090661238647&page=pages%2Frecharge%2Frecharge",
        "打开趣智校园充值页"
    ),
    WECHAT(
        "微信", "com.tencent.mm",
        "weixin://dl/business/?appid=wx2ded7c2a06ef15ea&path=pages/index/index&env_version=release",
        "打开趣智校园首页，点「充值」"
    )
}

internal fun com.hualala.linyu.model.DeviceInfo.isBathMeter(): Boolean {
    val description = listOfNotNull(deviceName, bigTypeName, smallTypeName).joinToString(" ")
    return hasDeviceIdentity && !isDrinkingWater && withholdMoney.isFinite() && withholdMoney >= 0 &&
        listOf("吹风", "洗衣", "洗手台", "洗漱", "烘干", "充电", "洗鞋", "饮水", "开水机").none(description::contains)
}
