package com.privacy.agent.perception

import android.graphics.Rect

data class ScreenElement(
    val id: String,
    val text: String,
    val contentDescription: String,
    val className: String,
    val resourceId: String,
    val bounds: Rect,
    val isClickable: Boolean,
    val isEditable: Boolean
) {
    val displayText: String
        get() = text.ifBlank { contentDescription }
}
