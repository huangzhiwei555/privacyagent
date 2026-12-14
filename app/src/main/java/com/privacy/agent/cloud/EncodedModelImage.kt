package com.privacy.agent.cloud

data class EncodedModelImage(
    val base64: String,
    val mimeType: String,
    val originalWidth: Int,
    val originalHeight: Int,
    val sentWidth: Int,
    val sentHeight: Int,
    val scaleX: Float,
    val scaleY: Float
)
