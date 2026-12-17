package com.privacy.agent.prompt

import android.graphics.RectF
import com.privacy.agent.context.PrivacyAgentProgram
import com.privacy.agent.ocr.OCRResult
import com.privacy.agent.perception.ScreenElement
import com.privacy.agent.perception.ScreenSnapshot
import com.privacy.agent.privacy.MaskedRegion
import com.privacy.agent.privacy.PrivacyProcessor

class AgentPromptBuilder(
    private val maxElementCount: Int = PromptBudget.ELEMENT_MAX_COUNT
) {
    data class PromptFrame(
        val prompt: String,
        val observation: PrivacyAgentProgram.AgentObservation,
        val stepBindings: Map<String, String>
    )

    fun build(
        step: Int,
        program: PrivacyAgentProgram,
        snapshot: ScreenSnapshot,
        privacyResult: PrivacyProcessor.PrivacyResult,
        taskBindings: Map<String, String>
    ): PromptFrame {
        val stepBindings = privacyResult.maskedRegions.associate {
            it.placeholder to it.category
        } + privacyResult.primitiveRegions.associate {
            it.placeholder to it.category
        }
        val observation = buildObservation(step, snapshot, privacyResult)
        program.observe(observation, taskBindings + stepBindings)

        return PromptFrame(
            prompt = appendScreenElementContext(
                basePrompt = program.buildPrompt(),
                snapshot = snapshot,
                redactedOcrResults = privacyResult.redactedOcrResults
            ),
            observation = observation,
            stepBindings = stepBindings
        )
    }

    private fun buildObservation(
        step: Int,
        snapshot: ScreenSnapshot,
        privacyResult: PrivacyProcessor.PrivacyResult
    ): PrivacyAgentProgram.AgentObservation {
        val screenSummary = buildString {
            appendLine("step=$step")
            appendLine("当前状态：")
            appendLine("- package=${snapshot.packageName.ifBlank { "unknown" }}")
            appendLine("- text_privacy_regions=${privacyResult.maskedRegions.size}")
            appendLine("- image_privacy_regions=${privacyResult.imageDetections.size}")
            appendLine("- ui_elements=${snapshot.elements.size}")
        }
        return PrivacyAgentProgram.AgentObservation(
            step = step,
            screenSummary = screenSummary,
            textBlocks = privacyResult.textBlockBindings,
            privacyTokens = privacyResult.primitiveRegions.associate { it.placeholder to it.category },
            actionHints = buildActionHints(snapshot.elements, privacyResult.redactedOcrResults)
        )
    }

    private fun appendScreenElementContext(
        basePrompt: String,
        snapshot: ScreenSnapshot,
        redactedOcrResults: List<OCRResult>
    ): String = buildString {
        append(basePrompt)
        appendLine()
        appendLine()
        appendLine("当前可交互元素（已脱敏；id 仅供阅读，动作必须使用 center 坐标）：")
        val elements = snapshot.elements
            .filter { it.isClickable || it.isEditable || it.displayText.isNotBlank() }
            .take(maxElementCount.coerceIn(0, PromptBudget.ELEMENT_MAX_COUNT))
        if (elements.isEmpty()) {
            appendLine("无")
            return@buildString
        }
        elements.forEach { element ->
            val role = when {
                element.isEditable -> "input"
                element.isClickable -> "button"
                else -> "text"
            }
            val redactedText = redactedTextForElement(element, redactedOcrResults)
                ?.let { PromptBudget.singleLineClip(it, PromptBudget.ELEMENT_TEXT_MAX_CHARS) }
                ?.takeIf { it.isNotBlank() }
                ?: "(text not sent)"
            appendLine(
                "- ${element.id}: role=$role, text=$redactedText, " +
                    "bounds=[${element.bounds.left},${element.bounds.top},${element.bounds.right},${element.bounds.bottom}], " +
                    "center=[${element.bounds.centerX()},${element.bounds.centerY()}]"
            )
        }
    }

    private fun redactedTextForElement(
        element: ScreenElement,
        redactedOcrResults: List<OCRResult>
    ): String? {
        val elementBox = RectF(
            element.bounds.left.toFloat(),
            element.bounds.top.toFloat(),
            element.bounds.right.toFloat(),
            element.bounds.bottom.toFloat()
        )
        return redactedOcrResults
            .asSequence()
            .map { ocr -> ocr to intersectionRatio(elementBox, ocr.boundingBox) }
            .filter { (_, ratio) -> ratio > 0.35f }
            .maxByOrNull { it.second }
            ?.first
            ?.text
            ?.takeIf { it.isNotBlank() }
    }

    private fun intersectionRatio(a: RectF, b: RectF): Float {
        val overlap = RectF()
        if (!overlap.setIntersect(a, b)) return 0f
        val overlapArea = overlap.width() * overlap.height()
        val minArea = minOf(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1f)
        return overlapArea / minArea
    }

    private fun buildActionHints(
        elements: List<ScreenElement>,
        redactedOcrResults: List<OCRResult>
    ): List<String> {
        val clickableCount = elements.count { it.isClickable }
        val editableCount = elements.count { it.isEditable }
        return buildList {
            if (clickableCount > 0) add("clickable_elements=$clickableCount")
            if (editableCount > 0) add("editable_elements=$editableCount")
            if (redactedOcrResults.isNotEmpty()) add("ocr_text_regions=${redactedOcrResults.size}")
        }
    }
}
