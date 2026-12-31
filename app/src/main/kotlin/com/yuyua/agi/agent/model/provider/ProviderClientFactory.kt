package com.yuyua.agi.agent.model.provider

import com.yuyua.agi.data.model.GeminiEndpointMode
import com.yuyua.agi.data.model.ProviderTypes
import com.yuyua.agi.data.model.OpenAiEndpointMode
import com.yuyua.agi.data.provider.ProviderConnectionProfile
import com.yuyua.agi.agent.model.provider.anthropic.AnthropicMessagesProvider
import com.yuyua.agi.agent.model.provider.gemini.GeminiGenerateContentProvider
import com.yuyua.agi.agent.model.provider.gemini.GeminiInteractionsProvider
import com.yuyua.agi.agent.model.provider.gemini.VertexGenerateContentProvider
import com.yuyua.agi.agent.model.provider.openai.OpenAiChatCompletionsProvider
import com.yuyua.agi.agent.model.provider.openai.OpenAiResponsesProvider

internal object ProviderClientFactory {

    fun getClient(config: AgentModelClient.ModelConfig): AgentProviderClient {
        ProviderConnectionProfile.forAuthMode(config.authMode)?.let { profile ->
            return when (profile.endpointMode) {
                OpenAiEndpointMode.RESPONSES -> OpenAiResponsesProvider
                else -> OpenAiChatCompletionsProvider
            }
        }
        return when (config.providerType) {
            ProviderTypes.OPENAI_COMPATIBLE -> when (config.openAiEndpointMode) {
                OpenAiEndpointMode.RESPONSES -> OpenAiResponsesProvider
                else -> OpenAiChatCompletionsProvider
            }
            ProviderTypes.ANTHROPIC -> AnthropicMessagesProvider
            ProviderTypes.GEMINI -> when (GeminiEndpointMode.normalize(config.geminiEndpointMode)) {
                GeminiEndpointMode.VERTEX_AI -> VertexGenerateContentProvider
                GeminiEndpointMode.GENERATE_CONTENT -> GeminiGenerateContentProvider
                else -> GeminiInteractionsProvider
            }
            else -> error("不支持的 Provider 协议类型：${config.providerType}")
        }
    }
}
