package com.privacy.agent.perception

import android.content.Context
import com.privacy.agent.accessibility.PrivacyAgentAccessibilityService
import com.privacy.agent.ocr.OCRProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ScreenObserver(
    private val context: Context,
    private val ocrProcessor: OCRProcessor = OCRProcessor()
) {
    val ocrBinaryInfo: String
        get() = ocrProcessor.binaryInfo

    val lastOcrError: String?
        get() = ocrProcessor.lastError

    fun initOcr() {
        ocrProcessor.init(context)
    }

    suspend fun observe(service: PrivacyAgentAccessibilityService): ScreenSnapshot? {
        val screenshotStartMs = System.currentTimeMillis()
        val screenshot = service.takeScreenshotWithoutOverlaysAsync() ?: return null
        val screenshotMs = System.currentTimeMillis() - screenshotStartMs

        val elements = service.getUIElements().mapIndexed { index, element ->
            ScreenElement(
                id = "e${index + 1}",
                text = element.text,
                contentDescription = element.contentDescription,
                className = element.className,
                resourceId = element.resourceId,
                bounds = element.bounds,
                isClickable = element.isClickable,
                isEditable = element.isEditable
            )
        }

        val ocrStartMs = System.currentTimeMillis()
        val ocrResults = withContext(Dispatchers.IO) {
            ocrProcessor.recognize(screenshot)
        }
        val ocrMs = System.currentTimeMillis() - ocrStartMs

        return ScreenSnapshot(
            screenshot = screenshot,
            ocrResults = ocrResults,
            elements = elements,
            packageName = service.currentPackage,
            screenshotMs = screenshotMs,
            ocrMs = ocrMs,
            ocrError = ocrProcessor.lastError
        )
    }
}
