package com.hualala.linyu.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.hualala.linyu.QrScanActivity
import com.hualala.linyu.data.ShowerOrderTarget
import com.hualala.linyu.model.ActiveOrder
import com.hualala.linyu.service.ShowerWatchService
import com.hualala.linyu.utils.MoneyFormat
import com.hualala.linyu.utils.PrefsHelper
import com.hualala.linyu.utils.ScanPermission

private enum class BluetoothJob { DISCOVER, REVIEW }
private enum class Issue { DENIED, OFF, MISSING, LOCATION }

@Composable
@SuppressLint("MissingPermission")
internal fun BathScreen(vm: MainViewModel, recharge: () -> Unit, account: () -> Unit) {
    val ctx = LocalContext.current
    var permissionFor by remember { mutableStateOf<BluetoothJob?>(null) }
    var issue by remember { mutableStateOf<Issue?>(null) }
    var stopOrder by remember { mutableStateOf<ActiveOrder?>(null) }
    var leaveWarning by remember { mutableStateOf(false) }
    var canNotify by remember { mutableStateOf(Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        canNotify = !ok
        if (!ok) vm.toastMessage = "通知未开启，请回到轻沐确认停水"
    }

    fun checkBluetooth(job: BluetoothJob): Boolean {
        if (!ScanPermission.granted(ctx)) { issue = Issue.DENIED; return false }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) { issue = Issue.MISSING; return false }
        if (runCatching { adapter.isEnabled }.getOrDefault(false).not()) {
            issue = Issue.OFF
            return false
        }
        if (job == BluetoothJob.DISCOVER && Build.VERSION.SDK_INT in 28..30 &&
            ctx.getSystemService(LocationManager::class.java)?.isLocationEnabled == false) {
            issue = Issue.LOCATION
            return false
        }
        return true
    }

    // Permission callbacks may only begin discovery. They never change the state of a water meter.
    val requestBle = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val job = permissionFor
        permissionFor = null
        if (job != null && checkBluetooth(job) && job == BluetoothJob.DISCOVER) vm.startScan()
    }
    fun ready(job: BluetoothJob = BluetoothJob.REVIEW): Boolean {
        if (!ScanPermission.granted(ctx)) {
            permissionFor = job
            requestBle.launch(ScanPermission.required)
            return false
        }
        return checkBluetooth(job)
    }
    val qr = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            val value = it.data?.getStringExtra(QrScanActivity.EXTRA_SN_CODE)
            if (value.isNullOrBlank()) vm.toastMessage = "没有识别到设备码"
            else vm.selectDevice(value)
        }
    }
    val busy = vm.isStopping || vm.isStartingShower || vm.checkingDevice
    val own = vm.activeOrders.toList()
    val duringUse = vm.isShowering
    var previouslyActive by remember { mutableStateOf(duringUse || own.isNotEmpty()) }
    LaunchedEffect(duringUse, own.size) {
        val active = duringUse || own.isNotEmpty()
        if (previouslyActive && !active) vm.refreshWallet(force = true)
        previouslyActive = active
    }
    BackHandler(enabled = duringUse && !vm.isStopping) { leaveWarning = true }
    BackHandler(enabled = vm.isStopping || vm.isStartingShower) {}
    if (duringUse) {
        val device = vm.selectedDevice
        InUse(
            name = device?.displayName.orEmpty(), serial = device?.snCode.orEmpty(),
            elapsed = vm.showerElapsedSec, timeLeft = vm.autoDisConSec, deposit = vm.showerPreDeduct,
            stopping = vm.isStopping, canNotify = canNotify,
            onPermission = { if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) },
            onStop = {
                if (device == null || !(device.needsBluetoothControl || PrefsHelper.isBleDevice(device.snCode)) || ready()) {
                    vm.stopShower()
                }
            })
    } else {
        val nearby = vm.nearbyDevices.filter { it.deviceInfo?.isBathMeter() != false }
        val data = HomeData(
            vm.schoolName, vm.walletBalance, vm.walletLoading, vm.walletStale,
            when {
                vm.isScanning -> Scan.RUNNING
                vm.scanFailed -> Scan.FAILED
                vm.scanStartTime == 0L -> Scan.IDLE
                vm.nearbyDevices.isEmpty() -> Scan.EMPTY
                else -> Scan.FOUND
            }, nearby,
            nearby.mapNotNull { it.deviceInfo?.snCode?.takeIf(vm::isDeviceActive) }.toSet(),
            own, vm.pendingCount, busy
        )
        WaterHome(data, account, { vm.refreshWallet(force = true) }, {
            vm.stopDiscovery()
            recharge()
        }, {
            if (ready(BluetoothJob.DISCOVER)) vm.startScan()
        }, {
            vm.stopDiscovery()
            qr.launch(Intent(ctx, QrScanActivity::class.java))
        }, { vm.selectDevice(it.mac) }, { order ->
            val target = ShowerOrderTarget.capture(order)
            if (!PrefsHelper.isBleDevice(order.snCode) || ready()) vm.restoreShowerScreen(vm.phone, target)
        }, { order -> stopOrder = order })
    }

    val info = vm.selectedDevice
    val retry = vm.bleRetryDevice
    val end = stopOrder
    val failed = vm.showerError
    val problem = issue
    when {
        problem != null -> {
            val settings = when (problem) {
                Issue.DENIED -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))
                Issue.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                Issue.OFF -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                Issue.MISSING -> null
            }
            val message = when (problem) {
                Issue.DENIED -> ScanPermission.deniedMessage() + "。可在设置里授权后重试。"
                Issue.OFF -> "请打开蓝牙，靠近设备后重新操作。"
                Issue.MISSING -> "手机不支持蓝牙。联网水表可以尝试扫码。"
                Issue.LOCATION -> "此版本 Android 搜索附近设备时需要系统定位开关。"
            }
            MessageBox("蓝牙暂不可用", message, if (settings != null) "去设置" else "知道了", {
                issue = null
                if (settings != null) runCatching { ctx.startActivity(settings) }
                    .onFailure { vm.toastMessage = "请手动打开系统设置" }
            }, if (settings == null) null else ({ issue = null }))
        }
        vm.isStartingShower -> Waiting(vm.bleProgress ?: "正在向设备确认…")
        vm.isStopping && !duringUse -> Waiting("正在确认停水和结算…")
        failed != null -> MessageBox(
            if (failed.kind == ShowerErrorKind.UNKNOWN_RESULT) "开启结果未确认" else "无法开始用水",
            failed.message + if (failed.kind == ShowerErrorKind.UNKNOWN_RESULT)
                " 请先核对水表和官方订单，避免重复开水。" else "",
            "知道了", vm::clearShowerError)
        retry != null -> MessageBox("用蓝牙连接水表", "这台设备可能需要蓝牙。请再次核对设备号 ${retry.snCode}，并留在附近。",
            "确认用蓝牙开水", { if (ready()) vm.confirmBleRetry() }, vm::dismissBleRetry)
        vm.showAutoCloseDialog -> MessageBox("本次用水已结束",
            vm.autoCloseDeviceName + "\n用时 " + elapsedLabel(vm.autoCloseElapsed) + "\n" +
                (vm.autoCloseConsumed?.let { "消费 " + MoneyFormat.withSymbol(it) } ?: "金额请以趣智校园账单为准") +
                (vm.autoCloseDetail?.let { "\n$it" } ?: ""),
            "知道了", vm::confirmAutoClose)
        end != null -> MessageBox("停止并结算", "请确认要结束本人在 ${end.deviceName} 的用水。\n设备号 ${end.snCode}", "确认停止", {
            val target = ShowerOrderTarget.capture(end)
            when {
                target?.currentOrder() == null -> {
                    stopOrder = null
                    vm.syncActiveOrdersFromPrefs()
                    vm.toastMessage = "订单已变化，请先核实水表"
                }
                PrefsHelper.isBleDevice(end.snCode) -> if (ready()) {
                    stopOrder = null
                    vm.stopDeviceFromHome(end.snCode, true)
                }
                else -> {
                    stopOrder = null
                    ShowerWatchService.finishShower(ctx.applicationContext, end.snCode, target)
                    vm.toastMessage = "正在核对停水状态，请等待结果并查看水表"
                }
            }
        }, { stopOrder = null })
        vm.showDeviceDetail && info != null -> {
            val current = own.firstOrNull { it.snCode == info.snCode }?.let { ShowerOrderTarget.capture(it) }
            val action = meterAction(info.isBathMeter(), vm.checkingDevice, vm.checkedSerial == info.snCode,
                vm.isDeviceActive(info.snCode), vm.isOwnerFor(info.snCode), current != null,
                own.any { it.snCode != info.snCode })
            ConfirmDevice(info, action, {
                val needsBle = info.needsBluetoothControl || PrefsHelper.isBleDevice(info.snCode)
                when (action) {
                    MeterAction.RETRY -> vm.selectDevice(info.macAddress)
                    MeterAction.OPEN -> if (!needsBle || ready()) vm.startShower(vm.phone)
                    MeterAction.RESUME -> if (!needsBle || ready()) {
                        vm.closeDetails()
                        vm.restoreShowerScreen(vm.phone, current)
                    }
                    else -> vm.closeDetails()
                }
            }, vm::closeDetails)
        }
        vm.checkingDevice -> Waiting("正在查找水表…")
        leaveWarning && duringUse -> MessageBox("仍在用水", "退出界面不会停水，请在本页停止并确认结算。", "返回用水页", { leaveWarning = false })
    }
}
