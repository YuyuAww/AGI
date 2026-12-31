package com.yuyua.agi.data.repository

import android.content.Context
import com.yuyua.agi.R
import com.yuyua.agi.agent.auth.EncryptedProviderCredentialStorage
import com.yuyua.agi.agent.auth.LiveProviderOAuthClient
import com.yuyua.agi.agent.auth.ProviderAccountSummary
import com.yuyua.agi.agent.auth.ProviderAuthException
import com.yuyua.agi.agent.auth.ProviderCredentialSessions
import com.yuyua.agi.agent.auth.ProviderCredentialBinding
import com.yuyua.agi.agent.auth.ProviderLoginPrompt
import com.yuyua.agi.agent.runtime.AgentRunController
import com.yuyua.agi.core.AppStrings

/** 仅由 AGI 主进程初始化和访问；调用方在 I/O 线程执行，不将返回的令牌写入配置。 */
internal object ProviderCredentialRepository {
    @Volatile private var sessions: ProviderCredentialSessions? = null

    @Synchronized
    fun init(context: Context) {
        if (sessions != null) return
        sessions = ProviderCredentialSessions(EncryptedProviderCredentialStorage(context), LiveProviderOAuthClient())
    }

    fun account(providerId: String, authMode: String): ProviderAccountSummary? =
        sessions().account(providerId, authMode)

    fun binding(providerId: String, authMode: String): ProviderCredentialBinding = sessions().binding(providerId, authMode)

    fun isCurrent(binding: ProviderCredentialBinding): Boolean = sessions().isCurrent(binding)

    fun login(providerId: String, authMode: String, controller: AgentRunController,
        onPrompt: (ProviderLoginPrompt) -> Unit): ProviderAccountSummary =
        sessions().login(providerId, authMode, controller, onPrompt)

    fun accessToken(providerId: String, authMode: String, controller: AgentRunController,
        rejectedAccessToken: String? = null): String =
        sessions().accessToken(providerId, authMode, controller, rejectedAccessToken)

    fun disconnect(providerId: String, authMode: String, controller: AgentRunController): Boolean? =
        sessions().disconnect(providerId, authMode, controller)

    fun forget(providerId: String) = sessions().forget(providerId)

    private fun sessions(): ProviderCredentialSessions = sessions
        ?: throw ProviderAuthException(
            "oauth_not_initialized",
            AppStrings.get(
                R.string.repo_err_auth_service_not_ready,
                "登录服务尚未就绪，请重新打开 AGI",
            ),
        )
}
