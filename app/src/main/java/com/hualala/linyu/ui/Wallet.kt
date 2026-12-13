package com.hualala.linyu.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun walletIntent(route: WalletRoute) = Intent(Intent.ACTION_VIEW, Uri.parse(route.uri))
    .setPackage(route.pkg)

internal fun launchWallet(context: Context, route: WalletRoute): Boolean =
    try {
        context.startActivity(walletIntent(route))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RechargeSheet(onDismiss: () -> Unit, onLeaving: () -> Unit) {
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf<String?>(null) }
    var launched by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("充值", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("付款前请核对小程序名称、学校和手机号。金额与到账状态以趣智校园为准。", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            WalletRoute.entries.forEach { route ->
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !launched) {
                        launched = true
                        if (launchWallet(context, route)) {
                            onLeaving()
                            onDismiss()
                        } else {
                            unavailable = route.label
                            launched = false
                        }
                    }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(if (route == WalletRoute.ALIPAY) Color(0xFF2977DB)
                            else Color(0xFF17AB64), RoundedCornerShape(5.dp)))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(route.label, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(route.step, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp, lineHeight = 20.sp)
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, Modifier.size(19.dp))
                    }
                }
            }
            unavailable?.let {
                Text("无法打开${it}。你可以换一种方式，或在已安装的微信、支付宝中搜索「趣智校园」。",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("取消") }
        }
    }
}
