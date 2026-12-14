package com.privacy.agent.privacy

import android.content.Context
import android.graphics.Bitmap
import com.privacy.agent.mask.DebugOverlayGenerator
import com.privacy.agent.mask.MaskGenerator
import com.privacy.agent.perception.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PrivacyPipeline(
    context: Context,
    private val processor: PrivacyProcessor = PrivacyProcessor(context),
    private val maskGenerator: MaskGenerator = MaskGenerator(),
    private val debugOverlayGenerator: DebugOverlayGenerator = DebugOverlayGenerator()
) {
    var baselineMode: Boolean = false

    data class Frame(
        val privacyResult: PrivacyProcessor.PrivacyResult,
        val maskBitmap: Bitmap,
        val debugBitmap: Bitmap,
        val redactMs: Long,
        val maskMs: Long
    )

    fun initModels(
        onProgress: ((String) -> Unit)? = null,
        shouldAbort: () -> Boolean = { false }
    ) {
        processor.initModels(onProgress, shouldAbort)
    }

    suspend fun process(snapshot: ScreenSnapshot, step: Int? = null): Frame {
        if (baselineMode) {
            return processBaseline(snapshot)
        }
        val redactStartMs = System.currentTimeMillis()
        val privacyResult = withContext(Dispatchers.Default) {
            processor.process(snapshot.ocrResults, snapshot.screenshot, step)
        }
        val redactMs = System.currentTimeMillis() - redactStartMs

        val maskStartMs = System.currentTimeMillis()
        val imageDetectionPairs = privacyResult.imageDetections.map { it.box to it.className }
        val visualLabels = privacyResult.visualRegions.map { it.placeholder }
        val maskBitmap = withContext(Dispatchers.Default) {
            maskGenerator.generate(
                privacyResult.processedScreenshot,
                privacyResult.redactedOcrResults,
                privacyResult.maskedRegions,
                imageDetectionPairs,
                visualLabels
            )
        }
        val debugBitmap = withContext(Dispatchers.Default) {
            debugOverlayGenerator.generate(
                privacyResult.processedScreenshot,
                privacyResult.redactedOcrResults,
                privacyResult.maskedRegions,
                privacyResult.imageDetections
            )
        }
        val maskMs = System.currentTimeMillis() - maskStartMs

        return Frame(
            privacyResult = privacyResult,
            maskBitmap = maskBitmap,
            debugBitmap = debugBitmap,
            redactMs = redactMs,
            maskMs = maskMs
        )
    }

    fun newSession() {
        processor.newSession()
    }

    fun restoreText(text: String): String = processor.restoreText(text)

    fun redactTaskText(text: String): Pair<String, List<MaskedRegion>> {
        if (baselineMode) return text to emptyList()
        return processor.redactTaskText(text)
    }

    private suspend fun processBaseline(snapshot: ScreenSnapshot): Frame {
        val screenshot = snapshot.screenshot
        val privacyResult = PrivacyProcessor.PrivacyResult(
            redactedOcrResults = snapshot.ocrResults,
            maskedRegions = emptyList(),
            processedScreenshot = screenshot,
            privacyBoundingBoxes = emptyList(),
            textModelStatus = "baseline_skip",
            imageModelStatus = "baseline_skip",
            fallbackReason = "baseline_experiment_mode"
        )
        return Frame(
            privacyResult = privacyResult,
            maskBitmap = screenshot.copy(screenshot.config ?: Bitmap.Config.ARGB_8888, false),
            debugBitmap = screenshot.copy(screenshot.config ?: Bitmap.Config.ARGB_8888, false),
            redactMs = 0L,
            maskMs = 0L
        )
    }

    fun getModelStatus(): String = if (baselineMode) {
        "基线实验模式：跳过隐私脱敏"
    } else {
        processor.getModelStatus()
    }

    fun clearSession() {
        processor.clearSession()
    }

    fun close() {
        processor.close()
    }
}
