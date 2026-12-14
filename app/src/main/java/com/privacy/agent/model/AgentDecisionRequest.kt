package com.privacy.agent.model

import android.graphics.Bitmap

data class AgentDecisionRequest(
    val maskBitmap: Bitmap,
    val prompt: String,
    val apiKey: String
)
