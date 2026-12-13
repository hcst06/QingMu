package com.hualala.linyu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hualala.linyu.R
import com.hualala.linyu.model.ActiveOrder
import com.hualala.linyu.model.NearbyDevice
import com.hualala.linyu.utils.MoneyFormat

internal data class HomeData(
    val school: String,
    val balance: Double?,
    val updating: Boolean,
    val stale: Boolean,
    val scan: Scan,
    val nearby: List<NearbyDevice>,
    val occupied: Set<String>,
    val orders: List<ActiveOrder>,
    val pending: Int,
    val busy: Boolean
)
internal enum class Scan { IDLE, RUNNING, EMPTY, FAILED, FOUND }

@Composable
internal fun WaterHome(
    data: HomeData,
    onAccount: () -> Unit,
    onRefresh: () -> Unit,
    onRecharge: () -> Unit,
    onNearby: () -> Unit,
    onQr: () -> Unit,
    onChoose: (NearbyDevice) -> Unit,
    onResume: (ActiveOrder) -> Unit,
    onEnd: (ActiveOrder) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Brand()
                Spacer(Modifier.width(14.dp))
                Text(data.school.ifBlank { "校园热水" }, modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = colors.onSurfaceVariant)
                IconButton(onClick = onAccount) {
                    Icon(Icons.Default.Person, "账号与使用说明", tint = colors.onSurfaceVariant)
                }
            }
        }
        items(data.orders, key = { "order-" + it.snCode }) { order ->
            Surface(shape = Panel, color = colors.primaryContainer) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("待确认的用水订单", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(order.deviceName.ifBlank { "热水器" }, fontWeight = FontWeight.Medium)
                    Hint("设备号 ${order.snCode} · 请确认已经停水")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ onResume(order) }, Modifier.weight(1f).heightIn(min = 48.dp),
                            !data.busy, shape = ActionShape) { Text("查看订单") }
                        Button({ onEnd(order) }, Modifier.weight(1f).heightIn(min = 48.dp), !data.busy,
                            shape = ActionShape) { Text("停止用水") }
                    }
                }
            }
        }
        item {
            Pool {
                Column(Modifier.fillMaxWidth(.69f).padding(start = 22.dp, top = 12.dp, bottom = 22.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("趣智钱包余额", color = Foam, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        IconButton(onClick = onRefresh, enabled = !data.updating) {
                            if (data.updating) CircularProgressIndicator(Modifier.size(16.dp), color = Mint, strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, "刷新余额", Modifier.size(19.dp), tint = Mint)
                        }
                    }
                    Text(data.balance?.takeIf(Double::isFinite)?.let(MoneyFormat::withSymbol) ?: "¥ —",
                        color = Color.White, fontSize = 35.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (data.stale && !data.updating) {
                        Text(if (data.balance == null) "暂时查不到余额" else "上次余额，刷新失败",
                            color = Color(0xFFFFE1AA), fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onRecharge, colors = ButtonDefaults.buttonColors(containerColor = Foam, contentColor = Leaf),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp), modifier = Modifier.heightIn(min = 46.dp)) {
                        Text("去充值", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
                    }
                }
            }
        }
        if (data.pending > 0) item {
            Hint("还有 ${data.pending} 笔用水金额待确认。请稍后刷新余额，并以趣智校园账单为准。")
        }
        if (data.orders.isEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onNearby, Modifier.weight(1f).heightIn(min = 98.dp),
                        enabled = data.scan != Scan.RUNNING && !data.busy, shape = ActionShape,
                        contentPadding = PaddingValues(10.dp),
                        colors = ButtonDefaults.buttonColors(disabledContentColor = colors.primary, disabledContainerColor = colors.primaryContainer)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (data.scan == Scan.RUNNING) CircularProgressIndicator(Modifier.size(26.dp),
                                strokeWidth = 2.dp, color = colors.primary)
                            else NearbyIcon(Modifier.size(26.dp))
                            Spacer(Modifier.height(7.dp))
                            Text(if (data.scan == Scan.RUNNING) "搜索中" else "蓝牙搜设备", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                    Button(onQr, Modifier.weight(1f).heightIn(min = 98.dp), enabled = !data.busy,
                        shape = ActionShape, contentPadding = PaddingValues(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primaryContainer,
                            contentColor = colors.onPrimaryContainer)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(painterResource(R.drawable.ic_qr_code_scanner), null, Modifier.size(26.dp))
                            Spacer(Modifier.height(7.dp))
                            Text("扫设备码", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("附近的热水器", fontWeight = FontWeight.Bold, fontSize = 19.sp, modifier = Modifier.weight(1f))
                    if (data.nearby.isNotEmpty()) Hint("${data.nearby.size} 台")
                }
            }
            if (data.nearby.isEmpty()) item {
                Surface(shape = ActionShape, color = colors.surface) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(when (data.scan) {
                            Scan.RUNNING -> "正在搜索附近设备…"
                            Scan.FAILED -> "这次没能启动蓝牙扫描"
                            Scan.EMPTY, Scan.FOUND -> "附近没有找到热水器"
                            Scan.IDLE -> "靠近水表，选择一种方式"
                        }, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Hint(when (data.scan) {
                            Scan.FAILED, Scan.EMPTY -> "检查蓝牙和附近设备权限，或扫描机身上的二维码。"
                            Scan.FOUND -> "可扫描机身上的热水器二维码。"
                            else -> "选中或扫码后先核对设备号，点「确认开水」才会开始计费。"
                        })
                    }
                }
            }
            items(data.nearby, key = { it.mac }) { row ->
                val device = row.deviceInfo
                val occupied = device?.snCode in data.occupied
                Surface(shape = ActionShape, color = colors.surface) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !data.busy) { onChoose(row) }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_notify_shower), null, Modifier.size(24.dp), colors.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device?.displayName?.ifBlank { "热水器" } ?: "附近的水表", maxLines = 2,
                                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            Hint(device?.snCode?.let { "设备号 $it" } ?: "蓝牙尾号 " + row.mac.takeLast(5))
                        }
                        Spacer(Modifier.width(6.dp))
                        if (occupied) Text("使用中", color = colors.onSurfaceVariant, fontSize = 13.sp)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.outline)
                    }
                }
            }
        }
    }
}
