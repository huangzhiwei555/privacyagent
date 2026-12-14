package com.privacy.agent.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.privacy.agent.databinding.ActivityPrivacyBinding
import com.privacy.agent.util.StepDataStore

class PrivacyActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPrivacyBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPrivacyBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarPrivacy.setNavigationOnClickListener { finish() }
        StepDataStore.load(this)
        binding.tvPrivacyContent.text = buildPrivacyContent()
    }

    private fun buildPrivacyContent(): String {
        val steps = StepDataStore.getSteps()
        if (steps.isEmpty()) {
            return "暂无隐私处理记录。执行任务后，这里会展示掩码图变量、隐私变量名和变量值。"
        }

        return buildString {
            appendLine("隐私处理变量汇总")
            appendLine()
            steps.forEach { step ->
                appendLine("第 ${step.stepIndex} 步")
                appendLine("掩码图: ${step.maskPath ?: "无"}")
                appendLine("隐私命中: 文本${step.redactedCount}个, 图像${step.imageDetections}个")

                val assignments = parsePrivacyAssignments(step.redactionReport)
                if (assignments.isEmpty()) {
                    appendLine("本步无隐私变量。")
                    appendLine()
                    return@forEach
                }

                if (assignments.visualMaskVariables.isNotEmpty()) {
                    appendLine()
                    appendLine("掩码图变量")
                    assignments.visualMaskVariables.forEach { variable ->
                        appendLine("- ${variable.placeholder}: ${variable.assignedText.ifBlank { "未绑定文本" }}")
                        variable.box?.let { appendLine("  box=$it") }
                    }
                }

                if (assignments.privacyVariables.isNotEmpty()) {
                    appendLine()
                    appendLine("隐私变量名及变量值")
                    assignments.privacyVariables.forEach { variable ->
                        appendLine("- 变量名: ${variable.placeholder} (${variable.category})")
                        appendLine("  占位符: ${variable.placeholder}")
                        variable.box?.let { appendLine("  box=$it") }
                    }
                }

                appendLine()
            }
        }.trim()
    }

    private fun parsePrivacyAssignments(report: String?): PrivacyAssignments {
        if (report.isNullOrBlank()) return PrivacyAssignments()
        val json = extractJsonBlock(report, "隐私文本赋值-输出") ?: return PrivacyAssignments()
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
            ?: return PrivacyAssignments()

        val textBlocks = root.getAsJsonArray("text_block_assignments")
            ?.mapNotNull { item ->
                val obj = item.asJsonObjectOrNull() ?: return@mapNotNull null
                val placeholder = obj.stringOrEmpty("placeholder")
                if (placeholder.isBlank()) return@mapNotNull null
                placeholder to obj.stringOrEmpty("assigned_text")
            }
            ?.toMap()
            .orEmpty()

        val visualMaskVariables = root.getAsJsonArray("visual_mask_blocks")
            ?.mapNotNull { item ->
                val obj = item.asJsonObjectOrNull() ?: return@mapNotNull null
                val placeholder = obj.stringOrEmpty("placeholder")
                if (placeholder.isBlank()) return@mapNotNull null
                VisualMaskVariable(
                    placeholder = placeholder,
                    assignedText = textBlocks[placeholder].orEmpty(),
                    box = obj.boxText()
                )
            }
            .orEmpty()

        val privacyVariables = root.getAsJsonArray("primitive_assignments")
            ?.mapNotNull { item ->
                val obj = item.asJsonObjectOrNull() ?: return@mapNotNull null
                val placeholder = obj.stringOrEmpty("placeholder")
                if (placeholder.isBlank()) return@mapNotNull null
                PrivacyVariable(
                    placeholder = placeholder,
                    category = obj.stringOrEmpty("category").ifBlank { "unknown" },
                    sourceValue = obj.stringOrEmpty("source_value"),
                    box = obj.boxText()
                )
            }
            .orEmpty()

        return PrivacyAssignments(
            visualMaskVariables = visualMaskVariables,
            privacyVariables = privacyVariables
        )
    }

    private fun extractJsonBlock(text: String, title: String): String? {
        val titleMarker = "【$title】"
        val titleIndex = text.indexOf(titleMarker)
        if (titleIndex < 0) return null
        val codeStart = text.indexOf("```json", titleIndex)
        if (codeStart < 0) return null
        val contentStart = text.indexOf('\n', codeStart)?.plus(1) ?: return null
        val codeEnd = text.indexOf("```", contentStart)
        if (codeEnd < 0) return null
        return text.substring(contentStart, codeEnd).trim()
    }

    private fun JsonObject.stringOrEmpty(name: String): String {
        val value = get(name) ?: return ""
        if (value.isJsonNull) return ""
        return runCatching { value.asString }.getOrDefault("")
    }

    private fun JsonObject.boxText(): String? {
        val value = get("box") ?: return null
        if (!value.isJsonArray) return null
        val box = value.asJsonArray
        return box.joinToString(prefix = "[", postfix = "]") { item ->
            runCatching { item.asInt.toString() }.getOrDefault("?")
        }
    }

    private fun com.google.gson.JsonElement.asJsonObjectOrNull(): JsonObject? {
        return if (isJsonObject) asJsonObject else null
    }

    private data class PrivacyAssignments(
        val visualMaskVariables: List<VisualMaskVariable> = emptyList(),
        val privacyVariables: List<PrivacyVariable> = emptyList()
    ) {
        fun isEmpty(): Boolean = visualMaskVariables.isEmpty() && privacyVariables.isEmpty()
    }

    private data class VisualMaskVariable(
        val placeholder: String,
        val assignedText: String,
        val box: String?
    )

    private data class PrivacyVariable(
        val placeholder: String,
        val category: String,
        val sourceValue: String,
        val box: String?
    )
}
