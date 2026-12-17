package com.privacy.agent.model

import android.content.Context

data class ModelRequestOptions(
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val temperature: Double = DEFAULT_TEMPERATURE,
    val topP: Double = DEFAULT_TOP_P,
    val frequencyPenalty: Double = DEFAULT_FREQUENCY_PENALTY,
    val supportsVision: Boolean = DEFAULT_SUPPORTS_VISION,
    val enableAutoGlmProtocol: Boolean = DEFAULT_ENABLE_AUTOGLM_PROTOCOL,
    val coordinateSpace: String = DEFAULT_COORDINATE_SPACE
) {
    companion object {
        const val KEY_API_PROVIDER = "api_provider"
        const val KEY_MAX_TOKENS = "max_tokens"
        const val KEY_TEMPERATURE = "temperature"
        const val KEY_TOP_P = "top_p"
        const val KEY_FREQUENCY_PENALTY = "frequency_penalty"
        const val KEY_SUPPORTS_VISION = "supports_vision"
        const val KEY_ENABLE_AUTOGLM_PROTOCOL = "enable_autoglm_protocol"
        const val KEY_COORDINATE_SPACE = "coordinate_space"

        const val DEFAULT_MAX_TOKENS = 10000
        const val DEFAULT_TEMPERATURE = 0.0

        // Greedy decoding must not be perturbed by nucleus sampling or a
        // frequency penalty: with temperature 0 these only add noise across
        // providers and make small models (e.g. GLM-Phone-9B) drift between
        // identical steps. Keep neutral values; users can still override per
        // profile.
        const val DEFAULT_TOP_P = 1.0
        const val DEFAULT_FREQUENCY_PENALTY = 0.0
        const val DEFAULT_SUPPORTS_VISION = true
        const val DEFAULT_ENABLE_AUTOGLM_PROTOCOL = false
        const val DEFAULT_COORDINATE_SPACE = "auto"

        val VALID_COORDINATE_SPACES = setOf("auto", "pixel", "normalized_1000")

        fun normalizeCoordinateSpace(value: String?): String {
            val normalized = value?.trim()?.lowercase().orEmpty()
            return if (normalized in VALID_COORDINATE_SPACES) normalized else DEFAULT_COORDINATE_SPACE
        }

        fun fromPreferences(context: Context): ModelRequestOptions {
            val activeProfile = runCatching { ModelConfigRepository.getActiveProfile(context) }.getOrNull()
            if (activeProfile != null) return fromProfile(activeProfile)

            val prefs = context.getSharedPreferences("privacy_agent", Context.MODE_PRIVATE)
            return ModelRequestOptions(
                maxTokens = prefs.getInt(KEY_MAX_TOKENS, DEFAULT_MAX_TOKENS),
                temperature = prefs.getFloat(KEY_TEMPERATURE, DEFAULT_TEMPERATURE.toFloat()).toDouble(),
                topP = prefs.getFloat(KEY_TOP_P, DEFAULT_TOP_P.toFloat()).toDouble(),
                frequencyPenalty = prefs.getFloat(
                    KEY_FREQUENCY_PENALTY,
                    DEFAULT_FREQUENCY_PENALTY.toFloat()
                ).toDouble(),
                supportsVision = prefs.getBoolean(KEY_SUPPORTS_VISION, DEFAULT_SUPPORTS_VISION),
                enableAutoGlmProtocol = prefs.getBoolean(
                    KEY_ENABLE_AUTOGLM_PROTOCOL,
                    DEFAULT_ENABLE_AUTOGLM_PROTOCOL
                ),
                coordinateSpace = normalizeCoordinateSpace(
                    prefs.getString(KEY_COORDINATE_SPACE, DEFAULT_COORDINATE_SPACE)
                )
            )
        }

        fun fromProfile(profile: ModelConfigProfile): ModelRequestOptions {
            return ModelRequestOptions(
                maxTokens = profile.maxTokens,
                temperature = profile.temperature,
                topP = profile.topP,
                frequencyPenalty = profile.frequencyPenalty,
                supportsVision = profile.supportsVision,
                enableAutoGlmProtocol = profile.enableAutoGlmProtocol,
                coordinateSpace = normalizeCoordinateSpace(profile.coordinateSpace)
            )
        }
    }
}
