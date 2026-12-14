package com.privacy.agent.cloud

import com.privacy.agent.model.ModelRequestOptions

class OllamaProvider(
    baseUrl: String = OpenAICompatibleProvider.DEFAULT_LOCAL_URL,
    model: String = OpenAICompatibleProvider.DEFAULT_LOCAL_MODEL,
    options: ModelRequestOptions = ModelRequestOptions(),
    route: ModelRequestRoute = ModelRequestRoute.resolve(
        apiProviderId = "ollama",
        baseUrl = baseUrl,
        options = options
    )
) : OpenAICompatibleProvider(
    baseUrl = baseUrl,
    model = model,
    options = options,
    route = route
)
