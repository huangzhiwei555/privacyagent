package com.privacy.agent.eval

import java.util.UUID

class MetricsCollector {
    data class StepMetric(
        val stepIndex: Int,
        val screenshotMs: Long = 0,
        val ocrMs: Long = 0,
        val redactMs: Long = 0,
        val maskMs: Long = 0,
        val modelMs: Long = 0,
        val actionMs: Long = 0,
        val action: String = "",
        val ocrCount: Int = 0,
        val textPrivacyCount: Int = 0,
        val imagePrivacyCount: Int = 0,
        val cloudRawPrivacyExposureCount: Int = 0,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val timestamp: Long = System.currentTimeMillis()
    ) {
        val totalStageMs: Long
            get() = screenshotMs + ocrMs + redactMs + maskMs + modelMs + actionMs
    }

    data class Summary(
        val sessionId: String,
        val taskName: String,
        val modelName: String,
        val providerLabel: String,
        val taskSuccess: Boolean,
        val taskSuccessRate: Double,
        val stepCount: Int,
        val averageStepCount: Double,
        val totalMs: Long,
        val averageStepMs: Double,
        val averageOcrMs: Double,
        val averageRedactMs: Double,
        val averageModelMs: Double,
        val averageActionMs: Double,
        val textPrivacyHitCount: Int,
        val imagePrivacyHitCount: Int,
        val cloudRawPrivacyExposureCount: Int,
        val promptTokens: Int,
        val completionTokens: Int,
        val startedAt: Long,
        val endedAt: Long,
        val steps: List<StepMetric>
    )

    private val records = mutableListOf<StepMetric>()
    private var sessionId = newSessionId()
    private var taskName = ""
    private var modelName = ""
    private var providerLabel = ""
    private var startedAt = 0L
    private var endedAt = 0L
    private var taskSuccess = false

    fun startSession(
        taskName: String = "",
        modelName: String = "",
        providerLabel: String = ""
    ) {
        records.clear()
        sessionId = newSessionId()
        this.taskName = taskName
        this.modelName = modelName
        this.providerLabel = providerLabel
        startedAt = System.currentTimeMillis()
        endedAt = 0L
        taskSuccess = false
    }

    fun record(metric: StepMetric) {
        records.add(metric)
    }

    fun markSuccess() {
        taskSuccess = true
        endedAt = System.currentTimeMillis()
    }

    fun markFailed() {
        taskSuccess = false
        endedAt = System.currentTimeMillis()
    }

    fun snapshot(): Summary {
        val end = endedAt.takeIf { it > 0 } ?: System.currentTimeMillis()
        val totalMs = if (startedAt > 0) end - startedAt else 0L
        val stepCount = records.size
        return Summary(
            sessionId = sessionId,
            taskName = taskName,
            modelName = modelName,
            providerLabel = providerLabel,
            taskSuccess = taskSuccess,
            taskSuccessRate = if (taskSuccess) 1.0 else 0.0,
            stepCount = stepCount,
            averageStepCount = stepCount.toDouble(),
            totalMs = totalMs,
            averageStepMs = records.averageOf { it.totalStageMs },
            averageOcrMs = records.averageOf { it.ocrMs },
            averageRedactMs = records.averageOf { it.redactMs },
            averageModelMs = records.averageOf { it.modelMs },
            averageActionMs = records.averageOf { it.actionMs },
            textPrivacyHitCount = records.sumOf { it.textPrivacyCount },
            imagePrivacyHitCount = records.sumOf { it.imagePrivacyCount },
            cloudRawPrivacyExposureCount = records.sumOf { it.cloudRawPrivacyExposureCount },
            promptTokens = records.sumOf { it.promptTokens },
            completionTokens = records.sumOf { it.completionTokens },
            startedAt = startedAt,
            endedAt = end,
            steps = records.toList()
        )
    }

    fun exportCsv(): String {
        val header = listOf(
            "session_id",
            "step",
            "screenshot_ms",
            "ocr_ms",
            "redact_ms",
            "mask_ms",
            "model_ms",
            "action_ms",
            "action",
            "ocr_count",
            "text_privacy_count",
            "image_privacy_count",
            "cloud_raw_privacy_exposure_count",
            "prompt_tokens",
            "completion_tokens",
            "timestamp"
        ).joinToString(",")
        val rows = records.joinToString("\n") { r ->
            listOf(
                sessionId,
                r.stepIndex,
                r.screenshotMs,
                r.ocrMs,
                r.redactMs,
                r.maskMs,
                r.modelMs,
                r.actionMs,
                csvEscape(r.action),
                r.ocrCount,
                r.textPrivacyCount,
                r.imagePrivacyCount,
                r.cloudRawPrivacyExposureCount,
                r.promptTokens,
                r.completionTokens,
                r.timestamp
            ).joinToString(",")
        }
        return "$header\n$rows"
    }

    private fun List<StepMetric>.averageOf(selector: (StepMetric) -> Long): Double {
        if (isEmpty()) return 0.0
        return map { selector(it) }.average()
    }

    private fun csvEscape(value: String): String {
        if (value.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    private fun newSessionId(): String = UUID.randomUUID().toString()
}
