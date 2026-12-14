package com.privacy.agent.ocr

import android.graphics.RectF

/**
 * OCR识别结果
 * @param text 识别出的文字内容
 * @param confidence 识别置信度 0.0~1.0
 * @param boundingBox 文字在截图中的边界框
 * @param isClickable 该区域是否可点击
 * @param isEditable 该区域是否可编辑（输入框）
 * @param elementId 对应UI元素的资源ID
 */
data class OCRResult(
    val text: String,
    val confidence: Float,
    val boundingBox: RectF,
    val isClickable: Boolean = false,
    val isEditable: Boolean = false,
    val elementId: String? = null
)
