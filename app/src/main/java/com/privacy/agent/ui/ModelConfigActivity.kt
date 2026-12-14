package com.privacy.agent.ui

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.privacy.agent.R
import com.privacy.agent.cloud.CloudAgentAPI
import com.privacy.agent.cloud.ModelConnectionTester
import com.privacy.agent.databinding.ActivityModelConfigBinding
import com.privacy.agent.model.ModelConfigProfile
import com.privacy.agent.model.ModelConfigRepository
import com.privacy.agent.model.ModelRequestOptions
import kotlinx.coroutines.launch

class ModelConfigActivity : AppCompatActivity() {

    companion object {
        private const val KEY_ENABLE_PPOCR_ENGINE = "enable_ppocr_engine"
        private const val KEY_ENABLE_YOLO_IMAGE_MODEL = "enable_yolo_image_model"
        private const val KEY_ENABLE_LLAMA_TEXT_MODEL = "enable_llama_text_model"
        private const val KEY_STRICT_OUTBOUND_GATE = "strict_outbound_gate"
        private const val KEY_SAVE_ORIGINAL_SCREENSHOTS = "save_original_screenshots"
        private const val KEY_SAVE_DEBUG_OVERLAYS = "save_debug_overlays"
    }

    private data class ApiProviderPreset(
        val id: String,
        val label: String,
        val endpoint: String,
        val model: String,
        val requiresApiKey: Boolean,
        val supportsVision: Boolean,
        val enableAutoGlmProtocol: Boolean
    )

    private val providerPresets = listOf(
        ApiProviderPreset(
            id = "ollama",
            label = "Ollama / vLLM 本地",
            endpoint = CloudAgentAPI.DEFAULT_LOCAL_URL,
            model = CloudAgentAPI.DEFAULT_LOCAL_MODEL,
            requiresApiKey = false,
            supportsVision = true,
            enableAutoGlmProtocol = false
        ),
        ApiProviderPreset(
            id = "dashscope",
            label = "阿里云 DashScope",
            endpoint = CloudAgentAPI.DASHSCOPE_URL,
            model = CloudAgentAPI.DASHSCOPE_MODEL,
            requiresApiKey = true,
            supportsVision = true,
            enableAutoGlmProtocol = false
        ),
        ApiProviderPreset(
            id = "zhipu_autoglm",
            label = "智谱 GLM / AutoGLM",
            endpoint = "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            model = "autoglm-phone",
            requiresApiKey = true,
            supportsVision = true,
            enableAutoGlmProtocol = true
        ),
        ApiProviderPreset(
            id = "openai",
            label = "OpenAI",
            endpoint = "https://api.openai.com/v1/chat/completions",
            model = "gpt-4o",
            requiresApiKey = true,
            supportsVision = true,
            enableAutoGlmProtocol = false
        ),
        ApiProviderPreset(
            id = "deepseek",
            label = "DeepSeek",
            endpoint = CloudAgentAPI.DEEPSEEK_URL,
            model = CloudAgentAPI.DEEPSEEK_MODEL,
            requiresApiKey = true,
            supportsVision = false,
            enableAutoGlmProtocol = false
        ),
        ApiProviderPreset(
            id = "openrouter",
            label = "OpenRouter",
            endpoint = "https://openrouter.ai/api/v1/chat/completions",
            model = "openai/gpt-4o-mini",
            requiresApiKey = true,
            supportsVision = true,
            enableAutoGlmProtocol = false
        ),
        ApiProviderPreset(
            id = "lmstudio",
            label = "LM Studio 本地",
            endpoint = "http://localhost:1234/v1/chat/completions",
            model = "local-model",
            requiresApiKey = false,
            supportsVision = false,
            enableAutoGlmProtocol = false
        ),
        ApiProviderPreset(
            id = "custom",
            label = "自定义 OpenAI Compatible",
            endpoint = "",
            model = "",
            requiresApiKey = false,
            supportsVision = true,
            enableAutoGlmProtocol = false
        )
    )

    private lateinit var binding: ActivityModelConfigBinding
    private lateinit var modelConfigAdapter: ArrayAdapter<String>
    private val connectionTester = ModelConnectionTester()
    private var profiles: MutableList<ModelConfigProfile> = mutableListOf()
    private var selectedConfigIndex = 0
    private var selectedProviderIndex = 0
    private var bindingProfile = false

    private val prefs by lazy {
        getSharedPreferences("privacy_agent", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModelConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarConfig.setNavigationOnClickListener { finish() }
        setupModelConfigSpinner()
        setupProviderSpinner()
        loadProfiles()
        setupActions()
    }

    private fun setupModelConfigSpinner() {
        modelConfigAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, mutableListOf())
        modelConfigAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerModelConfig.adapter = modelConfigAdapter
        binding.spinnerModelConfig.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (bindingProfile || position == selectedConfigIndex || position !in profiles.indices) return
                selectedConfigIndex = position
                bindProfile(profiles[position])
                ModelConfigRepository.setActiveProfileId(this@ModelConfigActivity, profiles[position].id)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupProviderSpinner() {
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            providerPresets.map { it.label }
        ).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerProvider.adapter = adapter
        binding.spinnerProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (bindingProfile || position == selectedProviderIndex) return
                selectedProviderIndex = position
                applyProviderPreset(providerPresets[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun loadProfiles() {
        profiles = ModelConfigRepository.loadProfiles(this).toMutableList()
        val activeId = ModelConfigRepository.getActiveProfile(this).id
        selectedConfigIndex = profiles.indexOfFirst { it.id == activeId }.takeIf { it >= 0 } ?: 0
        refreshModelConfigSpinner()
        bindProfile(profiles[selectedConfigIndex])
    }

    private fun setupActions() {
        binding.btnNewModelConfig.setOnClickListener {
            val base = collectProfileFromFields(validate = false) ?: profiles.getOrNull(selectedConfigIndex)
            val profile = (base ?: ModelConfigRepository.getActiveProfile(this)).copy(
                id = ModelConfigRepository.newProfileId(),
                name = "新模型配置 ${profiles.size + 1}"
            )
            profiles += profile
            selectedConfigIndex = profiles.lastIndex
            ModelConfigRepository.saveProfiles(this, profiles)
            ModelConfigRepository.setActiveProfileId(this, profile.id)
            refreshModelConfigSpinner()
            bindProfile(profile)
        }

        binding.btnDeleteModelConfig.setOnClickListener {
            if (profiles.size <= 1) {
                Toast.makeText(this, "至少保留一个模型配置", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val deletingId = profiles[selectedConfigIndex].id
            profiles = ModelConfigRepository.deleteProfile(this, deletingId).toMutableList()
            selectedConfigIndex = 0
            refreshModelConfigSpinner()
            bindProfile(profiles.first())
        }

        binding.btnSaveConfig.setOnClickListener { saveConfig() }
        binding.btnTestConnection.setOnClickListener { testConnection() }
    }

    private fun refreshModelConfigSpinner() {
        bindingProfile = true
        modelConfigAdapter.clear()
        modelConfigAdapter.addAll(profiles.map { it.displayName() })
        modelConfigAdapter.notifyDataSetChanged()
        binding.spinnerModelConfig.setSelection(selectedConfigIndex.coerceIn(0, profiles.lastIndex), false)
        bindingProfile = false
    }

    private fun bindProfile(profile: ModelConfigProfile) {
        bindingProfile = true
        binding.etConfigName.setText(profile.name)
        selectedProviderIndex = providerPresets.indexOfFirst { it.id == profile.apiProviderId }
            .takeIf { it >= 0 } ?: providerPresets.lastIndex
        binding.spinnerProvider.setSelection(selectedProviderIndex, false)
        binding.etServerUrl.setText(
            runCatching { CloudAgentAPI.normalizeServerUrl(profile.serverUrl) }.getOrElse { profile.serverUrl }
        )
        binding.etModelName.setText(profile.modelName)
        binding.etApiKey.setText(profile.apiKey)
        binding.etMaxTokens.setText(profile.maxTokens.toString())
        binding.etTemperature.setText(profile.temperature.trimmedText())
        binding.etTopP.setText(profile.topP.trimmedText())
        binding.etFrequencyPenalty.setText(profile.frequencyPenalty.trimmedText())
        binding.switchVision.isChecked = profile.supportsVision
        binding.switchAutoGlm.isChecked = profile.enableAutoGlmProtocol
        binding.switchPpocr.isChecked = prefs.getBoolean(KEY_ENABLE_PPOCR_ENGINE, true)
        binding.switchYolo.isChecked = prefs.getBoolean(KEY_ENABLE_YOLO_IMAGE_MODEL, true)
        binding.switchLlamaText.isChecked = prefs.getBoolean(KEY_ENABLE_LLAMA_TEXT_MODEL, true)
        binding.switchLlamaText.isEnabled = true
        binding.switchStrictOutboundGate.isChecked = prefs.getBoolean(KEY_STRICT_OUTBOUND_GATE, true)
        binding.switchSaveOriginalScreenshots.isChecked =
            prefs.getBoolean(KEY_SAVE_ORIGINAL_SCREENSHOTS, false)
        binding.switchSaveDebugOverlays.isChecked =
            prefs.getBoolean(KEY_SAVE_DEBUG_OVERLAYS, false)
        updateApiKeyHint(providerPresets[selectedProviderIndex])
        bindingProfile = false
    }

    private fun applyProviderPreset(preset: ApiProviderPreset) {
        if (preset.endpoint.isNotBlank()) {
            binding.etServerUrl.setText(preset.endpoint)
        }
        if (preset.model.isNotBlank()) {
            binding.etModelName.setText(preset.model)
        }
        binding.switchVision.isChecked = preset.supportsVision
        binding.switchAutoGlm.isChecked = preset.enableAutoGlmProtocol
        updateApiKeyHint(preset)
    }

    private fun updateApiKeyHint(preset: ApiProviderPreset) {
        binding.etApiKey.hint = if (preset.requiresApiKey) {
            "API Key（该供应商通常必填）"
        } else {
            "API Key（本地服务可空）"
        }
    }

    private fun saveConfig() {
        val profile = collectProfileFromFields(validate = true) ?: return
        profiles[selectedConfigIndex] = profile
        ModelConfigRepository.upsertProfile(this, profile)
        ModelConfigRepository.syncLegacyPreferences(this, profile)
        refreshModelConfigSpinner()

        prefs.edit()
            .putBoolean(KEY_ENABLE_PPOCR_ENGINE, binding.switchPpocr.isChecked)
            .putBoolean(KEY_ENABLE_YOLO_IMAGE_MODEL, binding.switchYolo.isChecked)
            .putBoolean(KEY_ENABLE_LLAMA_TEXT_MODEL, binding.switchLlamaText.isChecked)
            .putBoolean(KEY_STRICT_OUTBOUND_GATE, binding.switchStrictOutboundGate.isChecked)
            .putBoolean(KEY_SAVE_ORIGINAL_SCREENSHOTS, binding.switchSaveOriginalScreenshots.isChecked)
            .putBoolean(KEY_SAVE_DEBUG_OVERLAYS, binding.switchSaveDebugOverlays.isChecked)
            .apply()

        Toast.makeText(this, getString(R.string.config_saved), Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun testConnection() {
        val profile = collectProfileFromFields(validate = true) ?: return
        binding.btnTestConnection.isEnabled = false
        binding.btnTestConnection.text = "测试中..."
        Toast.makeText(this, "正在测试 ${profile.modelName}", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            val result = connectionTester.test(profile)
            binding.btnTestConnection.isEnabled = true
            binding.btnTestConnection.text = "测试连接"
            result
                .onSuccess { Toast.makeText(this@ModelConfigActivity, it, Toast.LENGTH_LONG).show() }
                .onFailure {
                    Toast.makeText(
                        this@ModelConfigActivity,
                        "连接失败: ${it.message ?: it.javaClass.simpleName}",
                        Toast.LENGTH_LONG
                    ).show()
                }
        }
    }

    private fun collectProfileFromFields(validate: Boolean): ModelConfigProfile? {
        val current = profiles.getOrNull(selectedConfigIndex)
        val preset = providerPresets[selectedProviderIndex]
        val rawUrl = binding.etServerUrl.text?.toString()?.trim()
            .takeIf { !it.isNullOrEmpty() } ?: CloudAgentAPI.DEFAULT_LOCAL_URL
        val url = try {
            CloudAgentAPI.normalizeServerUrl(rawUrl)
        } catch (e: IllegalArgumentException) {
            if (validate) {
                Toast.makeText(this, e.message ?: "服务地址格式错误", Toast.LENGTH_SHORT).show()
            }
            return null
        }
        val maxTokens = parseIntField(
            text = binding.etMaxTokens.text?.toString(),
            fallback = ModelRequestOptions.DEFAULT_MAX_TOKENS,
            min = 1,
            max = 200000,
            label = "Max tokens",
            validate = validate
        ) ?: return null
        val temperature = parseDoubleField(
            text = binding.etTemperature.text?.toString(),
            fallback = ModelRequestOptions.DEFAULT_TEMPERATURE,
            min = 0.0,
            max = 2.0,
            label = "Temperature",
            validate = validate
        ) ?: return null
        val topP = parseDoubleField(
            text = binding.etTopP.text?.toString(),
            fallback = ModelRequestOptions.DEFAULT_TOP_P,
            min = 0.0,
            max = 1.0,
            label = "Top P",
            validate = validate
        ) ?: return null
        val frequencyPenalty = parseDoubleField(
            text = binding.etFrequencyPenalty.text?.toString(),
            fallback = ModelRequestOptions.DEFAULT_FREQUENCY_PENALTY,
            min = -2.0,
            max = 2.0,
            label = "Frequency penalty",
            validate = validate
        ) ?: return null

        return ModelConfigProfile(
            id = current?.id ?: ModelConfigRepository.newProfileId(),
            name = binding.etConfigName.text?.toString()?.trim()
                .takeIf { !it.isNullOrBlank() } ?: "未命名配置",
            apiProviderId = preset.id,
            apiProviderLabel = preset.label,
            serverUrl = url,
            modelName = binding.etModelName.text?.toString()?.trim()
                .takeIf { !it.isNullOrBlank() } ?: CloudAgentAPI.DEFAULT_LOCAL_MODEL,
            apiKey = binding.etApiKey.text?.toString()?.trim() ?: "",
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP,
            frequencyPenalty = frequencyPenalty,
            supportsVision = binding.switchVision.isChecked,
            enableAutoGlmProtocol = binding.switchAutoGlm.isChecked,
            // Preserve the debug/prefs-level override when editing other fields.
            coordinateSpace = current?.coordinateSpace
        )
    }

    private fun parseIntField(
        text: String?,
        fallback: Int,
        min: Int,
        max: Int,
        label: String,
        validate: Boolean
    ): Int? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: fallback
        if (value !in min..max) {
            if (validate) Toast.makeText(this, "$label 需要在 $min-$max 之间", Toast.LENGTH_SHORT).show()
            return null
        }
        return value
    }

    private fun parseDoubleField(
        text: String?,
        fallback: Double,
        min: Double,
        max: Double,
        label: String,
        validate: Boolean
    ): Double? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: fallback
        if (value < min || value > max) {
            if (validate) Toast.makeText(this, "$label 需要在 $min-$max 之间", Toast.LENGTH_SHORT).show()
            return null
        }
        return value
    }

    private fun Double.trimmedText(): String {
        return if (this % 1.0 == 0.0) toInt().toString() else toString()
    }
}
