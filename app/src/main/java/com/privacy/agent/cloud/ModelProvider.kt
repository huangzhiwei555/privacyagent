package com.privacy.agent.cloud

import android.graphics.Bitmap

interface ModelProvider {
    val endpointUrl: String
    val model: String
    val lastDebugInput: String
    val lastDebugOutput: String

    suspend fun sendAndGetAction(
        maskBitmap: Bitmap,
        taskPrompt: String,
        apiKey: String
    ): AgentResponse
}
