package com.privacy.agent.cloud

import android.graphics.Bitmap

class MockProvider(
    private val response: AgentResponse = AgentResponse(
        actionType = "finish",
        reasoning = "Mock provider response.",
        isTaskComplete = true,
        rawResponse = "mock"
    )
) : ModelProvider {
    override val endpointUrl: String = "mock://local"
    override val model: String = "mock"
    override var lastDebugInput: String = ""
        private set
    override var lastDebugOutput: String = ""
        private set

    override suspend fun sendAndGetAction(
        maskBitmap: Bitmap,
        taskPrompt: String,
        apiKey: String
    ): AgentResponse {
        lastDebugInput = """{"record_type":"mock_request","prompt_length":${taskPrompt.length}}"""
        lastDebugOutput = """{"record_type":"mock_response","action":"${response.actionType}"}"""
        return response
    }
}
