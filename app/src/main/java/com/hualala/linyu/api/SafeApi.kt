package com.hualala.linyu.api

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.hualala.linyu.model.BaseResponse
import com.hualala.linyu.model.BillItem
import com.hualala.linyu.model.BleDownRateData
import com.hualala.linyu.model.BleUploadData
import com.hualala.linyu.model.CloseOrderResult
import com.hualala.linyu.model.DownRateResult
import com.hualala.linyu.model.DeviceInfo
import com.hualala.linyu.model.LoginData
import com.hualala.linyu.model.OrderStatus
import com.hualala.linyu.model.ProjectInfo
import com.hualala.linyu.model.WalletData
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val gson = Gson()

private suspend fun Call<ResponseBody>.awaitString(): String {
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { this.cancel() }
        this.enqueue(object : Callback<ResponseBody> {
            override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null) {
                        cont.resume(body.string())
                    } else {
                        cont.resumeWithException(Exception("Empty response body"))
                    }
                } else {
                    cont.resumeWithException(Exception("HTTP ${response.code()}: ${response.message()}"))
                }
            }

            override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
                cont.resumeWithException(t)
            }
        })
    }
}

private fun <T> parse(json: String, dataClass: Class<T>): BaseResponse<T> {
    val obj = JsonParser().parse(json).asJsonObject
    val success = obj.get("success")?.asBoolean ?: false
    val errorCode = obj.get("errorCode")?.asInt ?: 0
    val errorMessage = obj.get("errorMessage")?.let { if (it.isJsonNull) null else it.asString }
    val msg = obj.get("msg")?.let { if (it.isJsonNull) null else it.asString }
    val dataElement = obj.get("data")
    val data: T? = if (dataElement != null && !dataElement.isJsonNull) {
        gson.fromJson(dataElement, dataClass)
    } else null
    return BaseResponse(success, data, errorCode, errorMessage, msg)
}

private fun <T> parseList(
    json: String,
    elementClass: Class<T>,
    include: (JsonElement) -> Boolean = { true }
): BaseResponse<List<T>> {
    val obj = JsonParser().parse(json).asJsonObject
    val success = obj.get("success")?.asBoolean ?: false
    val errorCode = obj.get("errorCode")?.asInt ?: 0
    val errorMessage = obj.get("errorMessage")?.let { if (it.isJsonNull) null else it.asString }
    val msg = obj.get("msg")?.let { if (it.isJsonNull) null else it.asString }
    val dataElement = obj.get("data")
    val data: List<T>? = if (dataElement != null && !dataElement.isJsonNull && dataElement.isJsonArray) {
        val result = mutableListOf<T>()
        for (item in dataElement.asJsonArray) {
            if (include(item)) result.add(gson.fromJson(item, elementClass))
        }
        result
    } else null
    return BaseResponse(success, data, errorCode, errorMessage, msg)
}

suspend fun QzxyService.loginSafe(
    telephone: String,
    password: String,
    phoneSystem: String = "android",
    type: Int = 0,
    version: String = "6.5.28"
): BaseResponse<LoginData> = parse(login(telephone, password, phoneSystem, type, version).awaitString(), LoginData::class.java)

suspend fun QzxyService.getWalletSafe(): BaseResponse<WalletData> =
    parse(getWallet().awaitString(), WalletData::class.java)

suspend fun QzxyService.getUserProjectsSafe(auth: Map<String, String>): BaseResponse<List<UserProjectItem>> =
    parseList(getUserProjects(auth).awaitString(), UserProjectItem::class.java)

suspend fun QzxyService.getDeviceInfoSafe(mac: String): BaseResponse<DeviceInfo> {
    val response = parse(getDeviceInfo(mac).awaitString(), DeviceInfo::class.java)
    return if (response.success && response.data?.hasDeviceIdentity == false) {
        response.copy(success = false, data = null, errorMessage = "设备信息不完整，请刷新后重试")
    } else response
}

suspend fun QzxyService.downRateSafe(
    xfModel: Int = 0,
    snCode: String,
    auth: Map<String, String>
): BaseResponse<DownRateResult> = parse(downRate(xfModel, snCode, auth).awaitString(), DownRateResult::class.java)

suspend fun QzxyService.closeOrderSafe(
    snCode: String,
    orderNo: String,
    auth: Map<String, String>
): BaseResponse<Unit> = parse(closeOrder(snCode, orderNo, auth).awaitString(), Unit::class.java)

suspend fun QzxyService.downRateResultSafe(
    snCode: String,
    auth: Map<String, String>
): BaseResponse<DownRateResult> = parse(downRateResult(snCode, auth).awaitString(), DownRateResult::class.java)

suspend fun QzxyService.closeOrderResultSafe(
    snCode: String,
    orderNo: String,
    auth: Map<String, String>
): BaseResponse<CloseOrderResult> = parse(closeOrderResult(snCode, orderNo, auth).awaitString(), CloseOrderResult::class.java)

suspend fun QzxyService.consumeOrderResultRaw(
    snCode: String,
    orderNo: String,
    auth: Map<String, String>
): String = consumeOrderResult(snCode, orderNo, auth).awaitString()

suspend fun QzxyService.queryUsingSafe(
    xfModel: Int = 0,
    snCode: String,
    auth: Map<String, String>
): BaseResponse<OrderStatus> = parse(queryUsing(xfModel, snCode, auth).awaitString(), OrderStatus::class.java)

suspend fun QzxyService.getBillListSafe(
    month: String,
    billRequestType: Int = 2,
    auth: Map<String, String> = emptyMap()
): BaseResponse<List<BillItem>> = parseList(
    getBillList(month, billRequestType, auth).awaitString(), BillItem::class.java
) { element ->
    if (!element.isJsonObject) return@parseList false
    val row = element.asJsonObject
    row.get("consumeBillDTO")?.isJsonObject == true &&
        nonConsumptionBillFields.none { row.get(it)?.isJsonNull == false }
}

private val nonConsumptionBillFields = listOf(
    "rechargeBillDTO", "refundBillDTO", "monthCardBillDTO", "laundryBillDTO"
)

/** 跨项目账单采用 MudLife 的全类型查询，由解析器只保留用水消费记录。 */
suspend fun QzxyService.getProjectBillListSafe(
    month: String,
    session: ProjectAuthContext,
    source: ProjectAuthContext
): BaseResponse<List<BillItem>> = getBillListSafe(
    month = month,
    billRequestType = if (source.projectId == session.projectId) 2 else 0,
    auth = source.fields()
)

suspend fun QzxyService.getVerificationCodeSafe(
    telephone: String,
    secret: String,
    typeId: Int = 3
): BaseResponse<Unit> =
    parse(getVerificationCode(telephone, secret, typeId).awaitString(), Unit::class.java)

suspend fun QzxyService.registerAndLoginSafe(telephone: String, smsCode: String): BaseResponse<LoginData> =
    parse(registerAndLogin(telephone, smsCode).awaitString(), LoginData::class.java)

suspend fun QzxyService.getProjectInfoSafe(): BaseResponse<ProjectInfo> =
    parse(getProjectInfo().awaitString(), ProjectInfo::class.java)

// ── 蓝牙水表通道 ──
//
// 走这三个接口的设备**没有 4G**，手机是网关：服务端只下发费率包（downData），
// 阀由手机通过 BLE 写进设备。详见 docs/蓝牙表适配调研.md

suspend fun QzxyService.bluetoothRateOrderSafe(
    deviceId: String,
    macAddress: String,
    macType: String,
    bigTypeId: String,
    smallTypeId: String,
    protocolType: String,
    randomNumber: String,
    xfModel: String,
    signature: String,
    auth: Map<String, String>
): BaseResponse<BleDownRateData> = parse(
    bluetoothRateOrder(
        deviceId = deviceId,
        macAddress = macAddress,
        macType = macType,
        bigTypeId = bigTypeId,
        smallTypeId = smallTypeId,
        protocolType = protocolType,
        randomNumber = randomNumber,
        xfModel = xfModel,
        signature = signature,
        auth = auth
    ).awaitString(),
    BleDownRateData::class.java
)

internal fun parseBleUploadResponse(json: String): BaseResponse<BleUploadData> {
    val obj = JsonParser().parse(json).asJsonObject
    val success = obj.get("success")?.asBoolean ?: false
    val errorCode = obj.get("errorCode")?.asInt ?: 0
    val errorMessage = obj.get("errorMessage")?.let { if (it.isJsonNull) null else it.asString }
    val msg = obj.get("msg")?.let { if (it.isJsonNull) null else it.asString }
    val dataElement = obj.get("data")
    val data = if (dataElement != null && dataElement.isJsonObject) {
        val d = dataElement.asJsonObject
        fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
            d.get(k)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString
        }
        // 部分学校蓝牙接口金额字段返回浮点数或浮点字符串（如 "0.0" / 0.0），
        // 直接交给 Gson Int? 会抛 JsonSyntaxException 中断补结算；仅明确整数或 0.0 才转 Int，非零小数留空交账单对账。
        fun milliInt(vararg keys: String): Int? = keys.firstNotNullOfOrNull { k ->
            val raw = d.get(k)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString?.trim()
                ?: return@firstNotNullOfOrNull null
            raw.toIntOrNull() ?: raw.toDoubleOrNull()?.takeIf { it == 0.0 }?.let { 0 }
        }
        BleUploadData(
            clData = str("clData"),
            upMoney = milliInt("upMoney", "consumeMoney"),
            upLeadMoney = milliInt("upLeadMoney", "preDeductMoneyAfter"),
            perMoney = milliInt("perMoney", "preDeductMoney"),
            fishTime = str("fishTime", "consumeTime")
        )
    } else null
    return BaseResponse(success, data, errorCode, errorMessage, msg)
}

suspend fun QzxyService.bluetoothUploadDataSafe(
    protocolType: String,
    randomNumber: String,
    xfData: String,
    signature: String,
    auth: Map<String, String>
): BaseResponse<BleUploadData> = parseBleUploadResponse(
    bluetoothUploadData(
        protocolType = protocolType,
        randomNumber = randomNumber,
        xfData = xfData,
        signature = signature,
        auth = auth
    ).awaitString()
)

suspend fun QzxyService.bluetoothFailOrderSafe(
    consumeDate: String,
    signature: String,
    auth: Map<String, String>
): BaseResponse<Unit> = parse(
    bluetoothFailOrder(consumeDate, signature, auth).awaitString(),
    Unit::class.java
)
