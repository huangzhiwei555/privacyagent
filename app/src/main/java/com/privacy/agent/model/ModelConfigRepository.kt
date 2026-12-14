package com.privacy.agent.model

import android.content.Context
import com.google.gson.Gson
import com.privacy.agent.cloud.CloudAgentAPI

object ModelConfigRepository {
    private const val PREFS_NAME = "privacy_agent"
    private const val KEY_MODEL_CONFIGS_JSON = "model_configs_json"
    const val KEY_ACTIVE_MODEL_CONFIG_ID = "active_model_config_id"

    private val gson = Gson()

    fun loadProfiles(context: Context): List<ModelConfigProfile> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_MODEL_CONFIGS_JSON, null)
        val keyStore = SecureApiKeyStore(context)
        val profiles = stored?.let {
            runCatching { gson.fromJson(it, Array<ModelConfigProfile>::class.java).toList() }
                .getOrNull()
        }.orEmpty()
            .filter { it.id.isNotBlank() }
            .map { profile ->
                val normalized = normalizeProfile(profile)
                val secureKey = keyStore.load(normalized.id)
                val migratedKey = normalized.apiKey.takeIf { it.isNotBlank() }
                migratedKey?.let { keyStore.save(normalized.id, it) }
                normalized.copy(apiKey = migratedKey ?: secureKey)
            }

        if (profiles.isNotEmpty()) {
            saveProfiles(context, profiles)
            return profiles
        }

        val migrated = buildInitialProfiles(context)
        saveProfiles(context, migrated)
        if (prefs.getString(KEY_ACTIVE_MODEL_CONFIG_ID, null).isNullOrBlank()) {
            setActiveProfileId(context, migrated.first().id)
        }
        return migrated
    }

    fun getActiveProfile(context: Context): ModelConfigProfile {
        val profiles = loadProfiles(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val activeId = prefs.getString(KEY_ACTIVE_MODEL_CONFIG_ID, null)
        return profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    fun setActiveProfileId(context: Context, id: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTIVE_MODEL_CONFIG_ID, id)
            .apply()
        loadProfiles(context).firstOrNull { it.id == id }?.let { syncLegacyPreferences(context, it) }
    }

    fun saveProfiles(context: Context, profiles: List<ModelConfigProfile>) {
        val keyStore = SecureApiKeyStore(context)
        val normalized = profiles.ifEmpty { buildInitialProfiles(context) }
            .map { normalizeProfile(it) }
        normalized.forEach { profile ->
            keyStore.save(profile.id, profile.apiKey)
        }
        val storedProfiles = normalized.map { it.copy(apiKey = "") }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODEL_CONFIGS_JSON, gson.toJson(storedProfiles))
            .remove("api_key")
            .apply()
    }

    fun upsertProfile(context: Context, profile: ModelConfigProfile) {
        val profiles = loadProfiles(context).toMutableList()
        val index = profiles.indexOfFirst { it.id == profile.id }
        if (index >= 0) {
            profiles[index] = profile
        } else {
            profiles += profile
        }
        saveProfiles(context, profiles)
        setActiveProfileId(context, profile.id)
    }

    fun deleteProfile(context: Context, id: String): List<ModelConfigProfile> {
        val current = loadProfiles(context)
        if (current.size <= 1) return current
        val remaining = current.filterNot { it.id == id }.ifEmpty { current.take(1) }
        SecureApiKeyStore(context).delete(id)
        saveProfiles(context, remaining)
        setActiveProfileId(context, remaining.first().id)
        return remaining
    }

    fun newProfileId(): String = "profile_${System.currentTimeMillis()}"

    private fun normalizeProfile(profile: ModelConfigProfile): ModelConfigProfile {
        val isZhipuProfile = profile.apiProviderId == "zhipu_autoglm" ||
            profile.serverUrl.contains("open.bigmodel.cn", ignoreCase = true) ||
            profile.serverUrl.contains("api.z.ai", ignoreCase = true)
        val isGenericQwenProfile = (
            profile.apiProviderId == "ollama" ||
                profile.apiProviderId == "dashscope"
            ) && profile.modelName.contains("qwen", ignoreCase = true)
        return if (
            isZhipuProfile &&
            (
                profile.modelName.equals("autoglm-phone-9b", ignoreCase = true) ||
                    profile.modelName.equals("glm-4.6v-flash", ignoreCase = true)
            )
        ) {
            profile.copy(
                apiProviderId = "zhipu_autoglm",
                apiProviderLabel = "智谱 GLM / AutoGLM",
                modelName = "autoglm-phone"
            )
        } else if (
            profile.apiProviderId == "deepseek" &&
            profile.modelName.equals("deepseek-chat", ignoreCase = true)
        ) {
            profile.copy(
                serverUrl = CloudAgentAPI.DEEPSEEK_URL,
                modelName = CloudAgentAPI.DEEPSEEK_MODEL
            )
        } else if (
            isGenericQwenProfile &&
            profile.enableAutoGlmProtocol
        ) {
            profile.copy(enableAutoGlmProtocol = false)
        } else {
            profile
        }
    }

    fun syncLegacyPreferences(context: Context, profile: ModelConfigProfile) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(ModelRequestOptions.KEY_API_PROVIDER, profile.apiProviderId)
            .putString("server_url", profile.serverUrl)
            .putString("model_name", profile.modelName)
            .remove("api_key")
            .putInt(ModelRequestOptions.KEY_MAX_TOKENS, profile.maxTokens)
            .putFloat(ModelRequestOptions.KEY_TEMPERATURE, profile.temperature.toFloat())
            .putFloat(ModelRequestOptions.KEY_TOP_P, profile.topP.toFloat())
            .putFloat(ModelRequestOptions.KEY_FREQUENCY_PENALTY, profile.frequencyPenalty.toFloat())
            .putBoolean(ModelRequestOptions.KEY_SUPPORTS_VISION, profile.supportsVision)
            .putBoolean(ModelRequestOptions.KEY_ENABLE_AUTOGLM_PROTOCOL, profile.enableAutoGlmProtocol)
            .putString(
                ModelRequestOptions.KEY_COORDINATE_SPACE,
                ModelRequestOptions.normalizeCoordinateSpace(profile.coordinateSpace)
            )
            .apply()
    }

    private fun buildInitialProfiles(context: Context): List<ModelConfigProfile> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacyServer = prefs.getString("server_url", CloudAgentAPI.DEFAULT_LOCAL_URL)
            ?: CloudAgentAPI.DEFAULT_LOCAL_URL
        val legacyModel = prefs.getString("model_name", CloudAgentAPI.DEFAULT_LOCAL_MODEL)
            ?: CloudAgentAPI.DEFAULT_LOCAL_MODEL
        val legacyApiKey = prefs.getString("api_key", "") ?: ""

        val legacyProfile = ModelConfigProfile(
            id = "default_current",
            name = "当前配置",
            apiProviderId = prefs.getString(ModelRequestOptions.KEY_API_PROVIDER, "ollama") ?: "ollama",
            apiProviderLabel = "当前配置",
            serverUrl = legacyServer,
            modelName = legacyModel,
            apiKey = legacyApiKey,
            maxTokens = prefs.getInt(
                ModelRequestOptions.KEY_MAX_TOKENS,
                ModelRequestOptions.DEFAULT_MAX_TOKENS
            ),
            temperature = prefs.getFloat(
                ModelRequestOptions.KEY_TEMPERATURE,
                ModelRequestOptions.DEFAULT_TEMPERATURE.toFloat()
            ).toDouble(),
            topP = prefs.getFloat(
                ModelRequestOptions.KEY_TOP_P,
                ModelRequestOptions.DEFAULT_TOP_P.toFloat()
            ).toDouble(),
            frequencyPenalty = prefs.getFloat(
                ModelRequestOptions.KEY_FREQUENCY_PENALTY,
                ModelRequestOptions.DEFAULT_FREQUENCY_PENALTY.toFloat()
            ).toDouble(),
            supportsVision = prefs.getBoolean(
                ModelRequestOptions.KEY_SUPPORTS_VISION,
                ModelRequestOptions.DEFAULT_SUPPORTS_VISION
            ),
            enableAutoGlmProtocol = prefs.getBoolean(
                ModelRequestOptions.KEY_ENABLE_AUTOGLM_PROTOCOL,
                ModelRequestOptions.DEFAULT_ENABLE_AUTOGLM_PROTOCOL
            )
        )

        return listOf(
            legacyProfile,
            ModelConfigProfile(
                id = "preset_autoglm",
                name = "AutoGLM 手机控制",
                apiProviderId = "zhipu_autoglm",
                apiProviderLabel = "智谱 GLM / AutoGLM",
                serverUrl = "https://open.bigmodel.cn/api/paas/v4/chat/completions",
                modelName = "autoglm-phone",
                apiKey = "",
                supportsVision = true,
                enableAutoGlmProtocol = true
            ),
            ModelConfigProfile(
                id = "preset_deepseek_text",
                name = "DeepSeek 文本路线",
                apiProviderId = "deepseek",
                apiProviderLabel = "DeepSeek",
                serverUrl = CloudAgentAPI.DEEPSEEK_URL,
                modelName = CloudAgentAPI.DEEPSEEK_MODEL,
                apiKey = "",
                supportsVision = false,
                enableAutoGlmProtocol = false
            )
        ).distinctBy { it.id }
    }
}
