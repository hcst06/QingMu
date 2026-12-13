package com.hualala.linyu.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hualala.linyu.data.AuthRepository
import com.hualala.linyu.model.LoginData
import com.hualala.linyu.utils.UserFeedback
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LoginViewModel : ViewModel() {
    var phone by mutableStateOf("")
        private set
    var password by mutableStateOf("")
    var smsCode by mutableStateOf("")
    var isSmsMode by mutableStateOf(true)
    var isLoading by mutableStateOf(false)
    var isSendingCode by mutableStateOf(false)
        private set
    var countdown by mutableStateOf(0)
        private set
    var loginResult by mutableStateOf<Result<LoginData>?>(null)
    var errorMessage by mutableStateOf<String?>(null)
    val canEditFields: Boolean get() = !isLoading && loginResult?.isSuccess != true

    private val smsRequests = LoginSmsRequests()
    private var smsFormRevision = 0L
    private var countdownJob: Job? = null

    fun updatePhone(value: String) {
        if (!canEditFields || phone == value) return
        phone = value
        smsCode = ""
        errorMessage = null
        smsFormRevision++
        refreshSmsCountdown()
        password = ""
    }

    fun login() {
        if (!canEditFields || isSendingCode) return
        val sms = isSmsMode
        val number = phone
        val value = if (sms) smsCode else password
        if (!canSubmit(number, value, sms)) {
            errorMessage = if (sms) "请检查手机号和验证码" else "请检查手机号和密码"
            return
        }
        isLoading = true
        errorMessage = null
        viewModelScope.launch {
            try {
                val result = if (sms) AuthRepository.smsLogin(number, value)
                             else AuthRepository.login(number, value)
                loginResult = result
                if (result.isFailure) {
                    errorMessage = UserFeedback.message(result.exceptionOrNull()?.message.orEmpty(), "登录失败，请检查网络和账号后重试")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                errorMessage = "登录失败，请稍后重试"
            } finally {
                smsCode = LoginSecretPolicy.clearSmsCode(smsCode)
                password = LoginSecretPolicy.clearPassword(password)
                isLoading = false
            }
        }
    }

    fun sendSmsCode() {
        if (!canEditFields || !isSmsMode || phone.isBlank()) return
        if (phone.length != 11) { errorMessage = "请输入 11 位手机号"; return }

        val request = smsRequests.begin(phone, smsFormRevision, SystemClock.elapsedRealtime()) ?: return
        errorMessage = null
        refreshSmsCountdown()

        viewModelScope.launch {
            val result = AuthRepository.sendSmsCode(request.phone)
            if (!smsRequests.complete(request, result.isSuccess)) return@launch
            if (result.isFailure && request.matches(phone, smsFormRevision) && isSmsMode && canEditFields) {
                errorMessage = UserFeedback.smsSendMessage(result.exceptionOrNull()?.message)
            }
            if (request.phone == phone) refreshSmsCountdown()
        }
    }

    private fun refreshSmsCountdown() {
        fun update() {
            val status = if (isSmsMode) smsRequests.status(phone, SystemClock.elapsedRealtime())
                else LoginSmsRequests.Status()
            isSendingCode = status.pending
            countdown = status.secondsLeft
        }
        countdownJob?.cancel()
        update()
        countdownJob = if (countdown > 0) viewModelScope.launch {
            while (countdown > 0) { delay(1_000); update() }
        } else null
    }

    fun switchMode() {
        if (!canEditFields) return
        isSmsMode = !isSmsMode
        errorMessage = null
        smsFormRevision++
        refreshSmsCountdown()
        password = ""
        smsCode = ""
    }
    fun resetResult() {
        smsRequests.reset()
        smsFormRevision++
        password = LoginSecretPolicy.clearPassword(password)
        smsCode = ""
        phone = ""
        isSmsMode = true
        errorMessage = null
        loginResult = null
        refreshSmsCountdown()
    }
}
