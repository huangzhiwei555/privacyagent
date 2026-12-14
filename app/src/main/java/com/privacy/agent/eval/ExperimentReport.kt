package com.privacy.agent.eval

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ExperimentReport(
    private val summary: MetricsCollector.Summary
) {
    fun toPlainText(): String = buildString {
        appendLine("=== 任务评估报告 ===")
        appendLine("会话ID: ${summary.sessionId}")
        appendLine("任务成功: ${summary.taskSuccess}")
        appendLine("任务成功率: ${formatPercent(summary.taskSuccessRate)}")
        appendLine("总步数: ${summary.stepCount}")
        appendLine("平均步骤数: ${formatNumber(summary.averageStepCount)}")
        appendLine("总耗时: ${summary.totalMs}ms")
        appendLine("平均每步耗时: ${formatNumber(summary.averageStepMs)}ms")
        appendLine("平均OCR耗时: ${formatNumber(summary.averageOcrMs)}ms")
        appendLine("平均脱敏耗时: ${formatNumber(summary.averageRedactMs)}ms")
        appendLine("平均模型推理耗时: ${formatNumber(summary.averageModelMs)}ms")
        appendLine("平均动作执行耗时: ${formatNumber(summary.averageActionMs)}ms")
        appendLine("文本隐私命中数: ${summary.textPrivacyHitCount}")
        appendLine("图像隐私命中数: ${summary.imagePrivacyHitCount}")
        appendLine("云端原始隐私暴露数: ${summary.cloudRawPrivacyExposureCount}")
        appendLine("Token: prompt=${summary.promptTokens}, completion=${summary.completionTokens}")
    }

    fun toMarkdown(): String = buildString {
        appendLine("# 个人AI小助手 实验报告")
        appendLine()
        appendLine("- 会话ID：`${summary.sessionId}`")
        appendLine("- 任务：${summary.taskName.ifBlank { "未记录" }}")
        appendLine("- 模型：${summary.modelName.ifBlank { "未记录" }}")
        appendLine("- Provider：${summary.providerLabel.ifBlank { "未记录" }}")
        appendLine("- 开始时间：${formatTime(summary.startedAt)}")
        appendLine("- 结束时间：${formatTime(summary.endedAt)}")
        appendLine()
        appendLine("## 总体指标")
        appendLine()
        appendLine("| 指标 | 数值 |")
        appendLine("|---|---:|")
        appendLine("| 任务成功率 | ${formatPercent(summary.taskSuccessRate)} |")
        appendLine("| 平均步骤数 | ${formatNumber(summary.averageStepCount)} |")
        appendLine("| 总步骤数 | ${summary.stepCount} |")
        appendLine("| 总耗时 | ${summary.totalMs} ms |")
        appendLine("| 平均每步耗时 | ${formatNumber(summary.averageStepMs)} ms |")
        appendLine("| 平均 OCR 耗时 | ${formatNumber(summary.averageOcrMs)} ms |")
        appendLine("| 平均脱敏耗时 | ${formatNumber(summary.averageRedactMs)} ms |")
        appendLine("| 平均模型推理耗时 | ${formatNumber(summary.averageModelMs)} ms |")
        appendLine("| 平均动作执行耗时 | ${formatNumber(summary.averageActionMs)} ms |")
        appendLine("| 文本隐私命中数 | ${summary.textPrivacyHitCount} |")
        appendLine("| 图像隐私命中数 | ${summary.imagePrivacyHitCount} |")
        appendLine("| 云端原始隐私暴露数 | ${summary.cloudRawPrivacyExposureCount} |")
        appendLine()
        appendLine("## 分步指标")
        appendLine()
        appendLine("| 步骤 | 动作 | OCR/ms | 脱敏/ms | 模型/ms | 执行/ms | 文本隐私 | 图像隐私 | 云端暴露 |")
        appendLine("|---:|---|---:|---:|---:|---:|---:|---:|---:|")
        summary.steps.forEach { step ->
            appendLine(
                "| ${step.stepIndex} | ${step.action} | ${step.ocrMs} | ${step.redactMs} | " +
                    "${step.modelMs} | ${step.actionMs} | ${step.textPrivacyCount} | " +
                    "${step.imagePrivacyCount} | ${step.cloudRawPrivacyExposureCount} |"
            )
        }
    }

    private fun formatPercent(value: Double): String = "${formatNumber(value * 100)}%"

    private fun formatNumber(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun formatTime(value: Long): String {
        if (value <= 0L) return "未记录"
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(value))
    }
}
