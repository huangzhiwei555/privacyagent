package com.privacy.agent.action

data class ActionResult(
    val actionType: String,
    val success: Boolean,
    val message: String? = null
)
