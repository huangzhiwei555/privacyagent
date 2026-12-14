package com.privacy.agent.model

import com.privacy.agent.cloud.AgentResponse

interface AgentModelProvider {
    val lastDebugInput: String
    val lastDebugOutput: String

    suspend fun decide(request: AgentDecisionRequest): AgentResponse
}
