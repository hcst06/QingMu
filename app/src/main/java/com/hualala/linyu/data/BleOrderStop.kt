package com.hualala.linyu.data

import android.content.Context
import com.google.gson.Gson
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.ble.BleConnectResult
import com.hualala.linyu.ble.BleController
import com.hualala.linyu.data.BleShowerController.Session
import com.hualala.linyu.data.BleShowerController.SettleOutcome
import com.hualala.linyu.model.ActiveOrder
import com.hualala.linyu.utils.AppLogger
import com.hualala.linyu.utils.MoneyFormat
import com.hualala.linyu.utils.PrefsHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** 同一水表可能连续开单。订单号缺失时必须能核对原开水时间。 */
internal fun Session.matchesOrder(target: ShowerOrderTarget, order: ActiveOrder): Boolean {
    if (snCode != target.snCode || snCode != order.snCode || authOwner != target.owner ||
        (order.authOwner != null && order.authOwner != authOwner) ||
        (order.projectId != null && projectId != order.projectId) ||
        (order.accountId != null && accountId != order.accountId)) return false
    if (orderNo.isNotBlank() && orderNo != order.orderNo) return false
    if (target.orderNo.isNotBlank() && target.orderNo != order.orderNo) return false
    return if (startedAtMs > 0) startedAtMs == target.startedAtMs
    else orderNo.isNotBlank() && orderNo == order.orderNo // 旧版会话无开始时间
}

internal enum class BleStopAction { IDLE, CLOSE, COLLECT, UNCONFIRMED }

/** 查询不到云端订单很常见。断线后仅凭 MAC、使用中状态或设备随机数不能代替本人订单核验。 */
internal suspend fun bleStopAction(
    state: Int,
    automatic: Boolean,
    verifiedConnection: Boolean,
    orderNo: String,
    queryOwnedOrderNo: suspend () -> String
): BleStopAction {
    val action = when (state) {
        0 -> return BleStopAction.IDLE
        1 -> BleStopAction.CLOSE
        3, 6 -> BleStopAction.COLLECT
        else -> return BleStopAction.UNCONFIRMED
    }
    if (automatic && !verifiedConnection && (orderNo.isBlank() || queryOwnedOrderNo() != orderNo)) {
        return BleStopAction.UNCONFIRMED
    }
    return action
}

/** 用 ApplicationContext 建立的连接由进程持有，退出用水页或销毁 Activity 后服务仍可关阀。 */
internal object BleOrderStop {
    private data class Connection(val ble: BleController, val session: Session)
    private val gson = Gson()
    private val stopping = Mutex()
    @Volatile private var connection: Connection? = null

    val sessionSnCode: String? get() = connection?.session?.snCode

    fun hasLiveSession(target: ShowerOrderTarget): Boolean {
        val order = target.currentOrder() ?: return false
        val active = connection ?: return false
        return active.ble.isReady && active.session.matchesOrder(target, order)
    }

    @Synchronized fun attach(ble: BleController, session: Session, target: ShowerOrderTarget) {
        val order = target.currentOrder()
        val pinned = session.copy(
            startedAtMs = session.startedAtMs.takeIf { it > 0 } ?: target.startedAtMs,
            authOwner = session.authOwner ?: target.owner
        )
        if (order == null || !pinned.matchesOrder(target, order)) {
            ble.disconnect()
            return
        }
        connection?.ble?.takeIf { it !== ble }?.disconnect()
        connection = Connection(ble, pinned)
        PrefsHelper.bleSessionJson = gson.toJson(pinned)
    }

    @Synchronized fun release(preserveSession: Boolean = false) {
        connection?.ble?.disconnect()
        connection = null
        if (!preserveSession) PrefsHelper.bleSessionJson = ""
    }

    private fun savedSession(target: ShowerOrderTarget, order: ActiveOrder): Session? = runCatching {
        gson.fromJson(PrefsHelper.bleSessionJson, Session::class.java)
            ?.takeIf { it.matchesOrder(target, order) && MacFormat.normalize(it.mac) != null }
    }.getOrNull()

    @Synchronized private fun detach(target: ShowerOrderTarget, order: ActiveOrder, finished: Boolean) {
        connection?.takeIf { it.session.matchesOrder(target, order) }?.let {
            it.ble.disconnect()
            connection = null
        }
        if (finished && savedSession(target, order) != null) PrefsHelper.bleSessionJson = ""
    }

    /** null 表示目标失效或其他操作已接管；只有收到关阀确认才移除原单。 */
    suspend fun stop(context: Context, target: ShowerOrderTarget, automatic: Boolean): SettleOutcome? {
        // BLE 仲裁有过期时间；弱网下即使超出该时间，也不能重复上传同一笔消费。
        if (!stopping.tryLock()) return null
        val sn = target.snCode
        try {
            if (!BleArbiter.begin(sn, if (automatic) "timeout" else "manual")) return null
            try {
                return stopExclusive(context, target, automatic)
            } finally {
                BleArbiter.end(sn)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("蓝牙停止异常", e)
            return SettleOutcome.CloseFailed("停水未确认，请靠近水表并重试")
        } finally {
            stopping.unlock()
        }
    }

    private suspend fun stopExclusive(
        context: Context, target: ShowerOrderTarget, automatic: Boolean
    ): SettleOutcome? {
        val sn = target.snCode
        val order = target.currentOrder() ?: return null
        val login = NetworkModule.session()
        val live = connection?.takeIf { it.ble.isReady && it.session.matchesOrder(target, order) }
        val saved = live?.session ?: savedSession(target, order)
        val unconfirmed = SettleOutcome.CloseFailed("无法确认原订单，请靠近水表核对并手动停止")
        if (automatic && saved == null) return unconfirmed
        val address = saved?.mac ?: MacFormat.connectAddressFor(order.deviceMac)
        val ble = live?.ble ?: BleController(context.applicationContext)
        var disconnected = false
        var finished = false
        try {
            if (live == null && ble.connect(address) !is BleConnectResult.Ready) {
                return SettleOutcome.CloseFailed("蓝牙连接失败，请靠近水表后重试")
            }
            val state = ble.query() ?: return unconfirmed
            if (target.currentOrder() == null) return null
            val action = bleStopAction(state.state, automatic, live?.session?.verifiedConnection == true,
                order.orderNo) { ShowerController.queryOrderNo(sn) }
            currentCoroutineContext().ensureActive()
            ProjectAuthRepository.requireCurrent(login)
            if (target.currentOrder() == null) return null
            if (!ble.isReady) return unconfirmed
            val session = saved ?: Session(sn, address, state.protocolType, state.randomNumber,
                "", order.orderNo, order.projectId, order.accountId, target.owner, target.startedAtMs)
            val outcome = when (action) {
                BleStopAction.UNCONFIRMED -> return unconfirmed
                BleStopAction.IDLE -> SettleOutcome.Uploaded(null, recordCleared = true)
                BleStopAction.COLLECT -> BleShowerController.settleClosed(
                    ble, state, session, login.loginCode, login.telephone
                )
                BleStopAction.CLOSE -> {
                    BleShowerController.closeAndSettle(ble, session, login.loginCode, login.telephone) {
                        disconnected = true
                    }
                }
            }
            if (outcome is SettleOutcome.CloseFailed) return outcome
            if (!ShowerController.clearClosedTarget(sn, target)) return null
            finished = true
            if (outcome is SettleOutcome.Uploaded) {
                MoneyFormat.milliToYuan(outcome.rawUpMoney)?.takeIf { it > 0 }
                    ?.let { PrefsHelper.recordConsume(sn, it) }
            }
            return outcome
        } finally {
            if (live == null) ble.disconnect()
            // 关阀流程会重连。原连接的核验结论不能沿用到新的 GATT 连接。
            if (finished || disconnected) detach(target, order, finished)
        }
    }
}
