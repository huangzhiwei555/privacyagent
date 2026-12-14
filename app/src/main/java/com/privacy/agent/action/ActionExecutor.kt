package com.privacy.agent.action

import com.privacy.agent.accessibility.PrivacyAgentAccessibilityService
import com.privacy.agent.cloud.AgentResponse

/**
 * Execution boundary for agent actions.
 *
 * The app uses [AccessibilityActionSink]; a benchmark adapter (AndroidLab /
 * AndroidWorld over ADB) can implement the same interface without touching the
 * skills or the agent loop.
 */
interface ActionSink {
    suspend fun execute(response: AgentResponse): Boolean
}

class AccessibilityActionSink(
    private val service: PrivacyAgentAccessibilityService
) : ActionSink {
    override suspend fun execute(response: AgentResponse): Boolean =
        service.executeAction(response)
}

class ActionExecutor(
    skills: List<ActionSkill> = defaultSkills()
) {
    private val registry: Map<String, ActionSkill> = skills
        .flatMap { skill -> skill.actionTypes.map { it.lowercase() to skill } }
        .toMap()

    suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        val actionType = response.actionType.lowercase()
        val skill = registry[actionType] ?: return ActionResult(
            actionType = response.actionType,
            success = false,
            message = "No skill registered for action=${response.actionType}"
        )
        return skill.execute(sink, response)
    }

    companion object {
        private fun defaultSkills(): List<ActionSkill> = listOf(
            TapSkill(),
            DoubleTapSkill(),
            LongPressSkill(),
            PrivacyInputSkill(),
            SwipeSkill(),
            BackSkill(),
            HomeSkill(),
            LaunchSkill(),
            WaitSkill()
        )
    }
}

interface ActionSkill {
    val name: String
    val actionTypes: Set<String>

    suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult
}

private abstract class SinkSkill(
    override val name: String,
    override val actionTypes: Set<String>
) : ActionSkill {
    protected suspend fun dispatch(
        sink: ActionSink,
        response: AgentResponse,
        message: String
    ): ActionResult {
        val success = sink.execute(response)
        return ActionResult(
            actionType = response.actionType,
            success = success,
            message = "$name: $message"
        )
    }

    protected fun invalid(response: AgentResponse, reason: String): ActionResult {
        return ActionResult(
            actionType = response.actionType,
            success = false,
            message = "$name: $reason"
        )
    }
}

private class TapSkill : SinkSkill(
    name = "basic_tap_skill",
    actionTypes = setOf("tap")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        response.targetCoords ?: return invalid(response, "tap requires target coordinates")
        return dispatch(sink, response, "tap by node click or gesture fallback")
    }
}

private class DoubleTapSkill : SinkSkill(
    name = "basic_double_tap_skill",
    actionTypes = setOf("double_tap")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        response.targetCoords ?: return invalid(response, "double_tap requires target coordinates")
        return dispatch(sink, response, "double tap gesture")
    }
}

private class LongPressSkill : SinkSkill(
    name = "basic_long_press_skill",
    actionTypes = setOf("long_press")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        response.targetCoords ?: return invalid(response, "long_press requires target coordinates")
        return dispatch(sink, response, "long press gesture")
    }
}

private class PrivacyInputSkill : SinkSkill(
    name = "privacy_input_skill",
    actionTypes = setOf("input")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        if (response.inputText.isNullOrBlank()) {
            return invalid(response, "input requires restored local text")
        }
        return dispatch(sink, response, "input text after local gatekeeper restore")
    }
}

private class SwipeSkill : SinkSkill(
    name = "basic_swipe_skill",
    actionTypes = setOf("swipe", "scroll")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        response.targetCoords ?: return invalid(response, "swipe requires start coordinates")
        return dispatch(
            sink,
            response.copy(actionType = "swipe"),
            "direction=${response.swipeDirection ?: "up"}"
        )
    }
}

private class BackSkill : SinkSkill(
    name = "navigation_back_skill",
    actionTypes = setOf("back")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult = dispatch(sink, response, "global back")
}

private class HomeSkill : SinkSkill(
    name = "navigation_home_skill",
    actionTypes = setOf("home")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult = dispatch(sink, response, "global home")
}

private class LaunchSkill : SinkSkill(
    name = "navigation_launch_skill",
    actionTypes = setOf("launch")
) {
    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        if (response.appName.isNullOrBlank()) {
            return invalid(response, "launch requires app name")
        }
        return dispatch(sink, response, "launch ${response.appName}")
    }
}

private class WaitSkill : ActionSkill {
    override val name: String = "wait_skill"
    override val actionTypes: Set<String> = setOf("wait")

    override suspend fun execute(
        sink: ActionSink,
        response: AgentResponse
    ): ActionResult {
        return ActionResult(
            actionType = response.actionType,
            success = true,
            message = "$name: no-op wait"
        )
    }
}
