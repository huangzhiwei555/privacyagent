package com.privacy.agent.privacy

import android.graphics.RectF

/**
 * 被脱敏的隐私区域
 * @param originalText 原始敏感文本
 * @param placeholder 替换后的占位符，如 [PHONE_1]
 * @param category 隐私类别: phone/name/address/email/idcard/bankcard
 * @param boundingBox 在截图中的位置（可能为null，如非OCR来源）
 * @param uuid 唯一标识，用于KV存储复原
 */
data class MaskedRegion(
    val originalText: String,
    val placeholder: String,
    val category: String,
    val boundingBox: RectF? = null,
    val uuid: String = java.util.UUID.randomUUID().toString()
)
