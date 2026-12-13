package com.hualala.linyu

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.data.InvitationGate
import com.hualala.linyu.data.ShowerEvents
import com.hualala.linyu.data.ShowerOrderTarget
import com.hualala.linyu.data.canLogoutVoluntarily
import com.hualala.linyu.service.ShowerWatchService
import com.hualala.linyu.ui.*
import com.hualala.linyu.utils.Notifier
import com.hualala.linyu.utils.PrefsHelper

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TAB = "view"
        const val EXTRA_SHOW_SHOWER = "watch"
    }

    // Only read a navigation hint. The target is always derived from the current account's stored orders.
    private var openOngoing by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openOngoing = intent.getBooleanExtra(EXTRA_SHOW_SHOWER, false)
        val invitation = InvitationGate()
        val initialAccess = try {
            PrefsHelper.init(applicationContext)
            if (PrefsHelper.isLoggedIn) NetworkModule.restoreFromPrefs()
            Notifier.ensureChannels(applicationContext)
            invitation.accepted
        } catch (_: Exception) {
            null
        }
        setContent {
            WaterTheme {
                // Activity 重建时重新核对本机记录，不能从导航参数或保存的界面状态恢复准入。
                var invited by remember { mutableStateOf(initialAccess) }
                val snackbars = remember { SnackbarHostState() }
                var showRecharge by rememberSaveable { mutableStateOf(false) }
                var showAbout by rememberSaveable { mutableStateOf(false) }
                var returning by rememberSaveable { mutableStateOf(false) }
                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 560.dp).fillMaxHeight()) {
                        if (invited == false) {
                            InvitationEntry(snackbars) { input ->
                                try {
                                    invitation.verify(input).also { if (it) invited = true }
                                } catch (_: Exception) {
                                    invited = null
                                    false
                                }
                            }
                        } else if (invited == true) {
                            SessionApp(
                                openOngoing = openOngoing, onOngoingHandled = { openOngoing = false },
                                showAbout = showAbout, onAbout = { showAbout = true },
                                closeAbout = { showAbout = false }, onRecharge = { showRecharge = true },
                                returning = returning, returned = { returning = false }, bars = snackbars)
                        } else {
                            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                                Brand()
                                Text("加密存储暂时不可用", style = MaterialTheme.typography.headlineSmall)
                                Hint("请解锁手机后重试。为保护账号，轻沐已暂停登录。若有正在使用的订单，请用趣智校园确认停水。")
                                SolidButton("重试", ::recreate)
                            }
                        }
                    }
                    SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = 12.dp))
                }
                if (invited == true && showRecharge) {
                    RechargeSheet(onDismiss = { showRecharge = false }, onLeaving = { returning = true })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_SHOWER, false)) openOngoing = true
    }

    // 覆盖安装时可能正在用水。验证前仅允许停止升级前本账号的原订单。
    @Composable
    private fun InvitationEntry(bars: SnackbarHostState, verify: (String) -> Boolean) {
        val targets = remember {
            PrefsHelper.getActiveOrders().mapNotNull { ShowerOrderTarget.capture(it) }
        }
        if (targets.isEmpty()) {
            InvitationScreen(verify)
            return
        }
        var active by remember { mutableStateOf(targets) }
        var confirming by remember { mutableStateOf(false) }
        val stopping by ShowerEvents.stopping.collectAsState()
        LaunchedEffect(Unit) {
            targets.forEach { ShowerWatchService.refreshNotification(applicationContext, it) }
            ShowerEvents.finished.collect { event ->
                if (active.any { it.snCode == event.snCode }) {
                    active = active.filter { it.currentOrder() != null }
                    bars.showSnackbar("请核对现场停水情况和趣智校园账单")
                }
            }
        }
        LaunchedEffect(Unit) {
            ShowerEvents.ordersRestored.collect {
                bars.showSnackbar("尚未确认停水，请靠近水表重试或到趣智校园核实")
            }
        }
        InvitationScreen(verify, if (active.isEmpty()) null else { { confirming = true } })
        if (confirming && active.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { confirming = false },
                title = { Text("停止并结算") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Hint("请核对水表编号，确认后会尝试停水并结算原订单。")
                        active.forEach { target ->
                            val busy = target.snCode in stopping
                            TextButton(enabled = !busy, onClick = {
                                confirming = false
                                ShowerWatchService.finishShower(applicationContext, target.snCode, target)
                            }) { Text(if (busy) "正在停止…" else "确认停止 · ${target.snCode}") }
                        }
                    }
                },
                confirmButton = { TextButton({ confirming = false }) { Text("取消") } }
            )
        }
    }

    @Composable
    private fun SessionApp(
        openOngoing: Boolean, onOngoingHandled: () -> Unit,
        showAbout: Boolean, onAbout: () -> Unit, closeAbout: () -> Unit,
        onRecharge: () -> Unit, returning: Boolean, returned: () -> Unit,
        bars: SnackbarHostState, vm: MainViewModel = viewModel()
    ) {
        var loggedIn by remember { mutableStateOf(PrefsHelper.isLoggedIn) }
        var askLogout by remember { mutableStateOf(false) }
        val owner = LocalLifecycleOwner.current
        val refreshAfterPayment by rememberUpdatedState(returning)
        val onReturn by rememberUpdatedState(returned)
        DisposableEffect(owner, loggedIn) {
            if (loggedIn) {
                vm.initManagers(applicationContext)
                vm.refreshWallet(force = true)
                vm.loadSchoolName()
            }
            val events = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        if (loggedIn && !vm.kickedOut) {
                            vm.startKickWatch()
                            vm.syncActiveOrdersFromPrefs()
                            vm.reconcileShowerOnResume()
                            vm.onAppForegrounded()
                        }
                        if (refreshAfterPayment) {
                            onReturn()
                            if (loggedIn && !vm.kickedOut) vm.refreshWallet(force = true)
                            vm.toastMessage = "请以趣智校园到账记录为准，未确认前请勿重复付款"
                        }
                    }
                    Lifecycle.Event.ON_PAUSE -> vm.stopKickWatch()
                    Lifecycle.Event.ON_STOP -> if (loggedIn) vm.onAppBackgrounded()
                    else -> Unit
                }
            }
            owner.lifecycle.addObserver(events)
            onDispose {
                owner.lifecycle.removeObserver(events)
                vm.stopKickWatch()
            }
        }
        LaunchedEffect(openOngoing, loggedIn) {
            if (openOngoing) {
                onOngoingHandled()
                if (loggedIn && !vm.isShowering) {
                    vm.activeOrders.singleOrNull()?.let { order ->
                        val target = ShowerOrderTarget.capture(order) ?: return@let
                        vm.restoreShowerScreen(vm.phone, target)
                    }
                }
            }
        }
        val notice = vm.toastMessage
        LaunchedEffect(notice) {
            if (!notice.isNullOrBlank()) {
                bars.currentSnackbarData?.dismiss()
                bars.showSnackbar(notice, withDismissAction = true, duration = SnackbarDuration.Short)
                if (vm.toastMessage == notice) vm.toastMessage = null
            }
        }
        if (!loggedIn) {
            SignIn(onSignedIn = { vm.beginSession(); loggedIn = true }, onRecharge, onAbout, window)
        } else if (vm.kickedOut) {
            MessageBox("请重新登录", "账号已在别处登录或会话到期。如果仍在用水，请尽快登录原账号核实停水及结算。", "重新登录", {
                closeAbout()
                askLogout = false
                vm.logout(preserveActiveRecovery = true)
                loggedIn = false
            })
        } else {
            BathScreen(vm, onRecharge, onAbout)
        }
        if (showAbout && !vm.kickedOut) {
            About(loggedIn, vm.phone, closeAbout, onSignOut = { closeAbout(); askLogout = true })
        }
        if (askLogout && !vm.kickedOut) {
            fun idle() = !vm.isStartingShower && !vm.isStopping && !vm.isShowering &&
                canLogoutVoluntarily(PrefsHelper.getActiveOrders())
            if (idle()) {
                MessageBox("退出登录", "下次用水需要重新登录趣智校园。", "退出", {
                    askLogout = false
                    if (idle()) {
                        vm.logout()
                        loggedIn = false
                    }
                }, { askLogout = false })
            } else MessageBox("还有用水订单", "为保留停水入口，请确认用水结束后再退出。", "返回", { askLogout = false })
        }
    }
}

@Composable
private fun About(signedIn: Boolean, phone: String, close: () -> Unit, onSignOut: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Brand() },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (signedIn) DetailRow("当前账号", shortPhone(phone))
                Hint("轻沐是独立的第三方客户端，基于开源 LinYu 改编。登录信息直接交给趣智校园，登录状态加密保存在这台手机上。")
                Hint("选中热水器后核对设备号和预扣金额。用完请点停止，确认水表停水和订单结束再离开。")
                Hint("充值在微信或支付宝小程序中完成。若服务不可用，请使用趣智校园原版。")
                Hint("轻沐 ${BuildConfig.VERSION_NAME}  ·  LinYu 3.2.1  ·  MIT")
            }
        },
        confirmButton = { TextButton(close) { Text("知道了") } },
        dismissButton = if (signedIn) { { TextButton(onSignOut) { Text("退出登录") } } } else null,
        containerColor = MaterialTheme.colorScheme.surface
    )
}
