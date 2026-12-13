package com.hualala.linyu.data

import com.hualala.linyu.utils.PrefsHelper
import java.security.MessageDigest
import java.util.Base64

/** 本机试用入口。换码后原验证记录自动失效，账号权限仍由服务方管理。 */
internal class InvitationGate(private val digest: String = DIGEST) {
    val accepted: Boolean get() = PrefsHelper.verifiedInvitation == digest

    fun verify(input: String): Boolean {
        val code = input.trim()
        if (code.isEmpty()) return false
        val hash = MessageDigest.getInstance("SHA-256").digest(code.toByteArray())
        if (Base64.getEncoder().encodeToString(hash) != digest) return false
        PrefsHelper.verifiedInvitation = digest
        return true
    }

    companion object {
        const val DIGEST = "hSy9XjOG2KqiRUHeIrkWU2yFnQZPvpQenqpVa1AfA/Q="
    }
}
