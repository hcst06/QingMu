package com.hualala.linyu.utils

import com.hualala.linyu.data.ConsumptionCachePolicy
import com.hualala.linyu.data.OrderTimeout

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.api.ProjectAuthContext
import com.hualala.linyu.data.PendingSettlement
import com.hualala.linyu.data.PendingBleOpen
import com.hualala.linyu.data.shouldPreserveForRecovery
import com.hualala.linyu.model.ActiveOrder

object PrefsHelper {
    /** 加密存储的文件名 */
    private const val FILE_ENCRYPTED = "linyu_prefs"


    @Volatile private lateinit var prefs: SharedPreferences

    private val gson = Gson()

    /** 是否已经 init 过。小组件可能在没有 Activity 的新进程里被唤起，需要一个幂等的判断 */
    val isInitialized: Boolean get() = ::prefs.isInitialized

    internal val storageIdentity: Any? get() = if (isInitialized) prefs else null

    @Synchronized fun init(context: Context) {
        if (isInitialized) return
        val encrypted = try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                FILE_ENCRYPTED,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (cause: Exception) {
            throw IllegalStateException("无法打开系统加密存储", cause)
        }
        prefs = encrypted
    }

    // 邀请验证属于本次安装，退出校园账号时保留。仅记录已通过的版本摘要。
    internal var verifiedInvitation: String
        get() = prefs.getString("verifiedInvitation", "").orEmpty()
        set(value) = prefs.edit { putString("verifiedInvitation", value) }

    var loginCode: String get() = prefs.getString("loginCode", "") ?: ""; set(v) = prefs.edit().putString("loginCode", v).apply()
    var userId: String get() = prefs.getString("userId", "") ?: ""; set(v) = prefs.edit().putString("userId", v).apply()
    var accountId: String get() = prefs.getString("accountId", "") ?: ""; set(v) = prefs.edit().putString("accountId", v).apply()
    var projectId: String get() = prefs.getString("projectId", "") ?: ""; set(v) = prefs.edit().putString("projectId", v).apply()
    var telephone: String get() = prefs.getString("telephone", "") ?: ""; set(v) = prefs.edit().putString("telephone", v).apply()
    var schoolName: String get() = prefs.getString("schoolName", "") ?: ""; set(v) = prefs.edit().putString("schoolName", v).apply()
    val isLoggedIn: Boolean get() = loginCode.isNotEmpty()
    var projectRoutingJson: String get() = prefs.getString("projectRoutingJson", "") ?: ""
        set(value) = prefs.edit().putString("projectRoutingJson", value).apply()
    fun saveAuth(lc: String, uid: String, aid: String, pid: String, phone: String) {
        if (userId != uid || accountId != aid || projectId != pid) {
            projectRoutingJson = ""
            com.hualala.linyu.data.ProjectAuthRepository.clear()
        }
        prefs.edit().putString("loginCode", lc).putString("userId", uid)
            .putString("accountId", aid).putString("projectId", pid)
            .putString("telephone", phone).apply()
    }
    fun clear(preserveActiveRecovery: Boolean = false) {
        com.hualala.linyu.api.NetworkModule.updateAuth("", "", "", "", "")
        com.hualala.linyu.data.ProjectAuthRepository.clear()
        try {
            // 注意：EncryptedSharedPreferences 的 edit().clear() 有已知崩溃 bug
            // （内部遍历解密所有 key，遇无法解密的 key 抛 SecurityException）。
            // 改用逐个 remove() 静态 key，每个 remove 只处理单个 key，不会触发全部遍历。
            val editor = prefs.edit()
            editor.remove("loginCode").remove("userId").remove("accountId")
                .remove("projectId").remove("telephone").remove("userName")
                .remove("schoolName")
                .remove("lastConsumeMoney").remove("lastConsumeTime")
                .remove("pendingSettlements").remove("projectRoutingJson")
                .remove("occupiedSnCode").remove("occupiedAtMs")
                .remove("walletBalance")
            if (!preserveActiveRecovery) editor.remove("bleSessionJson").remove("bleDevices")
            // Clear static session keys even if an unrelated dynamic entry is damaged.
            editor.apply()
            val dynamic = prefs.edit()
            prefs.all.keys
                .filter {
                    it.startsWith("consume_") ||
                        it.startsWith("consumeTime_") ||
                        it.startsWith("billCache_") ||
                        (!preserveActiveRecovery && shouldPreserveForRecovery(it))
                }
                .forEach { dynamic.remove(it) }
            dynamic.apply()
        } catch (_: Exception) {
            // 兜底：即使加密存储清理异常也不崩溃，登录态由内存态管理
        }
    }

    // ── Last device ──
    var lastDeviceName: String get() = prefs.getString("lastDeviceName", "") ?: ""; set(v) = prefs.edit().putString("lastDeviceName", v).apply()

    /**
     * 上次使用设备的**原始**设备名（`DeviceInfo.deviceName`），只用来做寝室筛选。
     *
     * ⚠️ 不能拿 [lastDeviceName] 去筛寝室。[lastDeviceName] 存的是
     * `DeviceInfo.displayName`，也就是 [com.hualala.linyu.model.DeviceInfo.formatDeviceName]
     * 处理过的**显示名**——它会把 `-3层-` 里的楼层去掉、把结尾的「洗手台」换成「房」。
     *
     * 而寝室键是从**原始名**取出来的（`龙川北苑-3号楼南-3层-320`）。两边算出来的键
     * 一个带楼层一个不带，永远不相等：绑定寝室后小组件会一直显示「请先选择设备」，
     * 哪怕这台设备就在绑定的寝室里。实测就是这么挂的。
     *
     * 老用户没有这个字段（空串），调用方回退到 [lastDeviceName]——用老的短绑定值
     * （`320房`）时靠 `endsWith` 兜底仍然能匹配上。
     */
    var lastDeviceRawName: String get() = prefs.getString("lastDeviceRawName", "") ?: ""; set(v) = prefs.edit().putString("lastDeviceRawName", v).apply()

    var lastDeviceMac: String get() = prefs.getString("lastDeviceMac", "") ?: ""; set(v) = prefs.edit().putString("lastDeviceMac", v).apply()
    var lastDeviceSnCode: String get() = prefs.getString("lastDeviceSnCode", "") ?: ""; set(v) = prefs.edit().putString("lastDeviceSnCode", v).apply()
    var lastDeviceEmoji: String get() = prefs.getString("lastDeviceEmoji", "🚿") ?: "🚿"; set(v) = prefs.edit().putString("lastDeviceEmoji", v).apply()

    private fun bleDevicesKey() = "bleDevices"

    /** 该设备是否已被用户确认需要蓝牙开阀 */
    fun isBleDevice(snCode: String): Boolean {
        if (snCode.isEmpty()) return false
        val raw = prefs.getString(bleDevicesKey(), "") ?: ""
        if (raw.isEmpty()) return false
        return raw.split(',').any { it == snCode }
    }

    /** 记住「这台需要蓝牙」（用户确认后、或蓝牙开阀成功后调用） */
    fun markBleDevice(snCode: String) {
        if (snCode.isEmpty()) return
        val cur = (prefs.getString(bleDevicesKey(), "") ?: "")
            .split(',').filter { it.isNotEmpty() }.toMutableSet()
        if (cur.add(snCode)) {
            prefs.edit().putString(bleDevicesKey(), cur.joinToString(",")).apply()
            AppLogger.i("已记住蓝牙设备：$snCode")
        }
    }

    /**
     * 撤销「这台需要蓝牙」的标记。
     *
     * 用在**确定猜错**的时候：蓝牙连上了但找不到 FF00/FF01/FF02 服务，
     * 说明这台设备根本没有水控协议——不是蓝牙表。自动撤销，
     * 免得以后每次都白试一遍蓝牙。
     */
    fun unmarkBleDevice(snCode: String) {
        if (snCode.isEmpty()) return
        val cur = (prefs.getString(bleDevicesKey(), "") ?: "")
            .split(',').filter { it.isNotEmpty() }.toMutableSet()
        if (cur.remove(snCode)) {
            prefs.edit().putString(bleDevicesKey(), cur.joinToString(",")).apply()
            AppLogger.i("已撤销蓝牙设备标记（找不到水控服务）：$snCode")
        }
    }

    // ── Active orders list ──
    //
    // ⚠️ 这三个都加了 [@Synchronized]：活跃订单会被 UI、前台服务、桌面小组件
    // 三处的后台协程同时读写，而调用方普遍是「读出来 → 改 → 写回去」的模式。
    // 没有锁时，A 加设备 1、B 加设备 2，两者基于同一份旧列表各自写回，
    // 后写的会整份覆盖先写的——直接丢一条订单。
    //
    // 这只是**缓解**，不是完整解：锁的粒度是单次 get / 单次 save，
    // 「读-改-写」这三步作为一个整体仍然不是原子的。真正的解法是
    // 收口成一个 `ActiveOrderRepository`，用 `Mutex` 串行化并提供
    // `update { old -> new }` 形式的原子操作。在那之前，加锁能消掉
    // 最常见的一类竞态，而且成本只有几个注解。
    @Synchronized
    fun getActiveOrders(): MutableList<ActiveOrder> {
        val json = prefs.getString("activeOrders", "[]") ?: "[]"
        return try {
            val array = JsonParser().parse(json).asJsonArray
            val result = mutableListOf<ActiveOrder>()
            for (item in array) {
                result.add(gson.fromJson(item, ActiveOrder::class.java))
            }
            result
        } catch (_: Exception) { mutableListOf() }
    }

    @Synchronized
    fun saveActiveOrders(orders: List<ActiveOrder>) {
        prefs.edit().putString("activeOrders", gson.toJson(orders)).apply()
    }

    @Synchronized
    fun clearActiveOrders() = prefs.edit().remove("activeOrders").apply()

    /**
     * 蓝牙会话（JSON 字符串）。**小组件服务与 App 共用**——蓝牙关阀/结算要靠会话里的
     * mac / randomNumber / protocolType，而小组件是另一个进程入口，读不到 ViewModel 内存。
     */
    var bleSessionJson: String get() = prefs.getString("bleSessionJson", "") ?: ""
        set(v) = prefs.edit().putString("bleSessionJson", v).apply()

    private fun pendingBleOpenKey(owner: String, sn: String) = "pendingBleOpen_${owner}_$sn"

    @Synchronized internal fun pendingBleOpen(owner: String, sn: String): PendingBleOpen? =
        prefs.getString(pendingBleOpenKey(owner, sn), null)?.let {
            gson.fromJson(it, PendingBleOpen::class.java)
        }

    @Synchronized internal fun savePendingBleOpen(item: PendingBleOpen): Boolean {
        val owner = item.session.authOwner ?: return false
        return prefs.edit().putString(pendingBleOpenKey(owner, item.session.snCode), gson.toJson(item)).commit()
    }

    @Synchronized internal fun clearPendingBleOpen(item: PendingBleOpen) {
        val owner = item.session.authOwner ?: return
        if (pendingBleOpen(owner, item.session.snCode) == item) {
            prefs.edit().remove(pendingBleOpenKey(owner, item.session.snCode)).apply()
        }
    }

    /**
     * 通知里「结束使用」按钮的 `PendingIntent` requestCode（按 snCode **稳定分配**）。
     *
     * ⚠️ 不能用 `snCode.hashCode()`：两台设备的哈希一旦碰撞，它们的按钮会共享同一个
     * PendingIntent，**点 A 的按钮可能停了 B 的设备**。这里按 snCode 递增分配并存进
     * Prefs —— 既保证不同设备不撞，又保证重启后数值不变（否则旧通知的按钮会失效）。
     */
    @Synchronized
    fun notifyRequestCode(snCode: String): Int {
        val key = "notifyReqCode_$snCode"
        val existing = prefs.getInt(key, -1)
        if (existing > 0) return existing
        val next = prefs.getInt("notifyReqCodeNext", 7101)
        prefs.edit().putInt(key, next).putInt("notifyReqCodeNext", next + 1).apply()
        return next
    }

    @Synchronized
    fun getPendingSettlements(): MutableList<PendingSettlement> {
        val json = prefs.getString("pendingSettlements", "[]") ?: "[]"
        return try {
            JsonParser().parse(json).asJsonArray.mapTo(mutableListOf()) {
                gson.fromJson(it, PendingSettlement::class.java)
            }
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    @Synchronized
    fun savePendingSettlements(items: List<PendingSettlement>) {
        prefs.edit().putString("pendingSettlements", gson.toJson(items)).apply()
    }

    @Synchronized
    fun recordPendingSettlement(item: PendingSettlement) {
        val items = getPendingSettlements().filterNot { it.snCode == item.snCode } + item
        savePendingSettlements(items)
    }

    @Synchronized
    fun clearPendingSettlement(snCode: String) {
        savePendingSettlements(getPendingSettlements().filterNot { it.snCode == snCode })
    }

    /**
     * 通知总开关。
     *
     * 关掉后**一条通知都不发**，包括前台服务那条必须挂的——
     * 服务会先挂上再立刻摘掉（Android 不允许前台服务没有通知）。
     * 代价是服务降级成普通后台服务，更容易被系统回收。
     */
    var notifyEnabled: Boolean get() = prefs.getBoolean("notifyEnabled", true)
        set(v) = prefs.edit().putBoolean("notifyEnabled", v).apply()

    /** 用水期间在通知栏常驻一条，显示已用时间 */
    var notifyInUse: Boolean get() = prefs.getBoolean("notifyInUse", true)
        set(v) = prefs.edit().putBoolean("notifyInUse", v).apply()

    /** 用水结束时通知（手动停止） */
    var notifyFinished: Boolean get() = prefs.getBoolean("notifyFinished", true)
        set(v) = prefs.edit().putBoolean("notifyFinished", v).apply()

    /** 设备超时自动关停时通知 */
    var notifyAutoClose: Boolean get() = prefs.getBoolean("notifyAutoClose", true)
        set(v) = prefs.edit().putBoolean("notifyAutoClose", v).apply()

    /**
     * 「横幅提醒」——开阀失败、设备被占用、超时自动关停要从屏幕顶上弹出来。
     *
     * 靠**两条渠道二选一**实现（HIGH / DEFAULT），而不是改渠道优先级：
     * 系统禁止 App 修改已存在渠道的 importance，改不动。见 `Notifier.alertChannel`。
     */
    var notifyAlert: Boolean get() = prefs.getBoolean("notifyAlert", true)
        set(v) = prefs.edit().putBoolean("notifyAlert", v).apply()
    /**
     * 「占用中」标记的有效期。
     *
     * 3 分钟是用户定的。**这不是推导出来的数**——理论上界应该是设备的自动关停窗口
     * （对方不可能用超过那个时长），但那个值是从服务端读的 `autoDisConTime`，
     * 代码里没有兜底、也没有实测样本，所以只能按经验取。
     *
     * 取值理由：徽章**不禁用按钮**（占用中仍然点得动，服务端才是最终裁判），
     * 所以「设短」只是标签早消失一会儿，用户点一下就知道了；
     * 而「设长」会让人看到「占用中」干脆不去点——那个代价更大。**宁可短。**
     */
    private const val OCCUPIED_TTL_MS = 3 * 60 * 1000L

    /**
     * 已知「被他人占用」的设备 snCode；空串表示当前没有。
     *
     * 小组件上点开始、发现设备正被别人用着时写入，徽章随之变成「占用中」。
     *
     * ⚠️ 小组件渲染是纯本地同步的，发不了网络请求，所以它**没法自己知道
     * 设备什么时候空出来**。以前只靠「用户下次点」这个时机刷新，导致
     * 用户从此不再点小组件的话，桌面会**永远**挂着「占用中」。现在有两条出路：
     *
     * 1. App 侧查到设备空了会调 [clearOccupied]（见 `MainViewModel.refreshDeviceStatus`）
     * 2. 兜底：超过 [OCCUPIED_TTL_MS] 自动失效（见 [occupiedFor]）
     */
    var occupiedSnCode: String get() = prefs.getString("occupiedSnCode", "") ?: ""
        set(v) = prefs.edit()
            .putString("occupiedSnCode", v)
            .putLong("occupiedAtMs", System.currentTimeMillis())
            .apply()

    /**
     * 这台设备**现在**是不是还该显示「占用中」。
     *
     * 除了 snCode 对得上，还要求标记没过期——过期时**顺手把陈旧标记清掉并记一条日志**
     * （只记一次，因为清完再进来 snCode 就是空串了）。
     * 那条日志是给以后调这个 3 分钟用的：真实数据比再猜一轮靠谱。
     */
    fun occupiedFor(snCode: String): Boolean {
        if (snCode.isEmpty()) return false
        if (prefs.getString("occupiedSnCode", "") != snCode) return false
        val at = prefs.getLong("occupiedAtMs", 0L)
        if (at > 0L && System.currentTimeMillis() - at <= OCCUPIED_TTL_MS) return true
        clearOccupied()
        AppLogger.i("「占用中」标记超过 ${OCCUPIED_TTL_MS / 60000} 分钟，自动失效")
        return false
    }

    /** 清掉「占用中」标记。App 查到设备已空闲、或小组件开阀成功时调用 */
    fun clearOccupied() {
        if (prefs.getString("occupiedSnCode", "")!!.isEmpty()) return
        prefs.edit().remove("occupiedSnCode").remove("occupiedAtMs").apply()
    }
    /**
     * 上次使用设备的预扣金额。
     * 小组件开阀时拿不到 DeviceInfo（它只有 snCode），而预扣金额只存在于设备信息里，
     * 所以单独存一份——否则小组件开阀后卡片上的预扣永远是 ¥0.00。
     */
    var lastDeviceWithholdMoney: Float get() = prefs.getFloat("lastDeviceWithholdMoney", 0f)
        set(v) = prefs.edit().putFloat("lastDeviceWithholdMoney", v).apply()

    /** 上次使用设备的类型名（热水器 / 洗手台 / 饮水机），小组件副标题用 */
    var lastDeviceTypeName: String get() = prefs.getString("lastDeviceTypeName", "") ?: ""
        set(v) = prefs.edit().putString("lastDeviceTypeName", v).apply()

    // ── 小组件离线快照 ──
    // 小组件自己扫不了蓝牙、拉不了账单，所以由 App 在干活时把结果存下来，
    // 小组件的「附近设备 / 账单」两页读这里，并显示同步时间避免被当成实时数据。

    // ── 上次消费 ──
    // 持久化下来给桌面小组件显示用：小组件不能为了一个数字去轮询账单接口，
    // 所以由 App（结算成功、或拉到账单列表时）写入，小组件只读。

    /** 上次消费时间戳（毫秒），0 表示还没有记录 */
    var lastConsumeTime: Long get() = prefs.getLong("lastConsumeTime", 0L); set(v) = prefs.edit().putLong("lastConsumeTime", v).apply()

    /**
     * 某台设备的「上次消费」金额，0 表示还没有记录。
     *
     * 原先只有一个全局值，结果在小组件上用「选用」换到另一台设备之后，
     * 卡片会顶着新设备的名字显示上一台的消费金额。改成按 snCode 分开存，
     * key 是「前缀 + snCode」，和 startedAt_ / autoDiscon_ 同一个套路。
     */
    fun lastConsumeFor(snCode: String): Float =
        if (snCode.isEmpty()) 0f else prefs.getFloat("consume_$snCode", 0f)

    fun lastConsumeTimeFor(snCode: String): Long = prefs.getLong("consumeTime_$snCode", 0L)

    /** 与 iOS 一样，旧账单不能覆盖刚完成的结算；零消费保留原值。 */
    @Synchronized
    fun recordConsume(snCode: String, amount: Double, atMs: Long = System.currentTimeMillis()) {
        if (snCode.isEmpty() || !ConsumptionCachePolicy.shouldUpdate(amount, atMs, lastConsumeTimeFor(snCode))) return
        prefs.edit()
            .putFloat("consume_$snCode", amount.toFloat())
            .putLong("consumeTime_$snCode", atMs)
            .putLong("lastConsumeTime", maxOf(lastConsumeTime, atMs))
            .apply()
    }
    fun getStartedAt(snCode: String): Long = prefs.getLong("startedAt_$snCode", 0L)
    fun setStartedAt(snCode: String, v: Long) = prefs.edit().putLong("startedAt_$snCode", v).apply()

    // ── 自动关停倒计时（以毫秒时间戳持久化，App 重启后可恢复） ──
    private fun autoDisconKey(snCode: String) = "autoDiscon_$snCode"

    fun autoDisconDeadline(snCode: String): Long = prefs.getLong(autoDisconKey(snCode), 0L)

    fun getAutoDisconRemain(snCode: String): Int =
        OrderTimeout.remainingSeconds(autoDisconDeadline(snCode), System.currentTimeMillis())

    fun setOrderClock(snCode: String, startedAtMs: Long, deadlineMs: Long = 0L) {
        val editor = prefs.edit().putLong("startedAt_$snCode", startedAtMs)
        if (deadlineMs > 0) editor.putLong(autoDisconKey(snCode), deadlineMs)
        else editor.remove(autoDisconKey(snCode))
        editor.apply()
    }
}
