package com.hualala.linyu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hualala.linyu.model.DeviceInfo
import com.hualala.linyu.utils.MoneyFormat

@Composable
internal fun DetailRow(caption: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Hint(caption)
        Spacer(Modifier.width(12.dp))
        Text(value, Modifier.weight(1f), fontWeight = FontWeight.Medium, textAlign = TextAlign.End,
            fontSize = 15.sp, lineHeight = 22.sp)
    }
}

@Composable
internal fun ConfirmDevice(
    device: DeviceInfo,
    action: MeterAction,
    onConfirm: () -> Unit,
    onClose: () -> Unit
) {
    val message = when (action) {
        MeterAction.CHECKING -> "正在核对设备和订单…"
        MeterAction.OPEN -> "请对照机身编号。确认后按学校费率计费。水表提供时限时，轻沐会在到期时尝试停水结算。无时限请手动停止并结算。"
        MeterAction.RESUME -> "已找到本人订单。返回用水页不会新开一单。"
        MeterAction.RETRY -> "暂时无法核对状态。请检查网络或在趣智校园查看当前订单。"
        MeterAction.IN_USE -> "这台水表正在使用中，请选择空闲的设备。"
        MeterAction.OTHER_ORDER -> "你还有用水订单，请先核对上一单是否已结束。"
        MeterAction.UNSUPPORTED -> "这台设备不是可用的淋浴水表。请重新选取。"
    }
    val canProceed = action == MeterAction.OPEN || action == MeterAction.RESUME || action == MeterAction.RETRY
    AlertDialog(
        onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("核对水表", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(device.displayName.ifBlank { "热水器" }, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onSurface)
                DetailRow("设备号", device.snCode)
                if (device.withholdMoney.isFinite() && device.withholdMoney > 0)
                    DetailRow("预扣金额", MoneyFormat.withSymbol(device.withholdMoney))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Hint(message)
                if (device.needsBluetoothControl && canProceed) Hint("蓝牙表需要手机留在附近。请保持蓝牙开启。")
            }
        },
        confirmButton = {
            if (canProceed) Button(onConfirm) { Text(when (action) {
                MeterAction.OPEN -> "确认开水"
                MeterAction.RESUME -> "查看本单"
                else -> "重新查询"
            }) }
            else TextButton(onClose) { Text("返回") }
        },
        dismissButton = if (canProceed) { { TextButton(onClose) { Text("取消") } } } else null
    )
}

@Composable
internal fun InUse(
    name: String, serial: String, elapsed: Int, timeLeft: Int, deposit: Double,
    stopping: Boolean, canNotify: Boolean, onPermission: () -> Unit, onStop: () -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Brand()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                Spacer(Modifier.width(8.dp))
                Text(if (stopping) "正在确认" else "用水中", fontWeight = FontWeight.SemiBold)
            }
        }
        Pool {
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 28.dp, bottom = 52.dp)) {
                Text("已用时长", color = Mint, fontWeight = FontWeight.Medium)
                Text(elapsedLabel(elapsed), fontWeight = FontWeight.SemiBold, fontSize = if (elapsed > 3599) 34.sp else 42.sp,
                    lineHeight = 56.sp, color = Foam)
                when {
                    stopping -> Text("正在确认停水状态…", color = Foam, fontSize = 14.sp)
                    timeLeft > 0 -> Text("${elapsedLabel(timeLeft)} 后尝试停水结算", color = Foam, fontSize = 14.sp)
                    timeLeft < 0 -> Text("已超时，停水尚未确认", color = Foam, fontSize = 14.sp)
                }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surface, shape = Panel) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DetailRow("设备", name.ifBlank { "热水器" })
                DetailRow("设备号", serial)
                if (deposit.isFinite() && deposit > 0) DetailRow("预扣金额", MoneyFormat.withSymbol(deposit))
            }
        }
        val overdue = timeLeft < 0 && !stopping
        Text(if (overdue) "设备可能仍在出水。请靠近水表，检查蓝牙和网络，手动重试「停止并结算」。"
            else "请保持蓝牙开启并留在水表附近。返回桌面不会停止用水。",
            color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 23.sp, fontSize = 15.sp, modifier = Modifier.fillMaxWidth())
        Button(onStop, Modifier.fillMaxWidth().heightIn(min = 64.dp), enabled = !stopping,
            shape = ActionShape, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
            if (stopping) {
                CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(if (stopping) "正在核对停水状态" else "停止并结算", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        if (canNotify && !stopping) TextButton(onPermission) { Text("开启用水通知，方便随时停水") }
    }
}

@Composable
internal fun MessageBox(
    title: String, message: String, confirm: String, onConfirm: () -> Unit,
    onCancel: (() -> Unit)? = null, dismissText: String = "取消"
) {
    AlertDialog(onDismissRequest = onCancel ?: onConfirm, title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Hint(message) } },
        confirmButton = { TextButton(onConfirm) { Text(confirm) } },
        dismissButton = onCancel?.let { cancel -> { TextButton(cancel) { Text(dismissText) } } },
        containerColor = MaterialTheme.colorScheme.surface)
}

@Composable
internal fun Waiting(label: String) {
    AlertDialog(onDismissRequest = {}, confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(16.dp))
                Text(label, fontSize = 16.sp)
            }
        }, containerColor = MaterialTheme.colorScheme.surface)
}
