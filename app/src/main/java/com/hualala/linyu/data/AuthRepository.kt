package com.hualala.linyu.data

import com.hualala.linyu.api.NetworkModule
import com.hualala.linyu.api.getVerificationCodeSafe
import com.hualala.linyu.api.loginSafe
import com.hualala.linyu.api.registerAndLoginSafe
import com.hualala.linyu.model.LoginData
import com.hualala.linyu.model.BaseResponse
import kotlinx.coroutines.CancellationException
import com.hualala.linyu.utils.MD5Utils
import com.hualala.linyu.utils.PrefsHelper
import com.hualala.linyu.utils.SignUtils

object AuthRepository {
    private suspend fun accept(phone: String, response: BaseResponse<LoginData>): Result<LoginData> {
        val data = response.data
        if (!response.success || data == null)
            return Result.failure(Exception(response.displayMessage ?: "登录失败"))
        // Gson can materialize a null Kotlin field. Do not persist incomplete responses.
        val code: String? = data.loginCode
        val account: com.hualala.linyu.model.UserAccount? = data.userAccount
        if (code.isNullOrBlank() || data.userId <= 0 || account == null || account.accountId <= 0 || account.projectId <= 0)
            return Result.failure(Exception("未取得可用的校园账户，请先在趣智校园确认学校和账户"))
        val uid = data.userId.toString()
        val aid = account.accountId.toString()
        val pid = account.projectId.toString()
        PrefsHelper.saveAuth(code, uid, aid, pid, phone)
        NetworkModule.updateAuth(code, uid, aid, pid, phone)
        ProjectAuthRepository.refreshAccounts()
        return Result.success(data)
    }

    suspend fun login(phone: String, passwordRaw: String): Result<LoginData> {
        return try {
            val encryptedPassword = MD5Utils.encryptPassword(passwordRaw)
            val response = NetworkModule.apiService.loginSafe(
                telephone = phone,
                password = encryptedPassword
            )
            accept(phone, response)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Only an explicit tap for the current login form can request an SMS. */
    suspend fun sendSmsCode(phone: String): Result<Unit> {
        return try {
            val secret = SignUtils.smsSecret(phone)
            val resp = NetworkModule.apiService.getVerificationCodeSafe(phone, secret)
            if (resp.success) Result.success(Unit)
            else Result.failure(Exception(resp.displayMessage ?: "发送失败"))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun smsLogin(phone: String, smsCode: String): Result<LoginData> {
        return try {
            val response = NetworkModule.apiService.registerAndLoginSafe(phone, smsCode)
            accept(phone, response)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
}
