package com.privacy.agent.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.privacy.agent.R
import com.privacy.agent.databinding.ActivityExperimentDataBinding
import com.privacy.agent.eval.PrivacyDetectionEvaluator
import com.privacy.agent.util.StepDataStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ExperimentDataActivity : AppCompatActivity() {

    private lateinit var binding: ActivityExperimentDataBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityExperimentDataBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarExperimentData.setNavigationOnClickListener { finish() }
        binding.tvExperimentData.text = runCatching {
            StepDataStore.load(this)
            buildExperimentText()
        }.getOrElse { error ->
            buildExperimentErrorText(error)
        }
    }

    private fun buildExperimentText(): String {
        val allSessions = StepDataStore.getSessions(this)
        val sessionId = StepDataStore.currentSessionId()
        val session = sessionId?.let { id ->
            allSessions.firstOrNull { it.sessionId == id }
        }
        val steps = StepDataStore.getSteps()
        if (session == null && steps.isEmpty() && allSessions.isEmpty()) {
            return getString(R.string.experiment_data_empty)
        }

        val summary = session?.summaryPath?.let { readJsonObject(it) }
        val privacyValues = StepDataStore.collectPrivacyValues()
        val replacements = StepDataStore.collectPlaceholderReplacements()
        val annotationFile = session?.let { findAnnotationFile(it) }
        val detectionMetrics = annotationFile
            ?.takeIf { it.exists() }
            ?.let { file ->
                runCatching {
                    PrivacyDetectionEvaluator.evaluateFromJson(steps, file.readText())
                }.getOrNull()
            }

        return buildString {
            appendLine("实验会话")
            appendLine("session_id: ${textOr(session?.sessionId, sessionId.orEmpty().ifBlank { "未知" })}")
            appendLine("状态: ${textOr(session?.status, "未知")}")
            appendLine("任务: ${textOr(session?.taskDescription, "未命名")}")
            appendLine("脱敏任务: ${textOr(session?.redactedTaskDescription, "无")}")
            appendLine("模型: ${textOr(session?.providerLabel, "未知")} / ${textOr(session?.modelName, "未知")}")
            appendLine("更新时间: ${session?.updatedAt?.let { formatTime(it) } ?: "未知"}")
            appendLine()

            appendLine("实验指标")
            appendLine("成功: ${summary?.boolText("taskSuccess") ?: fallbackSuccess(session)}")
            appendLine("步骤数: ${summary?.intText("stepCount") ?: steps.size}")
            appendLine("总耗时(ms): ${summary?.longText("totalMs") ?: steps.sumOf { it.durationMs }}")
            appendLine("平均步骤耗时(ms): ${summary?.doubleText("averageStepMs") ?: averageOf(steps) { it.durationMs }}")
            appendLine("平均OCR耗时(ms): ${summary?.doubleText("averageOcrMs") ?: "无"}")
            appendLine("平均脱敏耗时(ms): ${summary?.doubleText("averageRedactMs") ?: "无"}")
            appendLine("平均模型耗时(ms): ${summary?.doubleText("averageModelMs") ?: "无"}")
            appendLine("平均动作耗时(ms): ${summary?.doubleText("averageActionMs") ?: "无"}")
            appendLine("文本隐私命中: ${summary?.intText("textPrivacyHitCount") ?: privacyValues.size}")
            appendLine("图像隐私命中: ${summary?.intText("imagePrivacyHitCount") ?: steps.sumOf { it.imageDetections }}")
            appendLine("云端原文暴露数: ${summary?.intText("cloudRawPrivacyExposureCount") ?: steps.sumOf { it.cloudRawPrivacyExposureCount }}")
            appendLine("Prompt Tokens: ${summary?.intText("promptTokens") ?: steps.sumOf { it.promptTokens }}")
            appendLine("Completion Tokens: ${summary?.intText("completionTokens") ?: steps.sumOf { it.completionTokens }}")
            appendLine()

            appendLine("隐私检测人工标注指标")
            if (detectionMetrics == null) {
                appendLine("未计算：请基于模板填写人工标注后，将文件命名为 privacy_annotations.json。")
                session?.evaluationDirPath?.let { dir ->
                    appendLine("模板: ${File(dir, "privacy_annotations_template.json").absolutePath}")
                    appendLine("标注文件: ${File(dir, "privacy_annotations.json").absolutePath}")
                }
            } else {
                appendLine("标注步骤数: ${detectionMetrics.annotatedStepCount}")
                appendLine("人工标注区域: ${detectionMetrics.annotationCount}")
                appendLine("系统检测区域: ${detectionMetrics.detectionCount}")
                appendLine("TP/FP/FN: ${detectionMetrics.truePositive}/${detectionMetrics.falsePositive}/${detectionMetrics.falseNegative}")
                appendLine("Precision: ${formatNumber(detectionMetrics.precision)}")
                appendLine("Recall: ${formatNumber(detectionMetrics.recall)}")
                appendLine("F1: ${formatNumber(detectionMetrics.f1)}")
                appendLine("IoU阈值: ${formatNumber(detectionMetrics.iouThreshold)}")
            }
            appendLine()

            appendLine("隐私值")
            if (privacyValues.isEmpty()) {
                appendLine("无")
            } else {
                privacyValues.forEachIndexed { index, value ->
                    appendLine("${index + 1}. ${value.placeholder} (${value.category})")
                    appendLine("   value=${textOr(value.safeValue, textOr(value.originalValue, "未记录"))}")
                    value.box?.let { appendLine("   box=$it") }
                }
            }
            appendLine()

            appendLine("占位符替换")
            if (replacements.isEmpty()) {
                appendLine("无")
            } else {
                replacements.forEachIndexed { index, replacement ->
                    appendLine("${index + 1}. ${replacement.placeholder} -> ${replacement.replacementValue}")
                    appendLine("   source=${replacement.source}, category=${replacement.category}")
                    replacement.box?.let { appendLine("   box=$it") }
                }
            }
            appendLine()

            appendLine("动作记录")
            if (steps.isEmpty()) {
                appendLine("无")
            } else {
                steps.forEach { step ->
                    appendLine("${step.stepIndex}. ${formatActionSafely(step)}")
                    appendLine("   result=${step.actionExecutionResult ?: "未执行/完成"} duration=${step.durationMs}ms")
                    step.taskGoal?.let { appendLine("   task=$it") }
                    step.actionInputText?.let { appendLine("   model_input=$it") }
                    step.guardedInputText?.let { appendLine("   guarded_input=$it") }
                    step.restoredInputText?.let { appendLine("   restored_input=$it") }
                    step.blockedReason?.let { appendLine("   blocked_reason=$it") }
                    listOrEmpty(step.gatekeeperEvents).forEach { event ->
                        appendLine(
                            "   gatekeeper=${event.stage}/${event.event}, " +
                                "blocked=${event.blocked}, exposure=${event.exposureCount}" +
                                (event.reason?.let { ", reason=$it" } ?: "")
                        )
                    }
                }
            }
            appendLine()

            appendBatchSummary(allSessions)
            appendLine()

            appendLine("文件")
            session?.summaryPath?.let { appendLine("summary.json: $it") }
            session?.csvPath?.let { appendLine("steps.csv: $it") }
            session?.stepsJsonPath?.let { appendLine("steps.json: $it") }
            session?.actionsJsonPath?.let { appendLine("actions.json: $it") }
            session?.privacyValuesJsonPath?.let { appendLine("privacy_values.json: $it") }
            session?.evaluationDirPath?.let { appendLine("privacy_annotations_template.json: ${File(it, "privacy_annotations_template.json").absolutePath}") }
            session?.logsPath?.let { appendLine("logs.txt: $it") }
        }.trim()
    }

    private fun readJsonObject(path: String): JsonObject? {
        val file = File(path)
        if (!file.exists()) return null
        return runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull()
    }

    private fun findAnnotationFile(session: StepDataStore.SessionSummary): File? {
        val dir = session.evaluationDirPath?.let(::File)
            ?: session.summaryPath?.let { File(it).parentFile }
            ?: return null
        return File(dir, "privacy_annotations.json")
    }

    private data class BatchRun(
        val taskType: String,
        val success: Boolean,
        val stepCount: Int,
        val totalMs: Long,
        val averageOcrMs: Double,
        val averageRedactMs: Double,
        val averageModelMs: Double,
        val averageActionMs: Double,
        val textPrivacyHits: Int,
        val imagePrivacyHits: Int,
        val cloudExposureCount: Int
    )

    private fun StringBuilder.appendBatchSummary(
        sessions: List<StepDataStore.SessionSummary>
    ) {
        appendLine("批量实验汇总")
        if (sessions.isEmpty()) {
            appendLine("暂无历史会话。")
            return
        }

        val runs = sessions.map { session ->
            val summary = session.summaryPath?.let { readJsonObject(it) }
            BatchRun(
                taskType = inferTaskType(
                    textOr(session.taskDescription, "") + " " + textOr(session.redactedTaskDescription, "")
                ),
                success = summary?.boolValue("taskSuccess") ?: (session.status == "COMPLETED"),
                stepCount = summary?.intValue("stepCount") ?: session.stepCount,
                totalMs = summary?.longValue("totalMs") ?: 0L,
                averageOcrMs = summary?.doubleValue("averageOcrMs") ?: 0.0,
                averageRedactMs = summary?.doubleValue("averageRedactMs") ?: 0.0,
                averageModelMs = summary?.doubleValue("averageModelMs") ?: 0.0,
                averageActionMs = summary?.doubleValue("averageActionMs") ?: 0.0,
                textPrivacyHits = summary?.intValue("textPrivacyHitCount") ?: session.privacyValueCount,
                imagePrivacyHits = summary?.intValue("imagePrivacyHitCount") ?: 0,
                cloudExposureCount = summary?.intValue("cloudRawPrivacyExposureCount") ?: 0
            )
        }

        val orderedTypes = listOf("T1 界面分析", "T2 表单填写", "T3 任务导航", "T4 综合任务", "未分类")
        appendLine("类型\t次数\t成功\t成功率\t平均步数\t平均总耗时/ms\tOCR/ms\t脱敏/ms\t模型/ms\t动作/ms\t文本隐私\t图像隐私\t云端暴露")
        orderedTypes.forEach { type ->
            val group = runs.filter { it.taskType == type }
            if (group.isEmpty()) return@forEach
            appendLine(
                listOf(
                    type,
                    group.size.toString(),
                    group.count { it.success }.toString(),
                    formatPercent(group.count { it.success }.toDouble() / group.size.coerceAtLeast(1)),
                    formatNumber(group.map { it.stepCount }.average()),
                    formatNumber(group.map { it.totalMs }.average()),
                    formatNumber(group.map { it.averageOcrMs }.average()),
                    formatNumber(group.map { it.averageRedactMs }.average()),
                    formatNumber(group.map { it.averageModelMs }.average()),
                    formatNumber(group.map { it.averageActionMs }.average()),
                    group.sumOf { it.textPrivacyHits }.toString(),
                    group.sumOf { it.imagePrivacyHits }.toString(),
                    group.sumOf { it.cloudExposureCount }.toString()
                ).joinToString("\t")
            )
        }
        appendLine("说明: Precision/Recall/F1 需要人工标注隐私区域后计算；当前表格提供系统自动运行指标和云端原文暴露计数。")
    }

    private fun inferTaskType(text: String): String {
        val normalized = text.lowercase()
        return when {
            containsAny(normalized, listOf("点奶茶", "奶茶", "规格", "数量", "综合任务")) -> "T4 综合任务"
            containsAny(normalized, listOf("填写", "填入", "输入", "表单", "保存草稿", "提交表单")) -> "T2 表单填写"
            containsAny(normalized, listOf("点击", "进入", "导航", "跳转", "切换", "打开")) -> "T3 任务导航"
            containsAny(normalized, listOf("分析", "摘要", "总结", "识别当前", "页面内容", "界面内容")) -> "T1 界面分析"
            else -> "未分类"
        }
    }

    private fun containsAny(text: String, needles: List<String>): Boolean {
        return needles.any { text.contains(it.lowercase()) }
    }

    private fun textOr(value: String?, fallback: String): String {
        return value?.takeIf { it.isNotBlank() } ?: fallback
    }

    private fun <T> listOrEmpty(value: List<T>?): List<T> {
        return value ?: emptyList()
    }

    private fun formatActionSafely(step: StepDataStore.StepData): String {
        return runCatching { StepDataStore.formatAction(step) }.getOrElse { "Unknown" }
    }

    private fun JsonObject.intText(name: String): String? = intValue(name)?.toString()

    private fun JsonObject.longText(name: String): String? = longValue(name)?.toString()

    private fun JsonObject.intValue(name: String): Int? {
        val value = get(name)?.takeIf { !it.isJsonNull } ?: return null
        return runCatching { value.asInt }.getOrNull()
    }

    private fun JsonObject.longValue(name: String): Long? {
        val value = get(name)?.takeIf { !it.isJsonNull } ?: return null
        return runCatching { value.asLong }.getOrNull()
    }

    private fun JsonObject.doubleValue(name: String): Double? {
        val value = get(name)?.takeIf { !it.isJsonNull } ?: return null
        return runCatching { value.asDouble }.getOrNull()
    }

    private fun JsonObject.boolValue(name: String): Boolean? {
        val value = get(name)?.takeIf { !it.isJsonNull } ?: return null
        return runCatching { value.asBoolean }.getOrNull()
    }

    private fun JsonObject.doubleText(name: String): String? {
        val value = doubleValue(name) ?: return null
        return formatNumber(value)
    }

    private fun JsonObject.boolText(name: String): String? = boolValue(name)?.let {
        if (it) "是" else "否"
    }

    private fun buildExperimentErrorText(error: Throwable): String {
        return buildString {
            appendLine("实验数据加载失败，但应用已阻止闪退。")
            appendLine()
            appendLine("原因: ${error.javaClass.simpleName}: ${error.message ?: "unknown"}")
            appendLine()
            appendLine("通常是旧版实验文件里的 JSON 字段类型不一致，或标注文件被手动改坏。")
            appendLine("可以先删除异常会话，或者重新执行一次任务生成新的实验数据。")
        }
    }

    private fun fallbackSuccess(session: StepDataStore.SessionSummary?): String {
        return when (session?.status) {
            "COMPLETED" -> "是"
            "ERROR" -> "否"
            else -> "未知"
        }
    }

    private fun averageOf(
        steps: List<StepDataStore.StepData>,
        selector: (StepDataStore.StepData) -> Long
    ): String {
        if (steps.isEmpty()) return "0.0"
        return formatNumber(steps.map(selector).average())
    }

    private fun formatPercent(value: Double): String {
        return "${formatNumber(value * 100)}%"
    }

    private fun formatNumber(value: Double): String {
        return String.format(Locale.getDefault(), "%.1f", value)
    }

    companion object {
        private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

        private fun formatTime(timestamp: Long): String {
            return timeFormat.format(Date(timestamp))
        }
    }
}
