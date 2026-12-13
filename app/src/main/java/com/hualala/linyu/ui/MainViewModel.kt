package com.hualala.linyu.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.api.getProjectInfoSafe
import com.hualala.linyu.api.getWalletSafe
import com.hualala.linyu.api.queryUsingSafe
import com.hualala.linyu.data.BleArbiter
import com.hualala.linyu.data.CloseOutcome
import com.hualala.linyu.data.OpenOutcome
import com.hualala.linyu.data.ProjectAuthRepository
import com.hualala.linyu.data.deviceInUse
import com.hualala.linyu.data.ownedOrderNo
import com.hualala.linyu.ble.BleController
import com.hualala.linyu.ble.BleConnectResult
import com.hualala.linyu.data.BleShowerController
import com.hualala.linyu.data.ShowerController
import com.hualala.linyu.data.ShowerEvents
import com.hualala.linyu.data.ShowerOrderTarget
import com.hualala.linyu.data.ActiveOrderRepository
import com.hualala.linyu.data.usesBluetoothForStop
import com.hualala.linyu.service.ShowerWatchService
import com.hualala.linyu.model.ActiveOrder
import com.hualala.linyu.model.DeviceInfo
import com.hualala.linyu.model.NearbyDevice
import com.hualala.linyu.model.WalletData
import com.hualala.linyu.utils.AppLogger
import com.hualala.linyu.utils.BluetoothScanner
import com.hualala.linyu.utils.Notifier
import com.hualala.linyu.utils.PrefsHelper
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import com.hualala.linyu.utils.MoneyFormat
import com.hualala.linyu.data.DeviceInfoCache
import com.hualala.linyu.data.MacFormat
import com.hualala.linyu.data.SettlementEngine

/**
 * 开阀失败的原因分类。
 *
 * ⚠️ 界面**只对 [SERVER_REJECTED] 引导去补扣**。把网络异常、设备被占用、结果未知
 * 也归到「有欠费」里，用户就会因为一次 WiFi 掉线被引导去真扣钱。
 */
enum class ShowerErrorKind {
    /** 服务端明确拒绝（欠费、账户异常…）——**只有这一类**和未扣账单有关 */
    SERVER_REJECTED,
    /** 设备正被别人用着 */
    IN_USE_BY_OTHERS,
    /** 开阀结果未知（预算耗尽没确认上） */
    UNKNOWN_RESULT,
    /** 网络异常 */
    NETWORK,
    /** 设备信息不完整 */
    BAD_DEVICE,
}

/** 开阀失败：[message] 给用户看，[kind] 决定界面要不要引导去补扣 */
data class ShowerError(val message: String, val kind: ShowerErrorKind)

class MainViewModel : ViewModel() {

    var walletInfo by mutableStateOf<WalletData?>(null)
    val nearbyDevices = mutableStateListOf<NearbyDevice>()
    private var deviceDetailJob: Job? = null
    var isScanning by mutableStateOf(false)
    var scanStartTime by mutableStateOf(0L)

    var isShowering by mutableStateOf(false)
    var isStartingShower by mutableStateOf(false)
    var isStopping by mutableStateOf(false)

    // ── 蓝牙水表（smallTypeId==1 / isBle）──
    //
    // 与 4G 表最大的不同：**连接必须跨「开阀 → 用水 → 关阀」整段存活**。
    // 蓝牙表的阀是手机直连开的，中途断开连接就没法再关阀了，
    // 所以这两个对象挂在 ViewModel 上，不能像普通请求那样用完即弃。

    /** 当前蓝牙连接。没有进行中的蓝牙用水时为 null */
    private var bleController: BleController? = null

    /** 当前蓝牙用水会话。开阀成功后写入，结算完清空 */
    private var bleSession: BleShowerController.Session? = null

    /**
     * 蓝牙流程的进度文案（null 表示没在进行）。
     *
     * 蓝牙开阀比 4G 表慢得多——要连设备、等状态帧、下费率、写费率包，
     * 全程好几秒，不给反馈用户会以为卡死。
     */
    var bleProgress by mutableStateOf<String?>(null)
        private set

    /**
     * 云端开阀返回 306 时暂存这里，等用户在确认框里决定要不要改用蓝牙。
     *
     * 非 null 即表示「弹框正在显示」。用户确认或取消后清空。
     */
    var bleRetryDevice by mutableStateOf<DeviceInfo?>(null)
        private set

    /** 蓝牙直连确认处于非空闲占用态的 snCode 集合，防止被云端 `tcpDevice/using/query` 的空响应抹掉。 */
    private val bleOccupiedSn = mutableSetOf<String>()

    /**
     * 用户在确认框里选了「用蓝牙重试」。
     *
     * 先记下这台设备（`markBleDevice`），再走蓝牙流程——
     * **先记再看结果**：万一蓝牙连接超时（用户走远了），标记还是要保住的，
     * 否则下次又要问一遍。真猜错了（连上但没有水控服务）会自动撤销。
     */
    fun confirmBleRetry() {
        val device = bleRetryDevice ?: return
        if (isStartingShower || isStopping || isShowering || selectedDevice?.snCode != device.snCode ||
            !PrefsHelper.isLoggedIn || isDeviceActive(device.snCode) || PrefsHelper.getActiveOrders().isNotEmpty()) {
            dismissBleRetry()
            toastMessage = "请重新核对设备和订单"
            return
        }
        bleRetryDevice = null
        PrefsHelper.markBleDevice(device.snCode)
        isStartingShower = true
        sessionScope().launch {
            try {
                showerError = null
                showerSnCode = device.snCode
                startBleShower(device, phone, device.snCode)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLogger.e("蓝牙重试异常", t)
                showerError = ShowerError("蓝牙开启失败，请重试", ShowerErrorKind.NETWORK)
            } finally {
                isStartingShower = false
            }
        }
    }

    /** 用户放弃蓝牙方式 */
    fun dismissBleRetry() {
        bleRetryDevice = null
    }

    /**
     * 服务端「设备不在线」的业务错误码。
     *
     * ⚠️ 用它判断，**不要匹配文案**（之前就是匹配「不在线」三个字，太脆：
     * 措辞会随学校和服务端版本变，而且我们只能覆盖到自己见过的说法）。
     */
    private val ERROR_DEVICE_OFFLINE = 306
    var showerRemaining by mutableStateOf("0.00")
    var showerConsumed by mutableStateOf(0.0)
    var showerPreDeduct by mutableStateOf(0.0)
    var showerElapsedSec by mutableStateOf(0)
    var autoDisConSec by mutableStateOf(0)   // 自动关停剩余秒数，0 = 未知
    var showerError by mutableStateOf<ShowerError?>(null)
    var toastMessage by mutableStateOf<String?>(null)

    // ── 自动关停确认弹窗 ──
    var showAutoCloseDialog by mutableStateOf(false)
    var autoCloseDeviceName by mutableStateOf("")
    var autoCloseElapsed by mutableStateOf(0)
    private var showerPageTarget: ShowerOrderTarget? = null
    private var autoCloseTarget: ShowerOrderTarget? = null
    /** 自动关停那笔的金额。**null = 没拿到**，和 0.0（确实没花钱）不是一回事 */
    var autoCloseConsumed by mutableStateOf<Double?>(null)
    var autoCloseLoading by mutableStateOf(false)

    var kickedOut by mutableStateOf(false)

    var lastDeviceName by mutableStateOf("")
    var lastDeviceMac by mutableStateOf("")
    var lastDeviceSnCode by mutableStateOf("")
    var lastDeviceEmoji by mutableStateOf("🚿")

    var selectedDevice by mutableStateOf<DeviceInfo?>(null)
    var showDeviceDetail by mutableStateOf(false)

    /**
     * 已查询到占用的设备（按 snCode 索引）。值表示是否已确认是自己的订单。
     *
     * ⚠️ 原先是一个全局 `isOwner` 布尔，而 [refreshDeviceStatus] 是**异步**的——
     * 快速切换设备时，A 的响应回来会盖到 B 上（「A 是别人的」串成 B 的状态，
     * 详情弹窗的按钮就会错灰或错亮）。改成按 snCode 存：谁的结果写谁，互不干扰。
     */
    private val ownerBySn = mutableStateMapOf<String, Boolean>()

    /** 未查询到归属时，只允许恢复有本地记录的用水。 */
    fun isOwnerFor(snCode: String): Boolean = ownerBySn[snCode] ?: activeOrders.any {
        it.snCode == snCode && (it.orderNo.isNotBlank() || PrefsHelper.getStartedAt(snCode) > 0L)
    }

    /** 当前选中设备是否归自己（设备详情弹窗用） */
    val isOwner: Boolean get() = selectedDevice?.snCode?.let { isOwnerFor(it) } == true

    // ── 多设备活跃订单 ──
    val activeOrders = mutableStateListOf<ActiveOrder>()

    // 用于当前洗澡的设备 snCode
    private var showerSnCode: String? = null
    /** 自动关停后页面可能仍等待确认，以当前设备的活跃订单判断是否还在使用。 */
    val isShowerDeviceActive: Boolean
        get() = activeOrders.any { it.snCode == showerSnCode }

    private var currentOrderNo: String? = null
    /** 本轮扫描里已经发起过设备信息查询的 MAC（见 [addDevice]）；[startScan] 时清空 */
    private val queriedThisScan = mutableSetOf<String>()
    private val gson = Gson()
    private var scanner: BluetoothScanner? = null
    private var timerJob: Job? = null
    private var orderPollJob: Job? = null
    private var kickWatchJob: Job? = null

    /**
     * 会话级协程作用域。
     *
     * 所有"发请求"的任务都挂在这上面，而不是直接挂 viewModelScope——
     * 这样被挤号 / 退出登录时可以把它们**整体取消**。
     *
     * 为什么必须整体取消：这些请求是拿旧 loginCode 发出去的，
     * 响应可能在用户已经重新登录之后才回来，里面写着"登录失效"。
     * 若不掐断，`checkKick` 会拿旧会话的失败去清掉**新会话**的凭证，
     * 表现就是"被挤下线后重新登录，刚进去又被弹出来"。
     */
    private var sessionJob = SupervisorJob(viewModelScope.coroutineContext[Job])
    private fun sessionScope() = CoroutineScope(viewModelScope.coroutineContext + sessionJob)

    init {
        // 让小组件服务知道「App 还活着、可能握着 BLE 连接」（见 BleArbiter）
        BleArbiter.appAlive = true
        // 用水结束由 ShowerWatchService 检测（它会清理本地状态并发通知），
        // 这里只负责界面收尾：同步内存状态 + 弹确认框。
        // App 不在前台时这个事件没人收，也没关系——服务那边已经处理完了。
        viewModelScope.launch {
            ShowerEvents.finished.collect { onShowerFinishedFromService(it) }
        }
        // 关阀未确认时服务会把活跃订单**放回去**（见 restoreActiveOrder）。那件事发生在
        // `finished` 之后，而上面那个处理已经调 `finishShower` 把设备从内存里删了——
        // 不在这里重新读一次 Prefs，内存和 Prefs 就会一直对不上。
        viewModelScope.launch {
            ShowerEvents.ordersRestored.collect {
                syncActiveOrdersFromPrefs()
            }
        }
        // 通知栏「结束使用」按钮 / 小组件的「关闭」对蓝牙表：服务发来请求，
        // App 若还持有这台设备的 BLE 连接就用自己的连接关阀（更稳），否则**重连设备**再关。
        viewModelScope.launch {
            ShowerEvents.stopBleRequest.collect { target ->
                AppLogger.i("收到服务请求停止蓝牙用水 ${target.snCode}")
                stopBleShower(target)
            }
        }
    }

    private var walletLoadJob: Job? = null
    private var schoolNameLoadJob: Job? = null
    private var freshnessOwner: String = ""
    private var lastWalletLoadedAtMs: Long = 0L
    private var schoolNameLoadedInSession: Boolean = false
    private var appBackgroundedAtMs: Long = 0L

    private fun ensureFreshnessOwner(owner: String): Boolean {
        if (owner.isBlank()) return false
        if (freshnessOwner != owner) {
            resetSessionFreshness()
            freshnessOwner = owner
        }
        return true
    }

    private fun resetSessionFreshness() {
        freshnessOwner = ""
        lastWalletLoadedAtMs = 0L
        schoolNameLoadedInSession = false
        appBackgroundedAtMs = 0L
        walletLoadJob = null
        settlementJob = null
        pendingCount = 0
        walletLoading = false
        walletStale = false
        schoolNameLoadJob = null
    }

    private fun invalidateFinancialFreshness() {
        lastWalletLoadedAtMs = 0L
    }

    fun onAppBackgrounded() {
        if (isScanning) stopDiscovery()
        appBackgroundedAtMs = System.currentTimeMillis()
    }

    fun onAppForegrounded() {
        val awayFrom = appBackgroundedAtMs
        if (awayFrom <= 0L) return
        appBackgroundedAtMs = 0L
        invalidateFinancialFreshness()
        if (!PrefsHelper.isLoggedIn || isStartingShower || isStopping) return
        if (com.hualala.linyu.data.RefreshThrottlePolicy.shouldRefreshOnForeground(awayFrom, System.currentTimeMillis())) {
            refreshWallet(force = true)
        }
    }

    /** 只在当前登录会话中显示服务端返回的余额。 */
    var walletBalance by mutableStateOf<Double?>(null)
        private set
    var walletLoading by mutableStateOf(false)
        private set
    var walletStale by mutableStateOf(false)
        private set

    var phone by mutableStateOf(PrefsHelper.telephone)

    var schoolName by mutableStateOf(PrefsHelper.schoolName)
        private set

    /** 只持有 ApplicationContext，用于用水期间的前台通知。 */
    private var appContext: Context? = null

    var pendingCount by mutableStateOf(0)
        private set
    private var settlementJob: Job? = null

    /** Queries existing bills only. Never creates a payment, a new order, or a replacement order. */
    private fun checkOutstandingBills() {
        if (settlementJob?.isActive == true) return
        val session = NetworkModule.session()
        val pending = PrefsHelper.getPendingSettlements().filter { it.authOwner == session.owner }
        pendingCount = pending.size
        if (pending.isEmpty()) return
        settlementJob = sessionScope().launch {
            try {
                val result = SettlementEngine.reconcilePending(pending)
                ProjectAuthRepository.requireCurrent(session)
                // A new order for the same device may have appeared since the request.
                val handled = pending - result.remaining.toSet()
                val current = PrefsHelper.getPendingSettlements().filterNot { it in handled }
                PrefsHelper.savePendingSettlements(current)
                pendingCount = current.count { it.authOwner == session.owner }
                result.updates.singleOrNull()?.let {
                    if (!isShowering && !isStopping && !isStartingShower && toastMessage == null)
                        toastMessage = "上次用水已出账 " + MoneyFormat.withSymbol(it.amount)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Preserve unconfirmed settlements for a later refresh. */ }
        }
    }

    fun initManagers(context: Context) {
        appContext = context.applicationContext
        if (scanner == null) scanner = BluetoothScanner(context.applicationContext, { addDevice(it) }, { ok -> onScanTimeout(ok) })

        lastDeviceName = PrefsHelper.lastDeviceName
        lastDeviceMac = PrefsHelper.lastDeviceMac
        lastDeviceSnCode = PrefsHelper.lastDeviceSnCode
        lastDeviceEmoji = PrefsHelper.lastDeviceEmoji

        // 恢复所有活跃订单
        val saved = PrefsHelper.getActiveOrders()
        activeOrders.clear()
        activeOrders.addAll(saved.filter { ShowerOrderTarget.capture(it) != null })
        activeOrders.forEach { ShowerWatchService.start(context.applicationContext, it.snCode) }
    }

    override fun onCleared() {
        super.onCleared()
        BleArbiter.appAlive = false
        stopTimer()
        sessionJob.cancel()
        scanner?.stopScan()
    }

    fun startScan() {
        if (!PrefsHelper.isLoggedIn || isScanning || isShowering || isStartingShower || isStopping || checkingDevice) return
        scanFailed = false
        nearbyDevices.clear(); ownerBySn.clear(); bleOccupiedSn.clear()
        // 新一轮扫描 = 允许对每台设备再查一次（见 addDevice）
        queriedThisScan.clear()
        isScanning = true; scanStartTime = System.currentTimeMillis(); scanner?.startScan()
    }
    /** 扫描期间保持行的位置稳定，结束后再按信号强度排序。 */
    fun onScanTimeout(ok: Boolean) {
        val e = System.currentTimeMillis() - scanStartTime
        if (e < 600) sessionScope().launch { delay(600 - e); isScanning = false }
        else isScanning = false
        if (!ok) { scanFailed = true; return }

        // ⚠️ 扫描**结束后**才按信号强度排一次序。
        //
        // 原先列表是纯插入顺序（谁先被扫到谁在前面）。寝室场景只有一两台设备时无所谓，
        // 但**公共澡堂**完全不是这回事：一间屋十二个位置、几个屋子连在一起，
        // 一次能扫到几十上百台，按扫描顺序排列等于让用户在一堆设备名里大海捞针，
        // 根本找不到自己站的那个位置。
        //
        // 按 RSSI 降序后排在最前面的，就是离手机最近的那一台——澡堂里也就是
        // 用户面前这个位置，通常正是他要开的那个。
        //
        // ⚠️ **必须是扫描结束后排，不能实时排**。扫描过程中 RSSI 一直在小幅波动，
        // 实时重排会让列表不停跳动，用户正要点的时候被挪走，直接点错设备——
        // 点错在澡堂里意味着替别人付了水费。结束后排一次既有正确的顺序，又不会跳。
        val sorted = nearbyDevices.sortedByDescending { it.rssi }
        nearbyDevices.clear()
        nearbyDevices.addAll(sorted)

    }

    var checkingDevice by mutableStateOf(false)
        private set
    var checkedSerial by mutableStateOf<String?>(null)
        private set
    var scanFailed by mutableStateOf(false)
        private set

    fun closeDetails() {
        deviceDetailJob?.cancel()
        showDeviceDetail = false
        checkingDevice = false
        checkedSerial = null
        if (!isShowering && !isStartingShower) selectedDevice = null
    }

    /** Both QR and nearby selection go through the same review. Selecting never opens a valve. */
    fun selectDevice(identifier: String) {
        if (!PrefsHelper.isLoggedIn || isShowering || isStartingShower || isStopping ||
            identifier.isBlank() || identifier.length > 128) return
        stopDiscovery()
        closeDetails()
        val owner = NetworkModule.session()
        checkingDevice = true
        deviceDetailJob = sessionScope().launch {
            try {
                val result = DeviceInfoCache.load(identifier)
                ProjectAuthRepository.requireCurrent(owner)
                val info = result.data
                if (!result.success || info == null || !info.hasDeviceIdentity) {
                    checkKick(result.displayMessage)
                    toastMessage = "没有找到这台设备，请核对机身二维码"
                    return@launch
                }
                selectedDevice = info
                showDeviceDetail = true
                val available = refreshDeviceStatus(info.snCode, info)
                ProjectAuthRepository.requireCurrent(owner)
                // Offline meters check actual occupancy locally in the normal BLE transaction.
                if (available || info.needsBluetoothControl || PrefsHelper.isBleDevice(info.snCode)) {
                    checkedSerial = info.snCode
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkKickEx(e)
                toastMessage = "设备信息暂时不可用，请检查网络后重试"
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == true) checkingDevice = false
            }
        }
    }

    fun stopDiscovery() {
        scanner?.stopScan()
        isScanning = false
    }

    private suspend fun refreshDeviceStatus(snCode: String, discovered: DeviceInfo? = null): Boolean {
        try {
            val session = NetworkModule.session()
            val context = ProjectAuthRepository.forDevice(snCode, discovered)
            val q = NetworkModule.apiService.queryUsingSafe(snCode = snCode,
                auth = context.fields())
            ProjectAuthRepository.requireCurrent(session)
            when (q.deviceInUse) {
                true -> {
                    val orderNo = q.ownedOrderNo(snCode)
                    if (orderNo != null) bleOccupiedSn.remove(snCode)
                    ownerBySn[snCode] = orderNo != null
                    if (orderNo != null) {
                        val info = discovered ?: selectedDevice?.takeIf { it.snCode == snCode }
                            ?: nearbyDevices.firstOrNull { it.deviceInfo?.snCode == snCode }?.deviceInfo
                        if (info != null) {
                            val saved = activeOrders.firstOrNull { it.snCode == snCode }
                            if (saved == null || saved.orderNo.isBlank()) {
                                ShowerController.ensureActiveOrder(snCode, orderNo, info)
                                syncActiveOrdersFromPrefs()
                            }
                        }
                        clearOccupiedIfStale(snCode)
                    }
                }
                false -> {
                    // ⚠️ 蓝牙水表不走 tcpDevice 通道，`queryUsing` 永远返回 success=true, data=null（deviceInUse=false）。
                    // 若刚刚已通过蓝牙 0x23 实测确认该表被占用，绝不能被云端空结果把 ownerBySn 抹掉，
                    if (snCode !in bleOccupiedSn) {
                        ownerBySn.remove(snCode)
                        clearOccupiedIfStale(snCode)
                    }
                }
                null -> checkKick(q.displayMessage)
            }
            return q.deviceInUse != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { return false }
    }

    private fun clearOccupiedIfStale(snCode: String) {
        if (PrefsHelper.occupiedSnCode != snCode) return
        PrefsHelper.clearOccupied()
        AppLogger.i("设备已空闲（$snCode），清掉小组件的「占用中」标记")
    }

    private fun loadDeviceAndStart(phone: String, mac: String, snCode: String, target: ShowerOrderTarget? = null) {
        if (isShowering || isStartingShower || isStopping) return
        isStartingShower = true
        sessionScope().launch {
            val device = try {
                val resp = DeviceInfoCache.load(mac)
                resp.data?.takeIf { resp.success && it.snCode == snCode }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                isStartingShower = false
            }
            if (device == null) {
                toastMessage = "获取设备信息失败"
                return@launch
            }
            if (target != null && target.currentOrder() == null) {
                toastMessage = "原订单已结束"
                return@launch
            }
            if (target == null || target.currentOrder() == null) return@launch
            selectedDevice = device
            startShower(phone, target)
        }
    }

    internal fun startShower(phone: String, restoreTarget: ShowerOrderTarget? = null) {
        if (isShowering || isStartingShower || isStopping) return
        val device = selectedDevice ?: return
        val snCode = device.snCode
        if (snCode.isNullOrBlank()) { showerError = ShowerError("设备信息不完整", ShowerErrorKind.BAD_DEVICE); return }
        if (restoreTarget != null && (restoreTarget.snCode != snCode || restoreTarget.currentOrder() == null)) {
            toastMessage = "原订单已结束"
            return
        }

        if (restoreTarget == null) {
            if (checkingDevice || checkedSerial != snCode || !showDeviceDetail || !PrefsHelper.isLoggedIn ||
                isDeviceActive(snCode) || PrefsHelper.getActiveOrders().isNotEmpty() || !device.isBathMeter()) {
                toastMessage = "设备或订单状态已变化，请重新选择"
                return
            }
            checkedSerial = null
            showDeviceDetail = false
        }
        stopDiscovery()
        isStartingShower = true
        sessionScope().launch {
            try {
                showerError = null
                showerSnCode = snCode

                // ① 用户之前确认过这台需要蓝牙（或服务端明确标了 isBle）→ 直接走蓝牙，
                //    不再白试一次云端、再吃一句 306；绝不把 4G 云端表导向蓝牙强制关阀
                // ② 否则按普通设备走云端；万一回 306，会在下面弹框问用户要不要改用蓝牙
                if (device.needsBluetoothControl || PrefsHelper.isBleDevice(snCode)) {
                    startBleShower(device, phone, snCode, restoreTarget = restoreTarget)
                    return@launch
                }
                // 「查询是否已有订单 → 开阀 → 轮询确认 → 落盘」这套流程在 ShowerController 里，
                val outcome = ShowerController.openValve(snCode, device, restoreTarget = restoreTarget)

                when (outcome) {
                    is OpenOutcome.Resumed -> {
                        syncActiveOrdersFromPrefs()
                        // 恢复订单：从持久化恢复自动关停剩余时间
                        enterShowerState(outcome.orderNo, snCode, device, PrefsHelper.getAutoDisconRemain(snCode))
                    }

                    is OpenOutcome.Opened -> {
                        syncActiveOrdersFromPrefs()
                        val orderNo = ShowerController.activeOrderFor(snCode)?.orderNo?.takeIf { it.isNotBlank() }
                        enterShowerState(orderNo, snCode, device, outcome.autoDiscon)
                        if (orderNo == null) startOrderPoll(snCode)
                    }

                    /**
                     * 设备被别人用着。
                     *
                     * App 内正常情况下走不到这里——设备详情弹窗早就用 `isOwner`
                     * 把按钮置灰了。留着这个分支是为了：万一以后从别的入口绕进来
                     * （比如扫码头、小组件深链），也不会把别人的订单当成自己的。
                     */
                    is OpenOutcome.InUseByOthers -> {
                        if (restoreTarget != null && !ShowerController.isRunning(snCode)) {
                            syncActiveOrdersFromPrefs()
                            ownerBySn[snCode] = false
                            invalidateFinancialFreshness()
                        }
                        if (restoreTarget == null) showerError = ShowerError(outcome.message, ShowerErrorKind.IN_USE_BY_OTHERS)
                        else toastMessage = com.hualala.linyu.utils.UserFeedback.message(outcome.message)
                    }

                    is OpenOutcome.Failed -> {
                        if (restoreTarget != null && !ShowerController.isRunning(snCode)) {
                            syncActiveOrdersFromPrefs()
                            ownerBySn.remove(snCode)
                            invalidateFinancialFreshness()
                        }
                        // 306「设备不在线」：**这台很可能就是蓝牙表**（云端到不了它）。
                        // 弹框问用户要不要改用手机蓝牙——这是唯一可靠的判别方式：
                        // 服务端不给字段、参考项目也不判断，只有用户站在设备旁才知道。
                        if (restoreTarget == null && outcome.errorCode == ERROR_DEVICE_OFFLINE &&
                            device.macAddress.isNotBlank()
                        ) {
                            bleRetryDevice = device
                        }
                        if (restoreTarget == null) showerError = ShowerError(outcome.message, ShowerErrorKind.SERVER_REJECTED)
                        else toastMessage = outcome.message
                        checkKick(outcome.kickHint)
                    }

                    OpenOutcome.Unknown -> {
                        // 开阀请求已受理，轮询结束后仍无确认，保持未知状态。
                        showerError = ShowerError(
                            "开启结果未确认，请检查是否出水，勿重复开启",
                            ShowerErrorKind.UNKNOWN_RESULT
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkKickEx(e)
                if (!isShowering) {
                    showerError = ShowerError(e.message ?: "网络错误", ShowerErrorKind.NETWORK)
                }
            } finally { isStartingShower = false }
        }
    }

    /**
     * 蓝牙表开阀。
     *
     * 与 [startShower] 主体（4G 表）的区别：
     *
     * | | 4G 表 | 蓝牙表 |
     * |---|---|---|
     * | 连接 | 无需连接 | **必须先连上设备**，还要保持在范围内 |
     * | 耗时 | 1~2 秒 | 数秒（连接 + 等状态帧 + 下费率 + 写费率包） |
     * | 自动关停 | 服务端下发时间 | 设备自己管 |
     *
     * ⚠️ 这里**不 disconnect**——连接要留给后面的关阀用。
     * 蓝牙表的阀是手机开的，断开连接就再也关不上了。
     */
    private suspend fun startBleShower(
        device: DeviceInfo,
        phone: String,
        snCode: String,
        restoreTarget: ShowerOrderTarget? = null,
    ) {
        val ctx = appContext
        if (ctx == null) {
            showerError = ShowerError("应用上下文丢失，请重试", ShowerErrorKind.UNKNOWN_RESULT)
            return
        }

        // 蓝牙通道互斥：小组件服务可能正在操作同一台设备，两边同时 connectGatt 会互抢连接
        if (!BleArbiter.begin(snCode, "app")) {
            showerError = ShowerError("该设备正在处理其他蓝牙操作，请稍候再试", ShowerErrorKind.UNKNOWN_RESULT)
            return
        }

        val ble = bleController ?: BleController(ctx).also { bleController = it }

        bleProgress = "正在连接设备…"
        val result = try {
            BleShowerController.openValve(
                ble = ble,
                device = device,
                loginCode = PrefsHelper.loginCode,
                telephone = phone,
                restoreTarget = restoreTarget,
                onProgress = { bleProgress = it }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            AppLogger.e("蓝牙开阀异常", t)
            null
        } finally {
            // 临界区（连设备 + 开阀）结束即释放，后面的状态处理不需要独占
            BleArbiter.end(snCode)
        }
        bleProgress = null

        when (result) {
            is BleShowerController.OpenOutcome.Opened -> {
                bleOccupiedSn.remove(snCode)
                ownerBySn[snCode] = true
                bleSession = result.session
                // 会话落盘：小组件服务是另一个入口，关阀时要读它（App 退出也能关阀）
                PrefsHelper.bleSessionJson = gson.toJson(result.session)
                // ✅ 开阀成功 ⇒ 这台**确实**是蓝牙表，记下来，以后直接走蓝牙
                PrefsHelper.markBleDevice(snCode)
                AppLogger.i("蓝牙开阀成功，进入使用页")
                // 蓝牙表没有服务端下发的自动关停时间，第四项传 0
                enterShowerState(null, snCode, device, 0)
            }

            is BleShowerController.OpenOutcome.Resumed -> {
                bleOccupiedSn.remove(snCode)
                ownerBySn[snCode] = true
                // 恢复用水：设备本来就在出水，不再写费率包、不再重新开阀。
                // 沿用当前 BLE 连接（session）进入使用页，让用户能继续计时、也能关阀。
                bleSession = result.session
                PrefsHelper.bleSessionJson = gson.toJson(result.session)
                AppLogger.i("蓝牙恢复用水，进入使用页")
                enterShowerState(null, snCode, device, 0)
            }

            is BleShowerController.OpenOutcome.Recovered -> {
                bleOccupiedSn.remove(snCode)
                ownerBySn.remove(snCode)
                if (restoreTarget != null) {
                    ShowerController.clearClosedTarget(snCode, restoreTarget)
                    syncActiveOrdersFromPrefs()
                    invalidateFinancialFreshness()
                } else if (ShowerController.isRunning(snCode)) {
                    ShowerController.markFinished(snCode)
                    syncActiveOrdersFromPrefs()
                    invalidateFinancialFreshness()
                }
                // 补结算完成：上一笔遗留账单已结清，但设备要等下次 rateOrder 才生成新
                // randomNumber，立刻开阀会 226。用 toast 温和提示，让用户重新点开阀。
                AppLogger.i("蓝牙补结算完成，提示重新开阀")
                releaseBle()
                toastMessage = com.hualala.linyu.utils.UserFeedback.message(result.message)
            }

            is BleShowerController.OpenOutcome.NotBleDevice -> {
                // 连上了但没有水控服务 ⇒ 用户当初猜错了（例如对纯 4G 表点了蓝牙开启或强制换单）。
                // **自动撤销标记**，以后不再对这台设备尝试蓝牙——
                // 否则用户每次开阀都要白等一次连接超时。
                PrefsHelper.unmarkBleDevice(snCode)
                bleOccupiedSn.remove(snCode)
                showerError = ShowerError(
                    "这台设备不支持蓝牙控制，已切回普通方式，请重试",
                    ShowerErrorKind.BAD_DEVICE
                )
                releaseBle()
            }

            is BleShowerController.OpenOutcome.Occupied -> {
                PrefsHelper.markBleDevice(snCode)
                bleOccupiedSn.add(snCode)
                ownerBySn[snCode] = false
                releaseBle()
                showerError = ShowerError(result.message, ShowerErrorKind.IN_USE_BY_OTHERS)
            }

            is BleShowerController.OpenOutcome.Failed -> {
                // ⚠️ 这里**不撤销标记**：可能是走远了、设备忙、蓝牙没开，
                // 但设备本身大概率确实是蓝牙表。撤销了反而要用户重新确认一遍。
                showerError = ShowerError(result.message, ShowerErrorKind.SERVER_REJECTED)
                releaseBle()
            }

            is BleShowerController.OpenOutcome.Unconfirmed -> {
                showerError = ShowerError(result.message, ShowerErrorKind.UNKNOWN_RESULT)
                // ⚠️ **故意不断开**：费率包可能已经写进设备、水正在流，
                // 断开等于把唯一的关阀通道也扔掉了。留在使用页让用户能停。
            }

            null -> {
                showerError = ShowerError("蓝牙开阀失败，请重试", ShowerErrorKind.NETWORK)
                releaseBle()
            }
        }
    }

    /**
     * 释放蓝牙连接。
     *
     * ⚠️ 只在**确定没有进行中的用水**时调用。蓝牙表断开后无法再关阀，
     * 所以「开阀未确认」那种情况必须保留连接。
     */
    private fun releaseBle() {
        bleController?.disconnect()
        bleController = null
        bleSession = null
        // 会话已结束/失效，落盘那份也要清——否则小组件会拿一条过期会话去关阀
        PrefsHelper.bleSessionJson = ""
    }

    /**
     * 把活跃订单从 Prefs 重新读回内存。
     * Prefs 是唯一事实来源——ShowerController 可能在没有这个 ViewModel 的情况下改过它
     * （例如用户在桌面小组件里开了阀）。
     */
    fun syncActiveOrdersFromPrefs() {
        val saved = PrefsHelper.getActiveOrders()
        activeOrders.clear(); activeOrders.addAll(saved.filter { ShowerOrderTarget.capture(it) != null })
    }

    /** 开阀后订单号还没生成，轮询把它补上 */
    private fun startOrderPoll(snCode: String) {
        orderPollJob?.cancel()
        orderPollJob = sessionScope().launch {
            for (i in 0..10) {
                delay(800)
                if (showerSnCode != snCode || currentOrderNo != null) break
                try {
                    val p = NetworkModule.apiService.queryUsingSafe(snCode = snCode,
                        auth = com.hualala.linyu.data.ProjectAuthRepository.forDevice(snCode).fields())
                    if (showerSnCode != snCode || currentOrderNo != null) break
                    val orderNo = p.ownedOrderNo(snCode)
                    if (orderNo != null) {
                        currentOrderNo = orderNo
                        updateOrderNo(snCode, orderNo)
                    } else if (p.deviceInUse != true) checkKick(p.displayMessage)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { checkKickEx(e) }
            }
        }
    }

    private fun updateOrderNo(snCode: String, orderNo: String) {
        if (orderNo.isBlank()) return
        ActiveOrderRepository.update { orders ->
            val i = orders.indexOfFirst { it.snCode == snCode && it.orderNo.isBlank() }
            if (i >= 0) orders[i] = orders[i].copy(orderNo = orderNo)
        }
        syncActiveOrdersFromPrefs()
    }

    private fun enterShowerState(orderNo: String?, snCode: String, device: DeviceInfo, autoDiscon: Int = 0) {
        currentOrderNo = orderNo; isShowering = true
        showerPreDeduct = device.withholdMoney; showerConsumed = 0.0
        showerRemaining = MoneyFormat.format(device.withholdMoney)
        // 自动关停倒计时。界面上的秒数无条件跟随传入值；
        // 持久化的截止时间只在没有时才写——恢复订单时传入的本身就是「剩余秒数」，
        // 若用无条件覆盖的写法会把它当成新的完整时长，倒计时会越恢复越长
        if (autoDiscon > 0) {
            autoDisConSec = autoDiscon
            if (PrefsHelper.getAutoDisconRemain(snCode) <= 0) {
                PrefsHelper.setAutoDisconRemain(snCode, autoDiscon)
            }
        }

        val st = PrefsHelper.getStartedAt(snCode)
        showerElapsedSec = if (st > 0) ((System.currentTimeMillis() - st) / 1000).toInt() else {
            PrefsHelper.setStartedAt(snCode, System.currentTimeMillis()); 0
        }
        showerPageTarget = ShowerOrderTarget.capture(snCode)

        lastDeviceName = device.displayName; lastDeviceMac = device.macAddress; lastDeviceSnCode = snCode; lastDeviceEmoji = device.typeEmoji
        PrefsHelper.lastDeviceName = device.displayName; PrefsHelper.lastDeviceMac = device.macAddress
        PrefsHelper.lastDeviceSnCode = snCode; PrefsHelper.lastDeviceEmoji = device.typeEmoji
        PrefsHelper.lastDeviceRawName = device.deviceName   // 寝室筛选用，见 PrefsHelper

        // 交给前台服务持续监控：超时自动关停、被外部关闭，都要能立刻发现。
        // 这两件事以前挂在下头的 timerJob 上，退出洗澡页就被 cancel 了。
        appContext?.let { ShowerWatchService.start(it, snCode) }

        // ⚠️ 这个计时器现在只做一件事：每秒刷新界面上显示的「已用时长」。
        //
        // 它以前还兼职做「倒计时递减」和「每 15 秒轮询订单状态」，但那两件事挂在这里
        // 有两个致命问题：`minimizeShower()` 会 cancel 它（退出洗澡页就没人管了），
        // 从小组件开阀时更是压根不会启动。现在都搬进 ShowerWatchService 了。
        //
        // 倒计时也从「每秒减一」改成了直接读 Prefs——那里存的是截止**时间戳**，
        // 按当前时间算出来，不会因为协程被延迟而慢慢走偏。
        timerJob?.cancel()
        timerJob = sessionScope().launch {
            while (isShowering) {
                delay(1000)
                val st = PrefsHelper.getStartedAt(snCode)
                if (st > 0) {
                    showerElapsedSec = ((System.currentTimeMillis() - st) / 1000).toInt()
                    autoDisConSec = PrefsHelper.getAutoDisconRemain(snCode)
                }
            }
        }
    }

    /**
     * 回到前台时对齐一次洗澡状态。
     *
     * [ShowerEvents] 是**没有 replay 的进程内事件**——正常情况下服务发、界面收，
     * 但万一漏了（事件发出时收集器恰好没就绪、或者进程被重建），
     * 用户就会看到洗澡界面挂在那里、计时还不走了（`startedAt` 已被清成 0）。
     *
     * 这里按本地活跃订单再核一次，兜住那条链路。**纯读 Prefs，不发网络请求**——
     * 服务结束时会先清 `activeOrders`，所以本地状态就是准的。
     */
    fun reconcileShowerOnResume() {
        if (!isShowering) return
        val sn = showerSnCode ?: return
        if (ShowerController.isRunning(sn)) {
            // 还在用，只是把界面上的数字拉正（切后台期间计时器没跑）
            val st = PrefsHelper.getStartedAt(sn)
            if (st > 0) showerElapsedSec = ((System.currentTimeMillis() - st) / 1000).toInt()
            autoDisConSec = PrefsHelper.getAutoDisconRemain(sn)
            return
        }
        // 已经结束了，而界面还停在洗澡页——补一次收尾
        AppLogger.i("回前台对齐：$sn 已结束，退出使用页")
        finishShower(sn, null, showerPageTarget)
    }

    /**
     * 用水结束（由 [ShowerWatchService] 检测到：设备超时自己关的，或在别处被关的）。
     *
     * 服务那边已经把活跃订单清掉、小组件刷新过、通知也发完了，
     * 这里只剩界面收尾——所以金额是直接带过来的，**不再自己结算一遍**。
     */
    private fun onShowerFinishedFromService(e: ShowerEvents.Finished) {
        // 先把 Prefs 里的活跃订单读回内存：小组件那边开了阀又关了，
        // 这个 ViewModel 的内存副本一直是旧的
        syncActiveOrdersFromPrefs()
        val target = e.target ?: return
        if (target.owner != NetworkModule.session().owner || ShowerController.isRunning(e.snCode)) return
        invalidateFinancialFreshness()
        if (e.replacingOrderOwner == null) ownerBySn.remove(e.snCode)
        else ownerBySn[e.snCode] = e.replacingOrderOwner
        if (!isShowering || showerSnCode != e.snCode || showerPageTarget?.sameOrderAs(target) != true) return

        timerJob?.cancel(); orderPollJob?.cancel()

        if (!e.autoClosed) {
            // 用户自己结束的（通知栏「结束用水」按钮 / 小组件停止）：
            // 直接退出使用页就行，不用再弹一个确认框
            finishShower(e.snCode, e.money?.takeIf { it > 0 }, target, e.replacingOrderOwner)
            return
        }

        // 设备自己超时关的：弹确认框把结果告诉用户
        autoCloseDeviceName = e.deviceName
        autoCloseElapsed = e.elapsedSec
        autoCloseConsumed = e.money   // 可空：null 时弹窗会说「未能获取」而不是 ¥0.00
        autoCloseLoading = false
        autoCloseTarget = target
        showAutoCloseDialog = true
    }

    /** 用户点确认：退出洗澡界面并清理 */
    fun confirmAutoClose() {
        showAutoCloseDialog = false
        val target = autoCloseTarget ?: return
        autoCloseTarget = null
        finishShower(target.snCode, null, target)
    }

    /** 通知与恢复按钮只确认它们所指的原订单。 */
    fun restoreShowerScreen(phone: String, target: ShowerOrderTarget?) {
        if (isShowering || isStartingShower || isStopping) return
        val order = target?.currentOrder()
        if (order == null) {
            toastMessage = "原订单已结束"
            return
        }
        loadDeviceAndStart(phone, order.deviceMac, order.snCode, target)
    }

    /**
     * 最小化使用界面：退出界面但**不结束用水**。
     * 订单保留在 activeOrders，计时器（startedAt）继续累计，可随时通过"恢复"回到界面。
     */
    fun minimizeShower() {
        if (!isShowering || isStopping) return
        timerJob?.cancel()
        orderPollJob?.cancel()
        isShowering = false
        isStopping = false
        showerSnCode = null
        showerPageTarget = null
        currentOrderNo = null
        // 注意：保留 activeOrders 与 PrefsHelper.getStartedAt(snCode)，用水与计时都继续
        toastMessage = "已返回首页，用水仍在继续"
    }

    // ════════════════════════════════════════════
    fun stopShower() {
        if (!isShowering || isStopping) return
        val snCode = showerSnCode ?: return
        val target = showerPageTarget?.takeIf { it.snCode == snCode && it.currentOrder() != null } ?: run {
            toastMessage = "原订单已变化，请刷新设备"
            return
        }

        if (usesBluetoothForStop(snCode, bleSession?.snCode, PrefsHelper.isBleDevice(snCode) ||
                selectedDevice?.let { it.snCode == snCode && it.needsBluetoothControl } == true)) {
            stopBleShower(target)
            return
        }

        // 挤号等场景：loginCode 已失效，跳过网络请求，直接本地清理，避免再次触发挤号
        val deviceName = target.currentOrder()?.deviceName.orEmpty().ifEmpty { "热水器" }
        isStopping = true
        // 关阀等待状态确认期间，通知也显示「正在结束」。
        appContext?.let { Notifier.showStopping(it, deviceName) }
        sessionScope().launch {
            try {
                // ⚠️ orderNo 必须在**关阀之前**敲定：关阀成功后订单就没了，
                // `queryUsing` 再也问不出来。而开阀后 orderNo 是异步轮询补上的，
                // 「开完水马上停」时本地可能还是空串——那就白丢了结算用的那个直答接口。
                val settlementContext = com.hualala.linyu.data.ProjectAuthRepository.forDevice(snCode)
                val settledNo = ShowerController.resolveOrderNo(snCode, target)
                // 关阀 + 确认 + 清本地状态都在 ShowerController 里，小组件的「停止使用」走同一份逻辑
                val outcome = ShowerController.closeValve(snCode, settledNo, target)
                checkKick(outcome.kickHint)

                if (outcome is CloseOutcome.Failed) {
                    toastMessage = com.hualala.linyu.utils.UserFeedback.message(outcome.message, "关闭失败，请重试")
                    return@launch
                }

                // ⚠️ 没确认到设备停了（多半是断网，关阀请求压根没发出去）——
                // **不能退出使用页**。这一页上的「停止」是用户唯一的停止入口，
                // 退出去就等于把他扔在一个「以为停了、其实还在扣钱」的状态里，
                // 而且他想再停一次都找不到按钮。留在这里，让他能重试。
                if (outcome is CloseOutcome.Unconfirmed) {
                    toastMessage = "关闭结果未确认，设备可能仍在出水"
                    AppLogger.w("停止用水未确认：${outcome.message}")
                    return@launch
                }

                val closed = outcome as CloseOutcome.Closed
                val startTime = closed.startTimeMs
                val elapsed = if (startTime > 0) ((System.currentTimeMillis() - startTime) / 1000).toInt() else 0
                finishShower(snCode, null, target, closed.replacingOrderOwner)
                // 界面已退出（不阻塞），后台异步等账单结算后弹金额
                sessionScope().launch {
                    // 和小组件/通知栏那两个入口一样：先挂「结算中」，拿到金额原地更新
                    appContext?.let {
                        Notifier.showSettling(
                            it, Notifier.ID_FINISHED,
                            "使用结束 · $deviceName", elapsed
                        )
                    }
                    val amount = SettlementEngine.settleAmount(
                        settledNo,
                        startTime,
                        snCode,
                        deviceName,
                        settlementContext
                    )
                    invalidateFinancialFreshness()
                    if (!isShowering || showerSnCode == snCode) toastMessage = when {
                        // null = 两条路都没拿到金额，是「还不知道」而不是「没花钱」
                        amount == null && closed.replacingOrderOwner != null -> "本次用水已结束，金额请稍后查看账单"
                        amount == null -> "已关闭，金额请稍后查看账单"
                        amount > 0 -> "已停止，本次消费 ${MoneyFormat.withSymbol(amount)}"
                        closed.replacingOrderOwner != null -> "本次用水已结束，本次无消费"
                        else -> "热水器已关闭，本次无消费"
                    }
                    // 结算拿到了新的「上次消费」，让桌面小组件跟上

                    // 监控自行移除已关闭设备；同一服务里的其他设备继续监控。
                    appContext?.let { ctx ->
                        Notifier.showFinished(
                            ctx,
                            deviceName,
                            elapsed,
                            amount      // 可空：null 会显示成「结算中」而不是「无消费」
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkKickEx(e)
                toastMessage = "停止洗澡失败，请检查网络后重试"
            } finally {
                if (!isShowering || showerPageTarget?.sameOrderAs(target) == true) isStopping = false
                if (isActive && target.currentOrder() != null) {
                    appContext?.let { ShowerWatchService.refreshNotification(it, target) }
                }
            }
        }
    }

    /**
     * 首页「使用中」卡片直接结束用水。
     *
     * 不走 [restoreShowerScreen]：恢复流程要为云端表核对订单号，而蓝牙表在部分项目里
     * 根本不返回订单号，用户就会被卡在「进不了用水页」也「停不了」之间。关阀只依赖
     * MAC 与设备状态，所以这里直接复用通知栏/小组件已经在用的 [stopBleShower]。
     */
    fun stopDeviceFromHome(snCode: String, deviceUsesBluetooth: Boolean) {
        if (snCode.isBlank() || isStopping) return
        val target = ShowerOrderTarget.capture(snCode)
        if (target == null || target.currentOrder() == null) {
            toastMessage = "原订单已结束"
            return
        }
        val ble = deviceUsesBluetooth || PrefsHelper.isBleDevice(snCode)
        if (!usesBluetoothForStop(snCode, bleSession?.snCode, ble)) {
            toastMessage = "请在用水页结束这次用水"
            return
        }
        stopBleShower(target)
    }

    /** 结束该订单。重连使用独立连接，避免断开另一台设备的会话。 */
    private fun stopBleShower(target: ShowerOrderTarget) {
        val snCode = target.snCode
        val order = target.currentOrder()
        val context = appContext
        if (order == null || context == null) {
            toastMessage = if (order == null) "原订单已结束" else "应用上下文丢失，请重试"
            endStopAttempt()
            return
        }
        val affectsPage = isShowering && showerSnCode == snCode
        if (affectsPage && isStopping) return
        if (!BleArbiter.begin(snCode, "app")) {
            toastMessage = "该设备正在处理其他蓝牙操作，请稍候再试"
            endStopAttempt()
            return
        }

        val activeSession = bleSession?.takeIf { it.matchesBleOrder(target, order.orderNo) }
        val liveConnection = bleController?.takeIf { activeSession != null && it.isReady }
        val loginCode = PrefsHelper.loginCode
        val telephone = phone
        isStopping = true
        Notifier.showStopping(context, order.deviceName.ifEmpty { "热水器" })
        sessionScope().launch {
            val ble = liveConnection ?: BleController(context)
            try {
                val session = if (liveConnection != null) requireNotNull(activeSession) else {
                    val stored = runCatching {
                        gson.fromJson(PrefsHelper.bleSessionJson, BleShowerController.Session::class.java)
                    }.getOrNull()?.takeIf { it.matchesBleOrder(target, order.orderNo) }
                    val address = activeSession?.mac ?: stored?.mac
                        ?: MacFormat.connectAddressFor(order.deviceMac)
                    if (affectsPage) bleProgress = "正在重新连接设备…"
                    val state = if (ble.connect(address) is BleConnectResult.Ready) ble.query() else null
                    if (state == null) {
                        toastMessage = "蓝牙连接失败，请靠近设备后重试"
                        return@launch
                    }
                    if (target.currentOrder() == null) return@launch
                    if (state.state == 0) {
                        finishShower(snCode, null, target)
                        return@launch
                    }
                    BleShowerController.Session(
                        snCode = snCode, mac = address, protocolType = state.protocolType,
                        randomNumber = state.randomNumber, consumeDate = stored?.consumeDate.orEmpty(),
                        orderNo = order.orderNo, projectId = order.projectId,
                        accountId = order.accountId, authOwner = target.owner
                    )
                }
                if (target.currentOrder() == null) return@launch
                if (affectsPage) bleProgress = "正在关闭设备…"
                when (val outcome = BleShowerController.closeAndSettle(ble, session, loginCode, telephone)) {
                    is BleShowerController.SettleOutcome.Uploaded -> {
                        val yuan = MoneyFormat.milliToYuan(outcome.rawUpMoney)
                        if (yuan != null && yuan > 0) PrefsHelper.recordConsume(snCode, yuan)
                        finishShower(snCode, yuan, target)
                        if (!outcome.recordCleared) {
                            toastMessage = "账单已结清，但设备清理未确认，请靠近设备再点一次"
                        }
                        if (bleController === ble && bleSession === session) releaseBle()
                    }
                    is BleShowerController.SettleOutcome.PartialSettlement -> {
                        finishShower(snCode, null, target)
                        if (affectsPage) toastMessage = "已关闭，金额请稍后查看账单"
                        if (bleController === ble && bleSession === session) releaseBle()
                    }
                    is BleShowerController.SettleOutcome.CloseFailed -> {
                        toastMessage = "关闭结果未确认，设备可能仍在出水"
                        AppLogger.w("蓝牙关阀失败，保留使用页以便重试")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("蓝牙停止异常", e)
                toastMessage = "停止失败，请重试"
            } finally {
                if (liveConnection == null) ble.disconnect()
                BleArbiter.end(snCode)
                if (affectsPage) {
                    bleProgress = null
                    if (!isShowering || showerPageTarget?.sameOrderAs(target) == true) isStopping = false
                }
                endStopAttempt()
                if (isActive && target.currentOrder() != null) {
                    ShowerWatchService.refreshNotification(context, target)
                }
            }
        }
    }

    private fun BleShowerController.Session.matchesBleOrder(target: ShowerOrderTarget, actualOrderNo: String): Boolean =
        snCode == target.snCode && (authOwner == null || authOwner == target.owner) &&
            (orderNo.isBlank() || actualOrderNo.isBlank() || orderNo == actualOrderNo)

    /** 完成停止流程：退出洗澡界面，清理状态，显示结算结果 */
    /**
     * 一次停止尝试结束（**成败都算**）：收掉小组件托管过来的「正在关闭…」并重绘桌面。
     *
     * 小组件的关阀有两种走法，busy 的归属跟着操作走：
     *
     * | 走法 | busy 谁清 |
     * |---|---|
     * | 服务自己关（App 进程不在） | `WidgetBleService` 的 finally |
     * | 转交 App 关（App 握着连接） | **本方法**——转交时 busy 被保留，一直显示「正在关闭…」直到真正关完 |
     *
     * 少了这里的收尾，转交路径的卡片会在关阀中途弹回「使用中」继续计时，
     * 过一两秒才变空闲——用户看到的就是「闪一下正在关闭、又接着计时」。
     */
    private fun endStopAttempt() {
    }

    private fun finishShower(snCode: String, consumed: Double?, target: ShowerOrderTarget?, replacingOrderOwner: Boolean? = null) {
        if (target != null) {
            if (target.owner != NetworkModule.session().owner) return
            if (ShowerController.isRunning(snCode) && !ShowerController.clearClosedTarget(snCode, target)) return
        }
        syncActiveOrdersFromPrefs()
        invalidateFinancialFreshness()
        if (replacingOrderOwner == null) ownerBySn.remove(snCode)
        else ownerBySn[snCode] = replacingOrderOwner
        if (showerSnCode != snCode || (target != null && showerPageTarget?.sameOrderAs(target) != true)) {
            if (!isShowering) {
                toastMessage = consumed?.let { "已停水，本次消费 " + MoneyFormat.withSymbol(it) } ?: "订单已结束，金额以账单为准"
                refreshWallet(force = true)
            }
            return
        }
        isShowering = false
        isStopping = false

        if (consumed != null && consumed > 0) {
            toastMessage = "已停止，本次消费 ${MoneyFormat.withSymbol(consumed)}"
        } else {
            // 0.0 或 null（结算没拿到金额）都只提示关闭，不弹「消费 ¥0.00」
            toastMessage = if (replacingOrderOwner == null) "热水器已关闭" else "本次用水已结束"
        }

        currentOrderNo = null; showerConsumed = 0.0; showerPreDeduct = 0.0
        showerRemaining = "0.00"; showerElapsedSec = 0
        autoDisConSec = 0
        showerSnCode = null; showerPageTarget = null; timerJob?.cancel(); orderPollJob?.cancel()
        // ⚠️ 小组件的「正在关闭…」由本进程收尾：转交过来的关阀（见 WidgetBleService），
        // busy 一直保留到这里，清掉后卡片才落到「空闲」。
    }

    fun logout(preserveActiveRecovery: Boolean = false) {
        // 掐断所有网络任务（含挤号心跳），避免退出后还有响应回来改状态
        stopTimer()
        sessionJob.cancel()
        sessionJob = SupervisorJob(viewModelScope.coroutineContext[Job])

        // 释放蓝牙连接。能走到这里说明**没有进行中的用水**——
        // 有活跃订单时 `canLogoutVoluntarily` 会先拦住，所以断连是安全的。
        // ⚠️ 蓝牙表断开后就再也关不了阀，这句话是这里唯一的安全保证，别绕过。
        releaseBle()


        // 停止蓝牙扫描
        try { scanner?.stopScan() } catch (_: Exception) {}
        isScanning = false

        // 重置所有状态
        isShowering = false
        showerSnCode = null
        showerPageTarget = null
        autoCloseTarget = null
        currentOrderNo = null
        showerConsumed = 0.0
        showerPreDeduct = 0.0
        showerRemaining = "0.00"
        showerElapsedSec = 0
        showerError = null
        toastMessage = null
        checkedSerial = null
        checkingDevice = false
        scanFailed = false
        kickedOut = false
        selectedDevice = null
        showDeviceDetail = false
        bleRetryDevice = null
        deviceDetailJob = null
        nearbyDevices.clear()
        activeOrders.clear()
        ownerBySn.clear()
        bleOccupiedSn.clear()
        resetSessionFreshness()
        walletInfo = null
        walletStale = false
        walletLoading = false
        pendingCount = 0
        scanStartTime = 0L
        // 账号信息是跟人走的，换账号必须清掉，否则会显示上一任的姓名/学号/余额
        walletBalance = null
        phone = ""
        schoolName = ""
        // 内存态的「上次设备」也要跟着清。
        //
        // Prefs 那份由 `PrefsHelper.clear()` 负责——它的动态 filter 走
        // `shouldPreserveForRecovery`，而那个函数覆盖了 `lastDevice*` 前缀，
        // 所以正常登出时落盘的七个字段都会被 remove。**内存副本是另一份**，
        // 不清的话，重新登录之后、`initManagers` 重新读 Prefs 覆盖回来之前
        // 那段窗口里，界面读到的还是上一任的设备。
        //
        // ⚠️ 挤号（`preserveActiveRecovery = true`）时**绝不能清**：那时正是要靠
        // 这些字段保住正在用水的设备上下文，清了用户就找不到停止入口了。
        if (!preserveActiveRecovery) {
            lastDeviceName = ""
            lastDeviceMac = ""
            lastDeviceSnCode = ""
            lastDeviceEmoji = "🚿"
        }
        PrefsHelper.clear(preserveActiveRecovery)
        if (preserveActiveRecovery) appContext?.let(ShowerWatchService::stop)
    }

    fun isDeviceActive(snCode: String) = ownerBySn.containsKey(snCode) || activeOrders.any { it.snCode == snCode }

    // ── 挤号 ──

    /** 心跳间隔。要"马上发现被挤号"就得主动轮询，这是拿一点电和流量换来的 */
    private val kickWatchIntervalMs = 25_000L

    /**
     * 开始挤号心跳检测：登录后调用，按生命周期在前后台启停。
     *
     * 原来只有发请求时才顺带检查挤号（被动），用户挂在这个页面不动就永远发现不了。
     * 这里定时打一个最轻的接口兜底，被挤号最多 25 秒内弹提示。
     */
    fun startKickWatch() {
        if (kickWatchJob?.isActive == true) return
        kickWatchJob = sessionScope().launch {
            while (isActive) {
                delay(kickWatchIntervalMs)
                if (kickedOut) break
                try {
                    val resp = NetworkModule.apiService.getWalletSafe()
                    if (resp.success) {
                        // 顺手把钱包余额刷新了。这条心跳本来就在跑，
                        // 不额外增加请求量，却让余额每 25 秒自己跟上——
                        // 洗完澡余额会变，不用等用户手动下拉刷新。
                        resp.data?.money?.toDoubleOrNull()?.takeIf(Double::isFinite)?.let {
                            walletBalance = it
                            walletStale = false
                        }
                        if (ensureFreshnessOwner(NetworkModule.session().owner)) {
                            lastWalletLoadedAtMs = System.currentTimeMillis()
                        }
                    } else checkKick(resp.displayMessage)
                } catch (e: Exception) {
                    // 网络异常不算挤号，checkKickEx 只认 401/403
                    checkKickEx(e)
                }
            }
        }
    }

    fun stopKickWatch() {
        kickWatchJob?.cancel()
        kickWatchJob = null
    }

    /**
     * 被挤号：标记状态并清掉本地凭证。
     *
     * 用 `if (kickedOut) return` 兜住重复触发——多个请求可能几乎同时返回"登录失效"，
     * 否则会反复 clear() + 反复通知界面。
     */
    private fun kickOut() {
        if (kickedOut) return
        kickedOut = true
        stopTimer()
        resetSessionFreshness()
        PrefsHelper.clear(preserveActiveRecovery = true)
        appContext?.let(ShowerWatchService::stop)
        // 掐断旧会话的所有在途请求，避免它们的失败响应回来干扰用户接下来的重新登录。
        // 放在最后：调用者本身就跑在 sessionJob 上，取消会连自己一起取消，
        // 而取消是协作式的——只要后面不再有挂起点，这几行仍会执行完。
        sessionJob.cancel()
        sessionJob = SupervisorJob(viewModelScope.coroutineContext[Job])
    }

    private fun checkKick(msg: String?) {
        if (msg.isNullOrEmpty()) return
        if (msg.contains("登录") || msg.contains("token") || msg.contains("失效") || msg.contains("过期") || msg.contains("认证") || msg.contains("未登录") || msg.contains("请重新")) {
            kickOut()
        }
    }

    private fun checkKickEx(e: Exception) {
        val m = e.message ?: return
        if (m.contains("401") || m.contains("403") || m.contains("Unauthorized") || m.contains("Forbidden")) {
            kickOut()
        }
    }

    /** 取消计时与轮询（挤号 / 退出登录共用） */
    private fun stopTimer() {
        timerJob?.cancel(); timerJob = null
        orderPollJob?.cancel(); orderPollJob = null
        stopKickWatch()
    }

    /**
     * 开始一次新会话：登录成功后调用。
     *
     * 必须做三件事，缺一个都会导致"重新登录进去还是被弹出"：
     * 1. 换一个全新的 sessionJob，让旧会话的残留请求彻底失效
     * 2. 清掉 kickedOut 标志，否则主界面一挂载就又弹挤号框
     */
    fun beginSession() {
        sessionJob.cancel()
        sessionJob = SupervisorJob(viewModelScope.coroutineContext[Job])
        ownerBySn.clear()
        bleOccupiedSn.clear()
        bleRetryDevice = null
        resetSessionFreshness()
        stopTimer()
        kickedOut = false
        // 换账号了，手机号跟着换（新会话的认证参数已经写进 Prefs，这里同步到界面状态）
        phone = PrefsHelper.telephone
        schoolName = PrefsHelper.schoolName
        walletBalance = null
    }

    fun refreshWallet(force: Boolean = false) {
        if (!PrefsHelper.isLoggedIn) return
        checkOutstandingBills()
        val session = NetworkModule.session()
        val ownerMatches = ensureFreshnessOwner(session.owner)
        if (com.hualala.linyu.data.RefreshThrottlePolicy.shouldSkipFetch(
                force = force,
                inFlight = walletLoadJob?.isActive == true,
                ownerMatches = ownerMatches,
                lastSuccessAtMs = lastWalletLoadedAtMs,
                nowMs = System.currentTimeMillis(),
                ttlMs = com.hualala.linyu.data.RefreshThrottlePolicy.BALANCE_TTL_MS
            )
        ) return
        if (force) walletLoadJob?.cancel()
        walletLoadJob = sessionScope().launch {
            walletLoading = true
            walletStale = true
            try {
                val resp = NetworkModule.apiService.getWalletSafe()
                if (NetworkModule.session() != session) return@launch
                if (resp.success) {
                    walletInfo = resp.data
                    // 使用金额字符串，保留原始的元单位。
                    resp.data?.money?.toDoubleOrNull()?.takeIf(Double::isFinite)?.let {
                        walletBalance = it
                        walletStale = false
                    }
                    if (ensureFreshnessOwner(session.owner)) {
                        lastWalletLoadedAtMs = System.currentTimeMillis()
                    }
                } else checkKick(resp.displayMessage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkKickEx(e)
                val msg = e.message ?: ""
                if (msg.contains("Unable to resolve host", ignoreCase = true) ||
                    msg.contains("No address associated", ignoreCase = true) ||
                    msg.contains("Network is unreachable", ignoreCase = true) ||
                    msg.contains("Failed to connect", ignoreCase = true)) {
                    toastMessage = "网络连接失败，请检查网络"
                }
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == true) walletLoading = false
            }
        }
    }

    fun clearShowerError() { showerError = null }

    /**
     * 拉学校名填进「学校」那一行。
     *
     * 服务端的 `projectName` 就是学校名，本来就有——以前这里是写死的默认值，
     * 让用户自己填，纯属多余。**拉不到就保持原样**（默认值或用户手动填过的），
     * 不覆盖成空串。
     */
    fun loadSchoolName(force: Boolean = false) {
        if (!PrefsHelper.isLoggedIn) return
        val session = NetworkModule.session()
        val ownerMatches = ensureFreshnessOwner(session.owner)
        if (com.hualala.linyu.data.RefreshThrottlePolicy.shouldSkipSessionOnce(
                force = force,
                inFlight = schoolNameLoadJob?.isActive == true,
                ownerMatches = ownerMatches,
                loadedInSession = schoolNameLoadedInSession
            )
        ) return
        if (force) schoolNameLoadJob?.cancel()
        schoolNameLoadJob = sessionScope().launch {
            try {
                val resp = NetworkModule.apiService.getProjectInfoSafe()
                if (NetworkModule.session() != session) return@launch
                if (resp.success) {
                    val n = resp.data?.projectName
                    if (!n.isNullOrBlank() && n != PrefsHelper.schoolName) {
                        PrefsHelper.schoolName = n
                        schoolName = n
                    }
                    if (ensureFreshnessOwner(session.owner)) schoolNameLoadedInSession = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }

    // ── 设备发现 ──
    fun addDevice(device: NearbyDevice) {
        val idx = nearbyDevices.indexOfFirst { it.mac == device.mac }
        if (idx >= 0) {
            val e = nearbyDevices[idx]
            if (abs(e.rssi - device.rssi) > 5) nearbyDevices[idx] = e.copy(rssi = device.rssi)
        } else {
            nearbyDevices.add(device)
        }

        // ⚠️ 每台设备**每轮扫描只查一次**。
        //
        // 扫描回调对同一台设备每 ~200ms 就来一条，而"只要这台还没有 deviceInfo 就再查一次"
        // 会让**查不到**的设备被无限重查（实测日志里 13 秒对同一个 MAC 发了 35 次）。
        // 设备信息在一轮扫描内不会变，想重试交给下拉刷新（会重新 startScan 并清空本集合）。
        if (queriedThisScan.add(device.mac)) fetchInfo(device.mac)
    }

    private fun fetchInfo(mac: String) {
        sessionScope().launch {
            try {
                val resp = DeviceInfoCache.load(mac)
                if (resp.success && resp.data != null) {
                    val info = resp.data; val i = nearbyDevices.indexOfFirst { it.mac == mac }
                    if (i >= 0) nearbyDevices[i] = nearbyDevices[i].copy(deviceInfo = info)
                    refreshDeviceStatus(info.snCode, info)
                } else checkKick(resp.displayMessage)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { checkKickEx(e) }
        }
    }

}
