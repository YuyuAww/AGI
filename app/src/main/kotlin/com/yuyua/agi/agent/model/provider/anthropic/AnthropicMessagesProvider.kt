package com.yuyua.agi.agent.model.provider.anthropic

import com.yuyua.agi.agent.model.AgentMessage
import com.yuyua.agi.agent.model.AgentToolDefinition
import com.yuyua.agi.agent.model.provider.AgentHttpClient
import com.yuyua.agi.agent.model.provider.AgentModelClient
import com.yuyua.agi.agent.model.provider.AgentModelFailure
import com.yuyua.agi.agent.model.provider.AgentProviderClient
import com.yuyua.agi.agent.model.provider.ProviderHttp
import com.yuyua.agi.agent.model.provider.EndpointKind
import com.yuyua.agi.agent.model.provider.ProtocolCompat
import com.yuyua.agi.agent.model.provider.ProviderCapabilities
import com.yuyua.agi.agent.model.provider.ProviderEvent
import com.yuyua.agi.agent.model.provider.ProviderRequest
import com.yuyua.agi.agent.model.provider.ProviderRequestHeaders
import com.yuyua.agi.agent.model.provider.ProviderRequestPurpose
import com.yuyua.agi.agent.model.provider.ProviderResponse
import com.yuyua.agi.agent.model.provider.ProviderUrls
import com.yuyua.agi.agent.runtime.AgentRunController
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal object AnthropicMessagesProvider : AgentProviderClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    override val id: String = "anthropic_messages"

    override val capabilities: ProviderCapabilities =
        ProviderCapabilities(
            endpoint = EndpointKind.ANTHROPIC_MESSAGES,
            toolResultImages = true,
        )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val config = request.effectiveConfig
        val headers = Headers.Builder()
            .add("Content-Type", "application/json; charset=utf-8")
            .add("Accept", "text/event-stream")
            .add("anthropic-version", config.anthropicVersion)
            .apply {
                if (config.apiKey.isNotBlank()) {
                    add("x-api-key", config.apiKey)
                }
                ProviderRequestHeaders.mergeInto(this, config.baseUrl, config.customHeaders, request.sessionId)
            }
            .build()
        val bodyJson = buildRequestJson(
            config = config,
            messages = request.messages,
            tools = request.effectiveTools,
            purpose = request.purpose,
            toolResultImages = request.toolResultImages,
        )
        val httpRequest = Request.Builder()
            .url(ProviderUrls.anthropicMessagesUrl(config.baseUrl))
            .headers(headers)
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runController.throwIfCancelled()
        onEvent(ProviderEvent.RequestStarted)
        return ProviderHttp.execute(
            client = AgentHttpClient.modelClient(request.purpose),
            providerId = config.providerId,
            authMode = config.authMode,
            request = httpRequest,
            controller = runController,
        ) { response ->
            onEvent(ProviderEvent.ResponseHeaders(response.code))
            if (!response.isSuccessful) {
                val errorBody = response.peekBody(16_384).string()
                throw AgentModelFailure.http(response.code, errorBody)
            }
            val compat = ProtocolCompat.anthropic(config)
            val assistant = AnthropicMessagesStream.read(
                stream = response.body.byteStream(),
                runController = runController,
                origin = ProtocolCompat.replayOrigin(EndpointKind.ANTHROPIC_MESSAGES, config),
                requireThinkingSignature = compat.requiresThinkingSignatureOnToolTurn,
                onEvent = onEvent,
            )
            onEvent(ProviderEvent.Completed(assistant.rawStopReason.ifBlank { null }))
            ProviderResponse(assistant)
        }
    }

    internal fun buildRequestJson(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject = AnthropicMessagesRequest.build(
        config = config,
        messages = messages,
        tools = tools,
        purpose = purpose,
        toolResultImages = toolResultImages,
    )
}
