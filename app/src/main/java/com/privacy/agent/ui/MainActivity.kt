package com.privacy.agent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import com.privacy.agent.BuildConfig
import com.privacy.agent.R
import com.privacy.agent.agent.AgentLoop
import com.privacy.agent.databinding.ActivityMainBinding
import com.privacy.agent.model.ModelConfigProfile
import com.privacy.agent.model.ModelConfigRepository
import com.privacy.agent.model.ModelRequestOptions
import com.privacy.agent.service.AgentForegroundService
import com.privacy.agent.util.AccessibilityUtils
import com.privacy.agent.util.StepDataStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var collectJob: Job? = null
    private var modelProfiles: List<ModelConfigProfile> = emptyList()
    private var selectedModelProfileIndex = 0
    private var bindingModelSelector = false

    companion object {
        const val PREF_HOME_OVERLAY_MODE = "home_overlay_mode"
        const val PREF_SPLIT_TASK_MODE = "split_task_mode"
        const val PREF_BASELINE_EXPERIMENT_MODE = "baseline_experiment_mode"
        const val PREF_SAVE_EXPERIMENT_ASSETS = "save_experiment_assets"

        // Debug-only adb entry point used by bench/run.py.
        const val EXTRA_TASK = "task"
        const val EXTRA_AUTO_START = "auto_start"
        const val EXTRA_MODEL_PROFILE = "model_profile"
        const val EXTRA_COORDINATE_SPACE = "coordinate_space"
        const val EXTRA_BASELINE = "baseline"
        const val EXTRA_SPLIT_TASK = "split_task"
        const val EXTRA_SAVE_ASSETS = "save_assets"
    }

    private val prefs by lazy {
        getSharedPreferences("privacy_agent", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar()
        setupDrawer()
        setupDataShortcuts()
        setupModelConfigSelector()
        setupButtons()
        applyDebugRunExtras()
    }

    /**
     * Debug-only automation hook for bench/run.py. Never runs in release builds.
     * Example:
     *   adb shell am start -n com.privacy.agent/.ui.MainActivity \
     *     --es task "填写姓名和手机号" --ez auto_start true --ez baseline false
     */
    private fun applyDebugRunExtras() {
        if (!BuildConfig.DEBUG) return
        val incoming = intent ?: return

        if (incoming.hasExtra(EXTRA_BASELINE)) {
            prefs.edit()
                .putBoolean(
                    PREF_BASELINE_EXPERIMENT_MODE,
                    incoming.getBooleanExtra(EXTRA_BASELINE, false)
                )
                .apply()
        }
        if (incoming.hasExtra(EXTRA_SPLIT_TASK)) {
            prefs.edit()
                .putBoolean(
                    PREF_SPLIT_TASK_MODE,
                    incoming.getBooleanExtra(EXTRA_SPLIT_TASK, true)
                )
                .apply()
        }
        if (incoming.hasExtra(EXTRA_SAVE_ASSETS)) {
            StepDataStore.setExperimentAssetSaving(
                this,
                incoming.getBooleanExtra(EXTRA_SAVE_ASSETS, false)
            )
        }
        incoming.getStringExtra(EXTRA_MODEL_PROFILE)
            ?.takeIf { it.isNotBlank() }
            ?.let { profileId ->
                if (ModelConfigRepository.loadProfiles(this).any { it.id == profileId }) {
                    ModelConfigRepository.setActiveProfileId(this, profileId)
                    refreshModelConfigSelector()
                }
            }

        val coordinateSpace = incoming.getStringExtra(EXTRA_COORDINATE_SPACE)
        if (coordinateSpace != null &&
            coordinateSpace in ModelRequestOptions.VALID_COORDINATE_SPACES
        ) {
            val profile = ModelConfigRepository.getActiveProfile(this)
            if (profile.coordinateSpace != coordinateSpace) {
                ModelConfigRepository.upsertProfile(
                    this,
                    profile.copy(coordinateSpace = coordinateSpace)
                )
                refreshModelConfigSelector()
            }
        }

        val task = incoming.getStringExtra(EXTRA_TASK)?.trim().orEmpty()
        if (task.isNotEmpty() && incoming.getBooleanExtra(EXTRA_AUTO_START, false)) {
            binding.etTaskInput.setText(task)
            binding.etTaskInput.post {
                if (binding.btnStart.isEnabled) {
                    binding.btnStart.performClick()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityStatus()
        refreshModelConfigSelector()
        // If service is not running but we have saved logs (e.g. after crash), restore them
        if (AgentForegroundService.instance == null && binding.tvLog.text.isNullOrEmpty()) {
            val saved = AgentForegroundService.loadSavedLogs(this)
            if (saved.isNotEmpty()) {
                binding.tvLog.text = saved
                binding.scrollLog.post { binding.scrollLog.fullScroll(View.FOCUS_DOWN) }
            }
        }
        collectServiceState()
    }

    override fun onPause() {
        super.onPause()
        collectJob?.cancel()
    }
    private fun collectServiceState() {
        collectJob?.cancel()
        var lastStatus = AgentLoop.Status.IDLE
        collectJob = lifecycleScope.launch {
            launch {
                AgentForegroundService.status.collectLatest { status ->
                    if (lastStatus == AgentLoop.Status.RUNNING &&
                        (status == AgentLoop.Status.COMPLETED || status == AgentLoop.Status.ERROR)
                    ) {
                        StepDataStore.load(this@MainActivity)
                        val stepCount = StepDataStore.stepCount()
                        Toast.makeText(
                            this@MainActivity,
                            if (stepCount > 0) {
                                getString(R.string.toast_steps_saved, stepCount)
                            } else {
                                getString(R.string.toast_no_steps_saved)
                            },
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    lastStatus = status
                    binding.tvStatus.text = when (status) {
                        AgentLoop.Status.IDLE -> getString(R.string.status_idle)
                        AgentLoop.Status.RUNNING -> getString(R.string.status_running)
                        AgentLoop.Status.COMPLETED -> getString(R.string.status_completed)
                        AgentLoop.Status.ERROR -> getString(R.string.status_error)
                    }
                    setRunningUI(status == AgentLoop.Status.RUNNING)
                }
            }
            launch {
                AgentForegroundService.logs.collectLatest { log ->
                    binding.tvLog.text = log
                    binding.scrollLog.post {
                        binding.scrollLog.fullScroll(View.FOCUS_DOWN)
                    }
                }
            }
        }
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
        binding.toolbar.inflateMenu(R.menu.main_toolbar)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_view_steps -> {
                    startActivity(Intent(this, StepHistoryActivity::class.java))
                    true
                }
                R.id.action_copy_log -> {
                    copyCurrentLog()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupDataShortcuts() {
        binding.btnOpenStepHistory.setOnClickListener {
            startActivity(Intent(this, StepHistoryActivity::class.java))
        }
        binding.btnOpenExperimentData.setOnClickListener {
            startActivity(Intent(this, ExperimentDataActivity::class.java))
        }
        binding.btnOpenSessionManager.setOnClickListener {
            startActivity(Intent(this, SessionManagerActivity::class.java))
        }
    }

    private fun setupDrawer() {
        binding.navView.setNavigationItemSelectedListener { item ->
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            when (item.itemId) {
                R.id.nav_chat -> { }
                R.id.nav_model_config -> {
                    startActivity(Intent(this, ModelConfigActivity::class.java))
                }
                R.id.nav_step_history -> {
                    startActivity(Intent(this, StepHistoryActivity::class.java))
                }
                R.id.nav_session_manager -> {
                    startActivity(Intent(this, SessionManagerActivity::class.java))
                }
                R.id.nav_logs -> {
                    startActivity(Intent(this, LogActivity::class.java))
                }
                R.id.nav_privacy -> {
                    startActivity(Intent(this, PrivacyActivity::class.java))
                }
                R.id.nav_experiment_data -> {
                    startActivity(Intent(this, ExperimentDataActivity::class.java))
                }
                R.id.nav_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
                R.id.nav_about -> appendLog("[关于] 个人AI小助手 v1.0")
            }
            true
        }
    }

    private fun setupModelConfigSelector() {
        binding.spinnerMainModelConfig.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (bindingModelSelector || position !in modelProfiles.indices) return
                selectedModelProfileIndex = position
                ModelConfigRepository.setActiveProfileId(this@MainActivity, modelProfiles[position].id)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        refreshModelConfigSelector()
    }

    private fun refreshModelConfigSelector() {
        modelProfiles = ModelConfigRepository.loadProfiles(this)
        val activeId = ModelConfigRepository.getActiveProfile(this).id
        selectedModelProfileIndex = modelProfiles.indexOfFirst { it.id == activeId }.takeIf { it >= 0 } ?: 0
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            modelProfiles.map { it.displayName() }
        ).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

        bindingModelSelector = true
        binding.spinnerMainModelConfig.adapter = adapter
        binding.spinnerMainModelConfig.setSelection(selectedModelProfileIndex, false)
        bindingModelSelector = false
    }

    private fun setupButtons() {
        binding.btnEnableAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnStart.setOnClickListener {
            val task = binding.etTaskInput.text?.toString()?.trim()
            if (task.isNullOrEmpty()) {
                binding.etTaskInput.error = "请输入任务描述"
                return@setOnClickListener
            }
            when (AccessibilityUtils.getServiceState(this)) {
                AccessibilityUtils.ServiceState.READY -> { /* ok */ }
                AccessibilityUtils.ServiceState.ENABLED_NOT_CONNECTED -> {
                    appendLog("[错误] 无障碍已在系统设置中开启，但服务未连接，请关闭后重新开启")
                    return@setOnClickListener
                }
                AccessibilityUtils.ServiceState.STALE_INSTANCE -> {
                    appendLog("[错误] 无障碍服务状态异常，请在系统设置中关闭后重新开启")
                    return@setOnClickListener
                }
                AccessibilityUtils.ServiceState.DISABLED -> {
                    appendLog("[错误] 请先开启无障碍服务")
                    return@setOnClickListener
                }
            }

            val profile = modelProfiles.getOrNull(selectedModelProfileIndex)
                ?: ModelConfigRepository.getActiveProfile(this)
            ModelConfigRepository.setActiveProfileId(this, profile.id)
            ModelConfigRepository.syncLegacyPreferences(this, profile)
            val serverUrl = profile.serverUrl
            val modelName = profile.modelName
            val homeOverlayMode = prefs.getBoolean(PREF_HOME_OVERLAY_MODE, false)
            val splitTaskMode = prefs.getBoolean(PREF_SPLIT_TASK_MODE, true)
            val baselineExperimentMode = prefs.getBoolean(PREF_BASELINE_EXPERIMENT_MODE, false)

            binding.tvLog.text = ""
            appendLog("[配置] ${profile.name}: $modelName @ $serverUrl")
            appendLog("[路线] ${profile.routeLabel}")
            if (baselineExperimentMode) {
                appendLog("[基线] 实验模式已开启：将跳过隐私脱敏，并保存原图用于对比")
                appendLog("[基线] 定位诊断图需关闭基线模式，并开启「保存实验对比图」")
            }
            if (StepDataStore.shouldSaveExperimentAssets(this)) {
                appendLog("[实验] 已开启对比图保存：原图/掩码/诊断图将写入步骤详情")
            }
            if (homeOverlayMode && !Settings.canDrawOverlays(this)) {
                appendLog("[错误] 悬浮执行需要「显示在其他应用上层」权限，请先授权")
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                return@setOnClickListener
            }
            AgentForegroundService.startTask(
                this,
                task,
                serverUrl,
                modelName,
                homeOverlayMode,
                splitTaskMode,
                baselineExperimentMode
            )
        }

        binding.btnStop.setOnClickListener {
            val service = AgentForegroundService.instance
            if (service != null) {
                service.stopAgent()
            } else {
                AgentForegroundService.stopTask(this)
            }
            setRunningUI(false)
        }
    }

    private fun setRunningUI(running: Boolean) {
        binding.btnStart.isEnabled = !running
        binding.btnStop.isEnabled = running
        binding.etTaskInput.isEnabled = !running
        binding.spinnerMainModelConfig.isEnabled = !running
    }

    private fun updateAccessibilityStatus() {
        val (dotColor, statusText, showEnableButton) = when (AccessibilityUtils.getServiceState(this)) {
            AccessibilityUtils.ServiceState.READY -> Triple(
                "#4CAF50",
                "无障碍服务已就绪",
                false
            )
            AccessibilityUtils.ServiceState.ENABLED_NOT_CONNECTED -> Triple(
                "#FF9800",
                "无障碍已开启但未连接，请关闭后重新开启",
                true
            )
            AccessibilityUtils.ServiceState.STALE_INSTANCE -> Triple(
                "#FF9800",
                "无障碍状态异常，请在系统设置中关闭后重新开启",
                true
            )
            AccessibilityUtils.ServiceState.DISABLED -> Triple(
                "#F44336",
                getString(R.string.accessibility_not_enabled),
                true
            )
        }
        binding.viewStatusDot.setBackgroundColor(android.graphics.Color.parseColor(dotColor))
        binding.tvAccessibilityStatus.text = statusText
        binding.btnEnableAccessibility.visibility = if (showEnableButton) View.VISIBLE else View.GONE
    }

    private fun appendLog(msg: String) {
        binding.tvLog.append("$msg\n")
        binding.scrollLog.post { binding.scrollLog.fullScroll(View.FOCUS_DOWN) }
    }

    private fun copyCurrentLog() {
        val logText = binding.tvLog.text?.toString().orEmpty()
        if (logText.isBlank()) {
            Toast.makeText(this, "暂无日志可复制", Toast.LENGTH_SHORT).show()
            return
        }

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("agent log", logText))
        Toast.makeText(this, "日志已复制", Toast.LENGTH_SHORT).show()
    }

    override fun onBackPressed() {
        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        } else {
            super.onBackPressed()
        }
    }
}
