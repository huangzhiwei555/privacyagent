package com.privacy.agent.mask

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.privacy.agent.ocr.OCRResult
import com.privacy.agent.privacy.HaSYoloDetector
import com.privacy.agent.privacy.MaskedRegion

class DebugOverlayGenerator {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        style = Paint.Style.FILL
    }

    fun generate(
        screenshot: Bitmap,
        ocrResults: List<OCRResult>,
        privacyRegions: List<MaskedRegion>,
        imageDetections: List<HaSYoloDetector.DetectionResult>
    ): Bitmap {
        val result = screenshot.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)

        drawLegend(canvas)

        ocrResults.forEachIndexed { index, ocr ->
            drawBox(
                canvas = canvas,
                box = ocr.boundingBox,
                color = Color.argb(220, 0, 170, 255),
                label = "OCR${index + 1}: ${ocr.text.take(18).ifBlank { "(empty)" }}"
            )
        }

        privacyRegions.forEachIndexed { index, region ->
            region.boundingBox?.let { box ->
                drawBox(
                    canvas = canvas,
                    box = box,
                    color = Color.argb(240, 255, 0, 0),
                    label = "P${index + 1} ${region.placeholder} (${region.category})"
                )
            }
        }

        imageDetections.forEachIndexed { index, detection ->
            drawBox(
                canvas = canvas,
                box = detection.box,
                color = Color.argb(240, 255, 190, 0),
                label = "IMG${index + 1}: ${detection.className}"
            )
        }

        return result
    }

    private fun drawLegend(canvas: Canvas) {
        val lines = listOf(
            Color.rgb(0, 170, 255) to "blue=OCR/text source",
            Color.RED to "red=final privacy mask",
            Color.rgb(255, 190, 0) to "yellow=image privacy"
        )
        var y = 36f
        lines.forEach { (color, text) ->
            fill.color = Color.argb(180, 0, 0, 0)
            canvas.drawRect(8f, y - 28f, 430f, y + 8f, fill)
            fill.color = color
            canvas.drawRect(16f, y - 20f, 44f, y, fill)
            labelPaint.textSize = 24f
            canvas.drawText(text, 54f, y, labelPaint)
            y += 38f
        }
    }

    private fun drawBox(canvas: Canvas, box: RectF, color: Int, label: String) {
        stroke.color = color
        canvas.drawRect(box, stroke)

        val text = label.replace('\n', ' ').replace('\r', ' ')
        labelPaint.textSize = 24f
        val labelWidth = labelPaint.measureText(text).coerceAtMost(760f)
        val labelTop = (box.top - 32f).coerceAtLeast(0f)
        fill.color = Color.argb(190, 0, 0, 0)
        canvas.drawRect(box.left, labelTop, box.left + labelWidth + 16f, labelTop + 30f, fill)
        labelPaint.color = Color.WHITE
        canvas.drawText(text.take(48), box.left + 6f, labelTop + 23f, labelPaint)
    }
}
