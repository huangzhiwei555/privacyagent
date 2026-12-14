package com.privacy.agent.cloud

import android.graphics.Bitmap
import com.privacy.agent.model.ModelRequestOptions

/**
 * Compatibility facade for the model decision layer.
 *
 * The heavy responsibilities are split into ModelProvider, ModelResponseParser,
 * AutoGlmActionParser and CoordinateMapper. Existing callers can still use this
 * class while newer code can depend directly on ModelProvider implementations.
 */
class CloudAgentAPI(
    baseUrl: String = DEFAULT_LOCAL_URL,
    model: String = DEFAULT_LOCAL_MODEL,
    options: ModelRequestOptions = ModelRequestOptions(),
    provider: ModelProvider? = null
) {
    companion object {
        const val DEFAULT_LOCAL_URL = "http://localhost:11434/v1/chat/completions"
        const val DEFAULT_LOCAL_MODEL = "qwen2.5-vl:7b"
        const val DASHSCOPE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
        const val DASHSCOPE_MODEL = "qwen2.5-vl-72b-instruct"
        const val DEEPSEEK_URL = OpenAICompatibleProvider.DEEPSEEK_URL
        const val DEEPSEEK_MODEL = OpenAICompatibleProvider.DEEPSEEK_MODEL

        fun normalizeServerUrl(rawUrl: String): String {
            return OpenAICompatibleProvider.normalizeServerUrl(rawUrl)
        }
    }

    private val modelProvider: ModelProvider = provider ?: OpenAICompatibleProvider(
        baseUrl = baseUrl,
        model = model,
        options = options
    )

    val endpointUrl: String
        get() = modelProvider.endpointUrl

    val lastDebugInput: String
        get() = modelProvider.lastDebugInput

    val lastDebugOutput: String
        get() = modelProvider.lastDebugOutput

    suspend fun sendAndGetAction(
        maskBitmap: Bitmap,
        taskPrompt: String,
        apiKey: String
    ): AgentResponse {
        return modelProvider.sendAndGetAction(
            maskBitmap = maskBitmap,
            taskPrompt = taskPrompt,
            apiKey = apiKey
        )
    }
}
