package com.hualala.linyu.ui

import android.view.WindowManager
import android.view.Window
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
internal fun SignIn(onSignedIn: () -> Unit, onRecharge: () -> Unit, onAbout: () -> Unit, window: Window, vm: LoginViewModel = viewModel()) {
    val focus = LocalFocusManager.current
    val hasPrivateInput = vm.phone.isNotEmpty() || vm.password.isNotEmpty() || vm.smsCode.isNotEmpty()
    DisposableEffect(window, hasPrivateInput) {
        // Protect populated forms and recent-task thumbnails, including while the keyboard is closed.
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = (window.attributes.flags and flag) == flag
        if (hasPrivateInput && !alreadySecure) window.addFlags(flag)
        onDispose { if (hasPrivateInput && !alreadySecure) window.clearFlags(flag) }
    }
    val next = remember { FocusRequester() }
    val sms = vm.isSmsMode
    val secret = if (sms) vm.smsCode else vm.password
    val canSignIn = vm.canEditFields && canSubmit(vm.phone, secret, sms) && !vm.isSendingCode
    val result = vm.loginResult
    LaunchedEffect(result) {
        if (result?.isSuccess == true) {
            vm.resetResult()
            onSignedIn()
        }
    }
    fun signIn() {
        if (canSignIn) {
            focus.clearFocus()
            vm.login()
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Brand()
            TextButton(onClick = onAbout) { Text("使用说明") }
        }
        Spacer(Modifier.height(16.dp))
        Pool {
            Column(Modifier.fillMaxWidth(.64f).padding(start = 22.dp, top = 25.dp, bottom = 42.dp)) {
                Text("校园热水", fontWeight = FontWeight.Bold, fontSize = 27.sp, lineHeight = 36.sp, color = Foam)
                Spacer(Modifier.height(5.dp))
                Text("蓝牙搜设备  ·  扫码用水", color = Mint, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
        Spacer(Modifier.height(23.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(if (sms) "验证码登录" else "密码登录", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            TextButton({ focus.clearFocus(); vm.switchMode() }, enabled = vm.canEditFields && !vm.isSendingCode) {
                Text(if (sms) "用密码登录" else "用验证码登录")
            }
        }
        Spacer(Modifier.height(6.dp))
        val colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
        )
        OutlinedTextField(value = vm.phone,
            onValueChange = { vm.updatePhone(filterPhone(it)) },
            singleLine = true, enabled = vm.canEditFields,
            label = { Text("趣智校园手机号") },
            colors = colors, shape = ActionShape, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { next.requestFocus() }))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = secret,
            onValueChange = {
                vm.errorMessage = null
                if (sms) vm.smsCode = it.filter { c -> c in '0'..'9' }.take(8)
                else vm.password = it.take(128)
            },
            singleLine = true, enabled = vm.canEditFields,
            label = { Text(if (sms) "短信验证码" else "趣智校园密码") },
            visualTransformation = if (sms) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = if (sms) {
                {
                    TextButton(onClick = vm::sendSmsCode,
                        enabled = vm.phone.length == 11 && vm.canEditFields && vm.countdown == 0 && !vm.isSendingCode,
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        Text(when {
                            vm.isSendingCode -> "发送中"
                            vm.countdown > 0 -> "${vm.countdown} 秒"
                            else -> "获取验证码"
                        }, fontSize = 14.sp)
                    }
                }
            } else null,
            colors = colors, shape = ActionShape, modifier = Modifier.fillMaxWidth().focusRequester(next),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (sms) KeyboardType.NumberPassword else KeyboardType.Password,
                imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { signIn() })
        )
        vm.errorMessage?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(18.dp))
        SolidButton(if (vm.isLoading) "登录中" else "登录", ::signIn, canSignIn, vm.isLoading)
        Spacer(Modifier.height(12.dp))
        Text(if (sms) "请使用本人的趣智校园账号。未注册的号码登录时可能会自动注册。"
             else "密码只用于本次登录，轻沐不会保存密码。", color = MaterialTheme.colorScheme.onSurfaceVariant,
             fontSize = 13.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(18.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextButton({ focus.clearFocus(); onRecharge() }, Modifier.fillMaxWidth().heightIn(min = 56.dp),
            enabled = !vm.isLoading) { Text("只想充值？打开趣智校园小程序", fontWeight = FontWeight.Medium) }
        Spacer(Modifier.height(18.dp))
    }
}
