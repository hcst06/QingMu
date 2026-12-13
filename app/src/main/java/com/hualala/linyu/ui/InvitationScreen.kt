package com.hualala.linyu.ui

import android.app.Activity
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun InvitationScreen(onVerify: (String) -> Boolean, onStopOngoing: (() -> Unit)? = null) {
    // 邀请码只在当前页面内存里保留，不写入实例状态。
    var code by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val window = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
    }
    val populated = code.isNotEmpty()
    DisposableEffect(window, populated) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val protect = populated && window != null && (window.attributes.flags and flag) == 0
        if (protect) window?.addFlags(flag)
        onDispose { if (protect) window?.clearFlags(flag) }
    }

    fun verify() {
        if (code.isBlank()) return
        focus.clearFocus()
        visible = false
        invalid = !onVerify(code.trim())
        if (!invalid) code = ""
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
        .padding(horizontal = 22.dp, vertical = 20.dp)) {
        Brand()
        Spacer(Modifier.height(22.dp))
        Pool {
            Column(Modifier.fillMaxWidth(.68f).padding(start = 22.dp, top = 28.dp, bottom = 48.dp)) {
                Text("欢迎使用轻沐", color = Foam, fontWeight = FontWeight.Bold,
                    fontSize = 25.sp, lineHeight = 34.sp)
                Spacer(Modifier.height(6.dp))
                Text("校园热水", color = Mint, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(28.dp))
        Text("邀请验证", fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.height(8.dp))
        Hint("请输入邀请码，本机只需验证一次。")
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = code,
            onValueChange = { code = it; invalid = false },
            label = { Text("邀请码") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = invalid,
            shape = ActionShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
            ),
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton({ visible = !visible }, Modifier.padding(end = 6.dp)) {
                    Text(if (visible) "隐藏" else "查看")
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { verify() })
        )
        if (invalid) Text("邀请码不正确，请重试", color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(18.dp))
        SolidButton("验证并进入", ::verify, enabled = code.isNotBlank())
        if (onStopOngoing != null) {
            Spacer(Modifier.height(18.dp))
            OutlinedButton(
                onClick = { focus.clearFocus(); onStopOngoing() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shape = ActionShape,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text("停止当前用水", fontWeight = FontWeight.Bold) }
        }
    }
}
