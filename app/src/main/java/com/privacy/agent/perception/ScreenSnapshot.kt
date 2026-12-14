package com.privacy.agent.perception

import android.graphics.Bitmap
import com.privacy.agent.ocr.OCRResult

data class ScreenSnapshot(
    val screenshot: Bitmap,
    val ocrResults: List<OCRResult>,
    val elements: List<ScreenElement>,
    val packageName: String,
    val screenshotMs: Long,
    val ocrMs: Long,
    val ocrError: String? = null
)
