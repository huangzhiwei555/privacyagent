package com.privacy.agent.eval

class EvaluationHelper {
    data class StepRecord(
        val stepIndex: Int,
        val screenshotMs: Long = 0,
        val ocrMs: Long = 0,
        val redactMs: Long = 0,
        val maskMs: Long = 0,
        val cloudApiMs: Long = 0,
        val executeMs: Long = 0,
        val action: String = "",
        val ocrCount: Int = 0,
        val redactedCount: Int = 0,
        val imagePrivacyCount: Int = 0,
        val cloudRawPrivacyExposureCount: Int = 0,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val timestamp: Long = System.currentTimeMillis()
    )

    private val collector = MetricsCollector()

    fun startTask(
        taskName: String = "",
        modelName: String = "",
        providerLabel: String = ""
    ) {
        collector.startSession(taskName, modelName, providerLabel)
    }

    fun logStep(record: StepRecord) {
        collector.record(
            MetricsCollector.StepMetric(
                stepIndex = record.stepIndex,
                screenshotMs = record.screenshotMs,
                ocrMs = record.ocrMs,
                redactMs = record.redactMs,
                maskMs = record.maskMs,
                modelMs = record.cloudApiMs,
                actionMs = record.executeMs,
                action = record.action,
                ocrCount = record.ocrCount,
                textPrivacyCount = record.redactedCount,
                imagePrivacyCount = record.imagePrivacyCount,
                cloudRawPrivacyExposureCount = record.cloudRawPrivacyExposureCount,
                promptTokens = record.promptTokens,
                completionTokens = record.completionTokens,
                timestamp = record.timestamp
            )
        )
    }

    fun markSuccess() {
        collector.markSuccess()
    }

    fun markFailed() {
        collector.markFailed()
    }

    fun snapshot(): MetricsCollector.Summary = collector.snapshot()

    fun exportCsv(): String = collector.exportCsv()

    fun reportMarkdown(): String = ExperimentReport(snapshot()).toMarkdown()

    fun summary(): String = ExperimentReport(snapshot()).toPlainText()
}
