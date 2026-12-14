package com.privacy.agent.mask

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.privacy.agent.ocr.OCRResult
import com.privacy.agent.privacy.MaskedRegion

class MaskGenerator {

    private val fillPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.BLACK
        isAntiAlias = true
    }

    private val borderPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
    }

    private val textPaint = Paint().apply {
        color = Color.WHITE
        isAntiAlias = true
    }

    fun generate(
        screenshot: Bitmap,
        redactedOcrResults: List<OCRResult>,
        privacyRegions: List<MaskedRegion>,
        imageDetections: List<Pair<RectF, String>>,
        visualLabels: List<String> = emptyList()
    ): Bitmap {
        val result = screenshot.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)

        // 构建隐私区域的 boundingBox 集合，用于判断哪些 OCR 区域被脱敏了
        // 文本隐私区域：涂黑 + 画边框 + 写占位符文字
        privacyRegions.forEach { region ->
            region.boundingBox?.let { rawBox ->
                val box = sanitizeTextBox(rawBox) ?: return@forEach
                // 涂黑
                canvas.drawRect(box, fillPaint)

                // 找到对应的 OCR 结果，获取交互属性
                val matchingOcr = redactedOcrResults.find { ocr ->
                    val overlap = RectF()
                    overlap.setIntersect(ocr.boundingBox, box)
                    !overlap.isEmpty
                }

                // 画边框，颜色表示元素类型
                borderPaint.color = when {
                    matchingOcr?.isEditable == true -> Color.CYAN
                    matchingOcr?.isClickable == true -> Color.WHITE
                    else -> Color.GRAY
                }
                canvas.drawRect(box, borderPaint)

                // 写占位符
                if (region.placeholder.isNotBlank()) {
                    drawFittedText(canvas, region.placeholder, box, Color.WHITE)
                }
            }
        }

        // 图像隐私（YOLO检测）：processedScreenshot 已预涂黑，此处加边框与 VISUAL_N 标签
        imageDetections.forEachIndexed { index, (box, label) ->
            val displayLabel = visualLabels.getOrNull(index) ?: label
            canvas.drawRect(box, fillPaint)
            borderPaint.color = Color.RED
            canvas.drawRect(box, borderPaint)
            drawFittedText(canvas, displayLabel, box, Color.YELLOW)
        }

        return result
    }

    private fun sanitizeTextBox(box: RectF): RectF? {
        if (box.width() <= 0f || box.height() <= 0f) return null
        if (box.height() > box.width() * 8f && box.width() < 120f) return null
        return box
    }

    private fun drawFittedText(canvas: Canvas, text: String, box: RectF, color: Int) {
        val displayText = if (text.length > 30) text.take(28) + ".." else text
        val boxW = box.width()
        val boxH = box.height()
        if (boxW < 10 || boxH < 10) return

        var fontSize = (boxH * 0.6f).coerceIn(16f, 56f)
        textPaint.textSize = fontSize
        var textW = textPaint.measureText(displayText)
        if (textW > boxW - 4) {
            fontSize *= (boxW - 4) / textW
            fontSize = fontSize.coerceAtLeast(10f)
            textPaint.textSize = fontSize
            textW = textPaint.measureText(displayText)
        }

        textPaint.color = color
        val x = box.left + (boxW - textW) / 2f
        val metrics = textPaint.fontMetrics
        val textH = metrics.descent - metrics.ascent
        val y = box.top + (boxH - textH) / 2f - metrics.ascent
        canvas.drawText(displayText, x, y, textPaint)
    }
}
