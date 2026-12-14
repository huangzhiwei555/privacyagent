package com.privacy.agent.model

import com.privacy.agent.cloud.AgentResponse
import com.privacy.agent.cloud.CloudAgentAPI
import com.privacy.agent.cloud.ModelProvider
import com.privacy.agent.cloud.ModelProviderFactory

class OpenAICompatibleAgentModelProvider(
    baseUrl: String = CloudAgentAPI.DEFAULT_LOCAL_URL,
    model: String = CloudAgentAPI.DEFAULT_LOCAL_MODEL,
    options: ModelRequestOptions = ModelRequestOptions(),
    apiProviderId: String = "custom",
    provider: ModelProvider? = null
) : AgentModelProvider {
    private val api = CloudAgentAPI(
        baseUrl = baseUrl,
        model = model,
        options = options,
        provider = provider ?: ModelProviderFactory.create(
            apiProviderId = apiProviderId,
            baseUrl = baseUrl,
            model = model,
            options = options
        )
    )

    override val lastDebugInput: String
        get() = api.lastDebugInput

    override val lastDebugOutput: String
        get() = api.lastDebugOutput

    override suspend fun decide(request: AgentDecisionRequest): AgentResponse {
        return api.sendAndGetAction(
            maskBitmap = request.maskBitmap,
            taskPrompt = request.prompt,
            apiKey = request.apiKey
        )
    }
}
