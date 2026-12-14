package com.privacy.agent.cloud

import com.privacy.agent.model.ModelRequestOptions

class DashScopeProvider(
    model: String = OpenAICompatibleProvider.DASHSCOPE_MODEL,
    options: ModelRequestOptions = ModelRequestOptions(),
    route: ModelRequestRoute = ModelRequestRoute.resolve(
        apiProviderId = "dashscope",
        baseUrl = OpenAICompatibleProvider.DASHSCOPE_URL,
        options = options
    )
) : OpenAICompatibleProvider(
    baseUrl = OpenAICompatibleProvider.DASHSCOPE_URL,
    model = model,
    options = options,
    route = route
)
