package com.privacy.agent.cloud

import com.privacy.agent.model.ModelRequestOptions

data class ModelRequestRoute(
    val provider: ProviderFamily,
    val protocol: ActionProtocol,
    val endpointKind: EndpointKind,
    val sendVisionInput: Boolean
) {
    val useZhipuOfficialFormat: Boolean
        get() = provider == ProviderFamily.ZHIPU && endpointKind == EndpointKind.ZHIPU_REMOTE

    val useLocalOpenAiCompatibleFormat: Boolean
        get() = endpointKind == EndpointKind.CUSTOM_LOCAL

    val label: String
        get() = "${provider.name.lowercase()}_${protocol.name.lowercase()}_${endpointKind.name.lowercase()}"

    enum class ProviderFamily {
        ZHIPU,
        DASHSCOPE,
        OLLAMA,
        LMSTUDIO,
        OPENAI,
        OPENROUTER,
        DEEPSEEK,
        MOCK,
        CUSTOM
    }

    enum class ActionProtocol {
        AUTO_GLM,
        JSON
    }

    enum class EndpointKind {
        SUPPLIER_DEFAULT,
        ZHIPU_REMOTE,
        CUSTOM_LOCAL,
        MOCK
    }

    companion object {
        fun resolve(
            apiProviderId: String,
            baseUrl: String,
            options: ModelRequestOptions
        ): ModelRequestRoute {
            val protocol = if (options.enableAutoGlmProtocol) {
                ActionProtocol.AUTO_GLM
            } else {
                ActionProtocol.JSON
            }
            val provider = resolveProvider(apiProviderId, baseUrl, protocol)
            val endpointKind = resolveEndpointKind(provider, protocol)
            return ModelRequestRoute(
                provider = provider,
                protocol = protocol,
                endpointKind = endpointKind,
                sendVisionInput = shouldSendVisionInput(
                    options = options,
                    protocol = protocol,
                    endpointKind = endpointKind
                )
            )
        }

        private fun resolveProvider(
            apiProviderId: String,
            baseUrl: String,
            protocol: ActionProtocol
        ): ProviderFamily {
            val id = apiProviderId.trim().lowercase()
            val url = baseUrl.trim().lowercase()
            if (protocol == ActionProtocol.AUTO_GLM) {
                return when (id) {
                    "mock" -> ProviderFamily.MOCK
                    "zhipu_autoglm" -> ProviderFamily.ZHIPU
                    "custom" -> ProviderFamily.CUSTOM
                    else -> resolveNormalProvider(id, url)
                }
            }
            return resolveNormalProvider(id, url)
        }

        private fun resolveNormalProvider(
            id: String,
            url: String
        ): ProviderFamily {
            return when {
                id == "mock" -> ProviderFamily.MOCK
                id == "zhipu_autoglm" || url.contains("open.bigmodel.cn") || url.contains("api.z.ai") -> {
                    ProviderFamily.ZHIPU
                }
                id == "dashscope" || url.contains("dashscope.aliyuncs.com") -> ProviderFamily.DASHSCOPE
                id == "ollama" -> ProviderFamily.OLLAMA
                id == "lmstudio" -> ProviderFamily.LMSTUDIO
                id == "openai" || url.contains("api.openai.com") -> ProviderFamily.OPENAI
                id == "openrouter" || url.contains("openrouter.ai") -> ProviderFamily.OPENROUTER
                id == "deepseek" || url.contains("api.deepseek.com") -> ProviderFamily.DEEPSEEK
                else -> ProviderFamily.CUSTOM
            }
        }

        private fun resolveEndpointKind(
            provider: ProviderFamily,
            protocol: ActionProtocol
        ): EndpointKind {
            if (provider == ProviderFamily.MOCK) return EndpointKind.MOCK
            if (protocol == ActionProtocol.AUTO_GLM) {
                return when (provider) {
                    ProviderFamily.ZHIPU -> EndpointKind.ZHIPU_REMOTE
                    ProviderFamily.CUSTOM -> EndpointKind.CUSTOM_LOCAL
                    else -> EndpointKind.SUPPLIER_DEFAULT
                }
            }
            return EndpointKind.SUPPLIER_DEFAULT
        }

        private fun shouldSendVisionInput(
            options: ModelRequestOptions,
            protocol: ActionProtocol,
            endpointKind: EndpointKind
        ): Boolean {
            if (
                protocol == ActionProtocol.AUTO_GLM &&
                endpointKind == EndpointKind.CUSTOM_LOCAL
            ) {
                return true
            }
            if (!options.supportsVision) return false
            return true
        }
    }
}
