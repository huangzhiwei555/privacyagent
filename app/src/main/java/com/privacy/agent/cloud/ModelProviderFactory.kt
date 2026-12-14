package com.privacy.agent.cloud

import com.privacy.agent.model.ModelRequestOptions

object ModelProviderFactory {
    fun create(
        apiProviderId: String,
        baseUrl: String,
        model: String,
        options: ModelRequestOptions
    ): ModelProvider {
        val route = ModelRequestRoute.resolve(
            apiProviderId = apiProviderId,
            baseUrl = baseUrl,
            options = options
        )
        val normalizedProviderId = apiProviderId.lowercase()
        if (route.useZhipuOfficialFormat) {
            val zhipuModel = if (
                model.isBlank() ||
                model.equals("glm-4.6v-flash", ignoreCase = true) ||
                model.equals("autoglm-phone-9b", ignoreCase = true)
            ) {
                ZhipuProvider.ZHIPU_VISION_MODEL
            } else {
                model
            }
            return ZhipuProvider(
                baseUrl = ZhipuProvider.ZHIPU_URL,
                model = zhipuModel,
                options = options,
                route = route
            )
        }

        return when {
            route.provider == ModelRequestRoute.ProviderFamily.MOCK -> MockProvider()
            route.provider == ModelRequestRoute.ProviderFamily.OLLAMA ||
                route.provider == ModelRequestRoute.ProviderFamily.LMSTUDIO ||
                route.useLocalOpenAiCompatibleFormat -> OllamaProvider(
                    baseUrl = baseUrl,
                    model = model,
                    options = options,
                    route = route
                )
            normalizedProviderId == "dashscope" -> if (baseUrl.isBlank()) {
                DashScopeProvider(
                    model = model.ifBlank { OpenAICompatibleProvider.DASHSCOPE_MODEL },
                    options = options,
                    route = route
                )
            } else {
                OpenAICompatibleProvider(
                    baseUrl = baseUrl,
                    model = model.ifBlank { OpenAICompatibleProvider.DASHSCOPE_MODEL },
                    options = options,
                    route = route
                )
            }
            else -> OpenAICompatibleProvider(
                baseUrl = baseUrl,
                model = model,
                options = options,
                route = route
            )
        }
    }
}
