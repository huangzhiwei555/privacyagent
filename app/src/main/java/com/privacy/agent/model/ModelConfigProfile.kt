package com.privacy.agent.model

data class ModelConfigProfile(
    val id: String,
    val name: String,
    val apiProviderId: String,
    val apiProviderLabel: String,
    val serverUrl: String,
    val modelName: String,
    val apiKey: String,
    val maxTokens: Int = ModelRequestOptions.DEFAULT_MAX_TOKENS,
    val temperature: Double = ModelRequestOptions.DEFAULT_TEMPERATURE,
    val topP: Double = ModelRequestOptions.DEFAULT_TOP_P,
    val frequencyPenalty: Double = ModelRequestOptions.DEFAULT_FREQUENCY_PENALTY,
    val supportsVision: Boolean = ModelRequestOptions.DEFAULT_SUPPORTS_VISION,
    val enableAutoGlmProtocol: Boolean = ModelRequestOptions.DEFAULT_ENABLE_AUTOGLM_PROTOCOL,
    /**
     * How to interpret model coordinates: auto / pixel / normalized_1000.
     * null keeps the legacy heuristic in CoordinateMapper.
     */
    val coordinateSpace: String? = null
) {
    val routeLabel: String
        get() = when {
            supportsVision && enableAutoGlmProtocol -> "识图 + AutoGLM"
            supportsVision -> "识图 + JSON"
            enableAutoGlmProtocol -> "文本 + AutoGLM"
            else -> "文本 + JSON"
        }

    fun displayName(): String = "$name ($routeLabel)"
}
