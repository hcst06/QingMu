package com.hualala.linyu.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.data.BleArbiter
import com.hualala.linyu.data.BleOrderStop
import com.hualala.linyu.data.BleShowerController
import com.hualala.linyu.data.OrderTimeout
import com.hualala.linyu.data.ProjectAuthRepository
import com.hualala.linyu.data.SettlementEngine
import com.hualala.linyu.utils.MoneyFormat
import com.hualala.linyu.api.ProjectAuthContext
import kotlinx.coroutines.CancellationException
import com.hualala.linyu.data.CloseOutcome
import com.hualala.linyu.data.KeyedTaskRegistry
import com.hualala.linyu.data.OrderPresence
import com.hualala.linyu.data.ShowerController
import com.hualala.linyu.data.ShowerEvents
import com.hualala.linyu.data.ShowerOrderTarget
import com.hualala.linyu.data.monitorSerials
import com.hualala.linyu.utils.AppLogger
import com.hualala.linyu.utils.Notifier
import com.hualala.linyu.utils.PrefsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * 独立于页面监控每笔用水。倒计时只触发停止请求，确认原订单结束后才能结算。
 * 联网表另行轮询服务端，蓝牙表只使用设备应答判断停水。
 */
class ShowerWatchService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchJobs = KeyedTaskRegistry<Job>()
    private val finishingCount = AtomicInteger(0)
    @Volatile private var attachedInUse = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 这个进程可能是被 startForegroundService 冷启动的，
        // PrefsHelper / NetworkModule / AppLogger 都还没初始化
        try {
            ensureInit()
        } catch (_: IllegalStateException) {
            // The service must never try to reconstruct an order from missing encrypted data.
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_MONITOR_EXISTING_ORDER) {
            val target = ShowerOrderTarget.fromIntent(intent)
            val order = target?.currentOrder()
            if (target == null || order == null) {
                // 指令可能在启动前台服务后才失效。已有监控不应被这条旧指令覆盖。
                if (watchJobs.isEmpty() && finishingCount.get() == 0) {
                    startForeground(ID_STALE_STOP, Notifier.minimal(this))
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
            if (finishingCount.get() == 0) {
                val orders = PrefsHelper.getActiveOrders()
                if (orders.size > 1) {
                    attachForeground(inUseNotification(orders))
                } else {
                    attachForeground(Notifier.showInUse(
                        this, target.snCode, order.deviceName.ifEmpty { "热水器" }, target.startedAtMs, target
                    ))
                }
            }
            startWatching(target.snCode)
            return START_STICKY
        }

        // 关水进行中保留现有的前台状态，等关水流程结束时再刷新。
        if (intent?.action == ACTION_REFRESH_NOTIFICATION && finishingCount.get() > 0) {
            return START_STICKY
        }

        // 首页停止和通知栏停止都只接受原订单目标。
        if (intent?.action == ACTION_FINISH || intent?.action == Notifier.ACTION_STOP_SHOWER) {
            val sn = intent.getStringExtra(EXTRA_SNCODE).orEmpty()
            val target = ShowerOrderTarget.fromIntent(intent)
            if (target == null || target.snCode != sn || target.currentOrder() == null) {
                val orders = PrefsHelper.getActiveOrders()
                if (orders.isEmpty()) {
                    if (finishingCount.get() == 0 && watchJobs.isEmpty()) {
                        startForeground(ID_STALE_STOP, Notifier.minimal(this))
                        stopSelf(startId)
                    }
                } else {
                    attachForeground(inUseNotification(orders))
                    monitorSerials(orders).forEach(::startWatching)
                }
                return START_NOT_STICKY
            }
            requestFinish(target, automatic = false)
            return START_STICKY
        }

        if (!PrefsHelper.isLoggedIn) {
            stopSelf()
            return START_NOT_STICKY
        }

        val activeOrders = PrefsHelper.getActiveOrders()
        val requestedSn = intent?.getStringExtra(EXTRA_SNCODE)?.takeIf { it.isNotEmpty() }
        val serials = requestedSn?.let(::listOf) ?: monitorSerials(activeOrders)
        if (serials.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        attachForeground(inUseNotification(activeOrders))
        serials.forEach(::startWatching)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        if (attachedInUse) Notifier.cancelInUse(this)
        super.onDestroy()
    }

    // ════════════════════════════════════════════

    private suspend fun watch(snCode: String) {
        while (currentCoroutineContext().isActive && PrefsHelper.isLoggedIn) {
            val target = ShowerOrderTarget.capture(snCode) ?: return
            val order = target.currentOrder() ?: continue
            val deadline = if (target.startedAtMs > 0) PrefsHelper.autoDisconDeadline(snCode) else 0L
            delay(OrderTimeout.watchDelayMs(order, deadline, System.currentTimeMillis()))

            val current = target.currentOrder() ?: continue
            val bluetooth = PrefsHelper.isBleDevice(snCode)
            if (ShowerController.isClosing(snCode) || snCode in ShowerEvents.stopping.value ||
                (bluetooth && BleArbiter.busySnCode() != null)) {
                delay(1_000)
                continue
            }

            val now = System.currentTimeMillis()
            if (OrderTimeout.watchDelayMs(current, deadline, now) == 0L &&
                ShowerController.claimTimeout(target, now)) {
                // 由独立任务处理，重复点击停止不能取消已经发出的关阀或上传。
                if (requestFinish(target, automatic = true)) return
                continue
            }

            // 蓝牙表在云端可能始终查不到在用订单，不能据此报停。
            if (bluetooth) continue
            when (val status = ShowerController.orderPresence(snCode, current.orderNo)) {
                is OrderPresence.Ended -> if (finish(target, status.replacingOrderOwner)) return
                is OrderPresence.Original -> ShowerController.rememberOpeningNumber(target, status.orderNo)
                OrderPresence.Unknown -> Unit
            }
        }
    }

    private fun requestFinish(target: ShowerOrderTarget, automatic: Boolean): Boolean {
        val sn = target.snCode
        val order = target.currentOrder() ?: return false
        if (!ShowerEvents.beginStop(sn)) return false
        finishingCount.incrementAndGet()
        watchJobs.remove(sn)?.cancel()
        attachForeground(Notifier.showStopping(this, order.deviceName.ifBlank { "热水器" }))
        scope.launch {
            try {
                doFinish(target, automatic)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("停水结果未确认", e)
                if (target.currentOrder() != null) failed(target, automatic)
            }
        }.invokeOnCompletion {
            ShowerEvents.endStop(sn)
            finishingCount.decrementAndGet()
            if (scope.isActive) {
                if (ShowerOrderTarget.capture(sn) != null) startWatching(sn)
                updateForegroundOrStop()
            }
        }
        return true
    }

    /** 轮询发现原订单已结束。只有成功移除原单的任务可以继续查账。 */
    private suspend fun finish(target: ShowerOrderTarget, replacingOrderOwner: Boolean?): Boolean {
        val sn = target.snCode
        val order = target.currentOrder() ?: return false
        val context = try {
            ProjectAuthRepository.forDevice(sn)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (!ShowerController.markFinishedFromWatch(target)) return false
        finishingCount.incrementAndGet()
        currentCoroutineContext()[Job]?.let { watchJobs.remove(sn, it) }
        try {
            settleCloud(target, order.orderNo, order.deviceName.ifBlank { "热水器" }, context,
                automatic = replacingOrderOwner == null, replacingOrderOwner = replacingOrderOwner)
        } finally {
            finishingCount.decrementAndGet()
        }
        return true
    }

    private fun failed(target: ShowerOrderTarget, automatic: Boolean) {
        val order = target.currentOrder() ?: return
        val name = order.deviceName.ifBlank { "热水器" }
        Notifier.showCloseUnconfirmed(this, name, target, automatic)
        ShowerEvents.notifyOrdersRestored()
    }

    /** 手动、通知栏和定时停止共用同一套订单核验与关阀确认。 */
    private suspend fun doFinish(target: ShowerOrderTarget, automatic: Boolean) {
        val sn = target.snCode
        val order = target.currentOrder() ?: return
        val name = order.deviceName.ifBlank { "热水器" }
        if (PrefsHelper.isBleDevice(sn)) {
            val result = BleOrderStop.stop(applicationContext, target, automatic)
            if (result == null || result is BleShowerController.SettleOutcome.CloseFailed) {
                if (result != null || BleArbiter.busySnCode() == null) failed(target, automatic)
                return
            }
            val amount = (result as? BleShowerController.SettleOutcome.Uploaded)?.let {
                MoneyFormat.milliToYuan(it.rawUpMoney)
            }
            val detail = when {
                result is BleShowerController.SettleOutcome.PartialSettlement ->
                    "已停水，结算待确认。请靠近水表重新连接并核对账单"
                result is BleShowerController.SettleOutcome.Uploaded && !result.recordCleared ->
                    "账单已结清，设备清理待确认。请靠近水表核对"
                else -> null
            }
            val elapsed = elapsedSec(target.startedAtMs)
            Notifier.clearStopWarning(this, target)
            if (automatic) Notifier.showAutoClosed(this, name, elapsed, amount, detail)
            else Notifier.showFinished(this, name, elapsed, amount, detail)
            ShowerEvents.notifyFinished(ShowerEvents.Finished(sn, name, elapsed, amount, automatic, target, detail = detail))
            return
        }

        // 自动停止必须有原订单号。不能把到期后查询到的同一账号下一单当成旧单去关。
        if (automatic && order.orderNo.isBlank()) {
            failed(target, true)
            return
        }
        val orderNo = order.orderNo.ifBlank { ShowerController.resolveOrderNo(sn, target) }
        val context = ProjectAuthRepository.forDevice(sn)
        if (target.currentOrder() == null || ShowerController.isClosing(sn)) return
        when (val result = ShowerController.closeValve(sn, orderNo, target)) {
            is CloseOutcome.Closed -> settleCloud(target, orderNo, name, context,
                automatic && result.replacingOrderOwner == null, result.replacingOrderOwner)
            is CloseOutcome.Failed, is CloseOutcome.Unconfirmed -> failed(target, automatic)
        }
    }

    private suspend fun settleCloud(
        target: ShowerOrderTarget, orderNo: String, name: String, context: ProjectAuthContext,
        automatic: Boolean, replacingOrderOwner: Boolean?
    ) {
        val sn = target.snCode
        Notifier.clearStopWarning(this, target)
        val elapsed = elapsedSec(target.startedAtMs)
        val event = ShowerEvents.Finished(sn, name, elapsed, null, automatic, target, replacingOrderOwner)
        if (!automatic) ShowerEvents.notifyFinished(event)
        val noticeId = if (automatic) Notifier.ID_AUTO_CLOSED else Notifier.ID_FINISHED
        val title = if (automatic) "本次用水已自动结束" else "使用结束"
        Notifier.showSettling(this, noticeId, "$title · $name", elapsed)
        val money = try {
            SettlementEngine.settleAmount(orderNo, target.startedAtMs, sn, name, context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        if (automatic) {
            Notifier.showAutoClosed(this, name, elapsed, money)
            ShowerEvents.notifyFinished(event.copy(money = money))
        } else Notifier.showFinished(this, name, elapsed, money)
    }

    /** 关闭常规提醒时也保留前台运行，由 Notifier 提供低优先级的后台提示。 */
    private fun attachForeground(n: android.app.Notification) {
        startForeground(Notifier.ID_IN_USE, n)
        attachedInUse = true
    }

    private fun elapsedSec(startedAt: Long): Int =
        if (startedAt > 0) ((System.currentTimeMillis() - startedAt) / 1000).toInt() else 0

    private fun startWatching(snCode: String) {
        val job = watchJobs.getOrStart(snCode) {
            scope.launch(start = CoroutineStart.LAZY) {
                val self = currentCoroutineContext()[Job] ?: return@launch
                try {
                    watch(snCode)
                } finally {
                    watchJobs.remove(snCode, self)
                    updateForegroundOrStop()
                }
            }
        }
        job.start()
    }

    private fun updateForegroundOrStop() {
        if (watchJobs.isEmpty() && finishingCount.get() == 0) {
            stopSelf()
            return
        }
        if (!PrefsHelper.isLoggedIn || finishingCount.get() > 0) return
        val activeOrders = PrefsHelper.getActiveOrders()
        if (activeOrders.isNotEmpty()) attachForeground(inUseNotification(activeOrders))
    }

    private fun inUseNotification(orders: List<com.hualala.linyu.model.ActiveOrder>): android.app.Notification {
        if (orders.size > 1) return Notifier.showInUseSummary(this, orders.size)
        // ⚠️ 绝不能 `first()`：这里是前台服务的主线程，抛异常 = 整个进程死掉，
        // BLE 连接、计时、结算监控全部陪葬（09-29 实测过一次：蓝牙开阀成功后
        // 活跃订单没落盘，列表为空，进程当场崩掉，水关不了）。
        // 列表为空说明本地状态丢了，用「上次设备」兜底出一条通知，保住服务。
        val order = orders.firstOrNull()
            ?: return Notifier.showInUse(
                this,
                PrefsHelper.lastDeviceSnCode,
                PrefsHelper.lastDeviceName.ifEmpty { "热水器" },
                PrefsHelper.getStartedAt(PrefsHelper.lastDeviceSnCode)
            )
        return Notifier.showInUse(
            this,
            order.snCode,
            order.deviceName.ifEmpty { "热水器" },
            PrefsHelper.getStartedAt(order.snCode)
        )
    }

    private fun deviceNameFor(snCode: String): String =
        ShowerController.activeOrderFor(snCode)?.deviceName?.takeIf { it.isNotEmpty() }
            ?: PrefsHelper.lastDeviceName.ifEmpty { "热水器" }

    private fun ensureInit() {
        if (!PrefsHelper.isInitialized) PrefsHelper.init(applicationContext)
        AppLogger.init(applicationContext)
        NetworkModule.restoreFromPrefs()
    }

    companion object {
        private const val ID_STALE_STOP = 1006
        const val EXTRA_SNCODE = "snCode"
        const val ACTION_FINISH = "com.hualala.linyu.service.ACTION_FINISH"
        private const val ACTION_REFRESH_NOTIFICATION = "com.hualala.linyu.service.REFRESH_NOTIFICATION"
        private const val ACTION_MONITOR_EXISTING_ORDER = "com.hualala.linyu.service.MONITOR_EXISTING_ORDER"

        /** 从设置页更新活跃订单的通知，已有监控任务由 watchJobs 去重。 */
        internal fun refreshNotification(context: Context) {
            if (PrefsHelper.getActiveOrders().isEmpty()) return
            val intent = Intent(context, ShowerWatchService::class.java).setAction(ACTION_REFRESH_NOTIFICATION)
            launch(context, intent, "refresh notification")
        }

        internal fun refreshNotification(context: Context, target: ShowerOrderTarget) {
            if (target.currentOrder() == null) return
            val intent = Intent(context, ShowerWatchService::class.java).setAction(ACTION_MONITOR_EXISTING_ORDER)
            target.putInto(intent)
            launch(context, intent, "monitor existing order")
        }

        /** 开始（或确保正在）监控某台设备 */
        fun start(context: Context, snCode: String) {
            if (snCode.isEmpty()) return
            val i = Intent(context, ShowerWatchService::class.java).apply {
                putExtra(EXTRA_SNCODE, snCode)
            }
            launch(context, i, "start")
        }

        /**
         * 请求结束用水（小组件点停止走这条）。
         *
         * 之所以不直接在小组件里做：关阀 + 结算要 12 秒以上，
         * 超过广播 `goAsync()` 约 10 秒的预算。
         */
        fun finishShower(context: Context, snCode: String, target: ShowerOrderTarget? = ShowerOrderTarget.capture(snCode)) {
            if (snCode.isEmpty()) return
            val i = Intent(context, ShowerWatchService::class.java).apply {
                action = ACTION_FINISH
                putExtra(EXTRA_SNCODE, snCode)
                target?.putInto(this)
            }
            launch(context, i, "finish")
        }

        /**
         * 起服务，失败要**记日志**。
         *
         * 原来这里是 `runCatching {}` 一包了事——启动失败没有任何痕迹，
         * 表现就是「小组件开阀后没有使用中通知，也没有自动关停」，但日志里一片正常，
         * 完全查不出来。Android 12+ 在后台起前台服务本来就可能被拒
         * （`ForegroundServiceStartNotAllowedException`），这属于**预期内**的失败，
         * 降级成普通后台服务再试一次：拿不到前台待遇，但进程还活着就还能监控。
         */
        private fun launch(context: Context, intent: Intent, tag: String) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                AppLogger.w("前台服务启动被拒（$tag）：${e.javaClass.simpleName} ${e.message}，降级为普通服务")
                runCatching { context.startService(intent) }
                    .onFailure { AppLogger.e("普通服务也起不来（$tag）", it) }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ShowerWatchService::class.java)) }
        }
    }
}
