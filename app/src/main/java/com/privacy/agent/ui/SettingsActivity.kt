package com.privacy.agent.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.privacy.agent.databinding.ActivitySettingsBinding
import com.privacy.agent.util.StepDataStore

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    private val prefs by lazy {
        getSharedPreferences("privacy_agent", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarSettings.setNavigationOnClickListener { finish() }
        bindExecutionSettings()
    }

    private fun bindExecutionSettings() {
        binding.switchFloatRun.isChecked = prefs.getBoolean(MainActivity.PREF_HOME_OVERLAY_MODE, false)
        binding.switchSplitTask.isChecked = prefs.getBoolean(MainActivity.PREF_SPLIT_TASK_MODE, true)
        binding.switchSaveExperimentAssets.isChecked =
            StepDataStore.shouldSaveExperimentAssets(this)
        binding.switchBaselineExperiment.isChecked =
            prefs.getBoolean(MainActivity.PREF_BASELINE_EXPERIMENT_MODE, false)

        binding.switchFloatRun.setOnCheckedChangeListener { _, enabled ->
            if (enabled && !Settings.canDrawOverlays(this)) {
                binding.switchFloatRun.isChecked = false
                Toast.makeText(
                    this,
                    "请先授予「显示在其他应用上层」权限",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                return@setOnCheckedChangeListener
            }
            prefs.edit().putBoolean(MainActivity.PREF_HOME_OVERLAY_MODE, enabled).apply()
            Toast.makeText(
                this,
                if (enabled) "已开启悬浮执行" else "已关闭悬浮执行",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.switchSplitTask.setOnCheckedChangeListener { _, enabled ->
            prefs.edit().putBoolean(MainActivity.PREF_SPLIT_TASK_MODE, enabled).apply()
            Toast.makeText(
                this,
                if (enabled) "已开启分任务" else "已关闭分任务",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.switchSaveExperimentAssets.setOnCheckedChangeListener { _, enabled ->
            StepDataStore.setExperimentAssetSaving(this, enabled)
            Toast.makeText(
                this,
                if (enabled) {
                    "已开启实验对比图保存（原图/掩码/诊断图）"
                } else {
                    "已关闭实验对比图保存"
                },
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.switchBaselineExperiment.setOnCheckedChangeListener { _, enabled ->
            prefs.edit().putBoolean(MainActivity.PREF_BASELINE_EXPERIMENT_MODE, enabled).apply()
            if (enabled) {
                StepDataStore.setExperimentAssetSaving(this, true)
                binding.switchSaveExperimentAssets.isChecked = true
            }
            Toast.makeText(
                this,
                if (enabled) {
                    "已开启基线实验模式（保存原图；诊断图请关闭基线后再跑隐私模式）"
                } else {
                    "已关闭基线实验模式"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
