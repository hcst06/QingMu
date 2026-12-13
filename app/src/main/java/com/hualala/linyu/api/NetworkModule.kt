package com.hualala.linyu.api

import com.hualala.linyu.utils.PrefsHelper
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

object NetworkModule {
    @Volatile private var auth = ProjectAuthContext("", "", "", "", "")
    fun session(): ProjectAuthContext = auth

    /** 从 SharedPreferences 恢复登录态 */
    fun restoreFromPrefs(): Boolean {
        updateAuth(PrefsHelper.loginCode, PrefsHelper.userId, PrefsHelper.accountId,
            PrefsHelper.projectId, PrefsHelper.telephone)
        return auth.loginCode.isNotEmpty()
    }

    fun updateAuth(
        loginCode: String,
        userId: String,
        accountId: String,
        projectId: String,
        telephone: String
    ) {
        auth = ProjectAuthContext(loginCode, userId, accountId, projectId, telephone)
    }

    fun authFields(): Map<String, String> = auth.fields()

    /**
     * 官方 v3 API 固定要求的配置请求头。
     *
     * 参考 Funnyass_school（能正常结算）的 `ApiClient.headers()`：每个请求都带
     * `Config-Project`（= projectId）与 `Config-Keys`。我们此前完全没带，
     * 蓝牙结算（upload）因此报 226「加密校验失败」。
     */
    private val authInterceptor = Interceptor { chain ->
        val session = auth
        val request = authenticateProjectRequest(chain.request(), session)
        val response = chain.proceed(request)
        // 换账号期间返回的旧响应不能继续更新本地订单和账单。
        if (session.loginCode != auth.loginCode) {
            response.close()
            throw ProjectAuthException("登录状态已变化，请重试")
        }
        response
    }

    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val apiService: QzxyService = Retrofit.Builder()
        .baseUrl(QzxyService.BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(QzxyService::class.java)
}
