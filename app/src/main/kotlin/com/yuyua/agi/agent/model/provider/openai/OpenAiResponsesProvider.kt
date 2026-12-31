package com.yuyua.agi.agent.model.provider.openai

import com.yuyua.agi.R
import com.yuyua.agi.agent.model.AgentMessage
import com.yuyua.agi.agent.model.AgentToolDefinition
import com.yuyua.agi.agent.model.ProviderReplayOrigin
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
import com.yuyua.agi.core.AppStrings
import com.yuyua.agi.data.model.OpenAiEndpointMode
import java.io.InputStream
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal object OpenAiResponsesProvider : AgentProviderClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    override val id: String = "openai_responses"

    override val capabilities = ProviderCapabilities(
        endpoint = EndpointKind.RESPONSES,
        toolResultImages = true,
    )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val config = request.effectiveConfig
        val httpRequest = buildHttpRequest(request)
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
                throw AgentModelFailure.http(response.code, response.peekBody(16_384).string())
            }
            val assistant = readStreamingResponse(
                stream = response.body.byteStream(),
                runController = runController,
                onEvent = onEvent,
                origin = ProtocolCompat.replayOrigin(EndpointKind.RESPONSES, config),
            )
            onEvent(ProviderEvent.Completed(assistant.rawStopReason.ifBlank { null }))
            ProviderResponse(assistant)
        }
    }

    internal fun buildHttpRequest(request: ProviderRequest): Request {
        val config = request.effectiveConfig
        require(config.openAiEndpointMode == OpenAiEndpointMode.RESPONSES) {
            AppStrings.get(R.string.provider_err_not_responses_api, "当前 Provider 未配置为 Responses API")
        }
        val body = buildRequestJson(
            config = config,
            messages = request.messages,
            tools = request.effectiveTools,
            purpose = request.purpose,
            sessionId = request.sessionId,
            toolResultImages = request.toolResultImages,
        )
            .toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val headers = Headers.Builder()
            .add("Content-Type", "application/json; charset=utf-8")
            .add("Accept", "text/event-stream")
            .apply {
                if (config.apiKey.isNotBlank()) add("Authorization", "Bearer ${config.apiKey}")
            }
            .also {
                ProviderRequestHeaders.mergeInto(
                    it, config.baseUrl, config.customHeaders, request.sessionId, config.authMode, config.model,
                )
            }
            .build()
        return Request.Builder()
            .url(ProviderUrls.openAiResponsesUrl(config.baseUrl))
            .headers(headers)
            .post(body)
            .build()
    }

    internal fun buildRequestJson(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        sessionId: String = "",
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject = ResponsesRequestBuilder.build(
        config = config,
        messages = messages,
        tools = tools,
        purpose = purpose,
        sessionId = sessionId,
        toolResultImages = toolResultImages,
    )

    internal fun readStreamingResponse(
        stream: InputStream?,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
        origin: ProviderReplayOrigin = ProviderReplayOrigin.of(EndpointKind.RESPONSES),
    ): AgentMessage.Assistant = OpenAiResponsesStream.read(
        stream = stream,
        runController = runController,
        origin = origin,
        onEvent = onEvent,
    )
}
