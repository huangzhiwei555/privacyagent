package com.privacy.agent.cloud

import com.google.gson.JsonObject
import com.privacy.agent.model.ModelRequestOptions
import okhttp3.Request

class ZhipuProvider(
    baseUrl: String = ZHIPU_URL,
    model: String = ZHIPU_VISION_MODEL,
    options: ModelRequestOptions = ModelRequestOptions(),
    route: ModelRequestRoute = ModelRequestRoute.resolve(
        apiProviderId = "zhipu_autoglm",
        baseUrl = baseUrl,
        options = options
    )
) : OpenAICompatibleProvider(
    baseUrl = baseUrl,
    model = model,
    options = options,
    route = route
) {
    companion object {
        const val ZHIPU_URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
        const val ZHIPU_VISION_MODEL = "autoglm-phone"
        private const val ZHIPU_MAX_TOKENS = 2048
    }

    override fun buildProviderRequestBody(
        encodedImage: EncodedModelImage,
        promptForModel: String,
        localMaskImageUrl: String?,
        stream: Boolean
    ): JsonObject {
        val userContent: Any = if (route.sendVisionInput) {
            listOf(
                mapOf(
                    "type" to "image_url",
                    "image_url" to mapOf("url" to encodedImage.base64)
                ),
                mapOf("type" to "text", "text" to promptForModel)
            )
        } else {
            promptForModel
        }

        return JsonObject().apply {
            addProperty("model", model)
            add(
                "messages",
                com.google.gson.Gson().toJsonTree(
                    listOf(
                        mapOf("role" to "system", "content" to systemPrompt),
                        mapOf("role" to "user", "content" to userContent)
                    )
                )
            )
            addProperty("max_tokens", options.maxTokens.coerceAtMost(ZHIPU_MAX_TOKENS))
            addProperty("temperature", options.temperature)
            addProperty("top_p", options.topP)
            addProperty("stream", stream)
            add(
                "thinking",
                JsonObject().apply {
                    addProperty("type", if (options.enableAutoGlmProtocol) "enabled" else "disabled")
                }
            )
        }
    }

    override fun buildImageUrl(
        encodedImage: EncodedModelImage,
        localMaskImageUrl: String?
    ): String {
        return encodedImage.base64
    }

    override fun beforeSendRequest(request: Request, stream: Boolean): Request {
        // Keep the first real request non-streaming for Zhipu. It returns clearer 400 errors
        // and avoids models that do not support a specific stream mode.
        return request
    }
}
