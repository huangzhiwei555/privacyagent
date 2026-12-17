package com.privacy.agent.prompt

import android.graphics.RectF
import com.privacy.agent.context.PrivacyAgentProgram
import com.privacy.agent.cloud.ModelRequestRoute
import com.privacy.agent.model.ModelConfigProfile
import com.privacy.agent.model.ModelRequestOptions
import com.privacy.agent.ocr.OCRResult
import com.privacy.agent.perception.ScreenElement
import com.privacy.agent.perception.ScreenSnapshot
import com.privacy.agent.privacy.MaskedRegion
import com.privacy.agent.privacy.PlaceholderFormatter
import com.privacy.agent.privacy.PrivacyGatekeeper
import com.privacy.agent.privacy.PrivacyProcessor

class PrivacyContextOrchestrator(
    private val promptBuilder: AgentPromptBuilder = AgentPromptBuilder()
) {
    data class ContextBuildInput(
        val step: Int,
        val program: PrivacyAgentProgram,
        val snapshot: ScreenSnapshot,
        val privacyResult: PrivacyProcessor.PrivacyResult,
        val taskBindings: Map<String, String>,
        val taskGoal: String,
        val originalTaskGoal: String,
        val originalOcrResults: List<OCRResult>,
        val extraPrivacyRegions: List<MaskedRegion>,
        val oneShotHint: String? = null
    )

    data class ContextFrame(
        val prompt: String,
        val basePromptFrame: AgentPromptBuilder.PromptFrame,
        val adapterLabel: String,
        val availabilityHints: String
    )

    private val textAdapter = TextModelContextAdapter()
    private val visionAdapter = VisionModelContextAdapter()
    private val autoGlmAdapter = AutoGlmContextAdapter()

    fun build(
        input: ContextBuildInput,
        options: ModelRequestOptions,
        profile: ModelConfigProfile,
        gatekeeper: PrivacyGatekeeper
    ): ContextFrame {
        val route = ModelRequestRoute.resolve(
            apiProviderId = profile.apiProviderId,
            baseUrl = profile.serverUrl,
            options = options
        )
        val baseFrame = promptBuilder.build(
            step = input.step,
            program = input.program,
            snapshot = input.snapshot,
            privacyResult = input.privacyResult,
            taskBindings = input.taskBindings
        )
        val availabilityHints = gatekeeper.buildAvailabilityHints(
            taskGoal = input.taskGoal,
            originalTaskGoal = input.originalTaskGoal,
            originalOcrResults = input.originalOcrResults,
            redactedOcrResults = input.privacyResult.redactedOcrResults,
            extraRegions = input.extraPrivacyRegions
        )
        val adapter = selectAdapter(options, route)
        val basePrompt = if (route.useLocalOpenAiCompatibleFormat) {
            buildLocalAutoGlmBasePrompt(input)
        } else {
            baseFrame.prompt
        }
        val prompt = adapter.buildPrompt(basePrompt, input, availabilityHints, route)
        return ContextFrame(
            prompt = prompt,
            basePromptFrame = baseFrame,
            adapterLabel = "${adapter.label}/${route.label}",
            availabilityHints = availabilityHints
        )
    }

    private fun selectAdapter(
        options: ModelRequestOptions,
        route: ModelRequestRoute
    ): ModelContextAdapter {
        return when {
            route.protocol == ModelRequestRoute.ActionProtocol.AUTO_GLM -> autoGlmAdapter
            route.sendVisionInput -> visionAdapter
            else -> textAdapter
        }
    }
}

private fun buildLocalAutoGlmBasePrompt(
    input: PrivacyContextOrchestrator.ContextBuildInput
): String = buildString {
    appendLine("Task: ${PromptBudget.singleLineClip(input.taskGoal, PromptBudget.TASK_GOAL_MAX_CHARS)}")
    appendLine("Step: ${input.step}")
    appendLine("Package: ${input.snapshot.packageName.ifBlank { "unknown" }}")
    appendLine("UI summary: elements=${input.snapshot.elements.size}, ocr=${input.privacyResult.redactedOcrResults.size}")
    appendLine()
    appendLine("Visible UI targets:")
    val screenWidth = input.snapshot.screenshot.width.coerceAtLeast(1)
    val screenHeight = input.snapshot.screenshot.height.coerceAtLeast(1)
    input.snapshot.elements
        .asSequence()
        .filter { it.isClickable || it.isEditable || it.displayText.isNotBlank() }
        .take(PromptBudget.LOCAL_AUTO_GLM_ELEMENT_MAX_COUNT)
        .forEach { element ->
            val role = when {
                element.isEditable -> "input"
                element.isClickable -> "button"
                else -> "text"
            }
            val text = redactedTextForElement(element, input.privacyResult.redactedOcrResults)
                ?.let { PromptBudget.singleLineClip(it, PromptBudget.LOCAL_AUTO_GLM_ELEMENT_TEXT_MAX_CHARS) }
                ?.takeIf { it.isNotBlank() }
                ?: "(text not sent)"
            val targetX = (element.bounds.centerX() * 1000f / screenWidth).toInt().coerceIn(0, 1000)
            val targetY = (element.bounds.centerY() * 1000f / screenHeight).toInt().coerceIn(0, 1000)
            appendLine(
                "- ${element.id}: role=$role, text=$text, " +
                    "target=[${targetX},${targetY}], " +
                    "bounds=[${element.bounds.left},${element.bounds.top},${element.bounds.right},${element.bounds.bottom}]"
            )
        }
    appendLine()
    appendLine("Privacy placeholders:")
    (input.taskBindings + input.privacyResult.primitiveRegions.associate { it.placeholder to it.category })
        .entries
        .take(PromptBudget.PLACEHOLDER_MAX_ITEMS)
        .forEach { (placeholder, category) ->
            appendLine("- $placeholder: $category")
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

private interface ModelContextAdapter {
    val label: String

    fun buildPrompt(
        basePrompt: String,
        input: PrivacyContextOrchestrator.ContextBuildInput,
        availabilityHints: String,
        route: ModelRequestRoute
    ): String
}

private class TextModelContextAdapter : ModelContextAdapter {
    override val label: String = "text_model_context"

    override fun buildPrompt(
        basePrompt: String,
        input: PrivacyContextOrchestrator.ContextBuildInput,
        availabilityHints: String,
        route: ModelRequestRoute
    ): String = buildString {
        appendLine("Context route: text-only model.")
        appendLine("Request route: ${route.label}.")
        appendLine("The model will not receive a screenshot. Use the UI/OCR bounds below as the factual screen state.")
        appendLine()
        append(basePrompt)
        // Text-only planners still need the field -> placeholder mapping, otherwise
        // TEXT_n blocks are opaque and the model cannot decide what to type.
        appendKnownPrivacyContext(input)
        appendPrivacyPlaceholderSection(input)
        appendLine()
        appendLine()
        appendRedactedOcrSection(input.privacyResult.redactedOcrResults, maxItems = PromptBudget.OCR_MAX_ITEMS)
        appendAvailabilityHints(availabilityHints)
    }
}

private class VisionModelContextAdapter : ModelContextAdapter {
    override val label: String = "vision_model_context"

    override fun buildPrompt(
        basePrompt: String,
        input: PrivacyContextOrchestrator.ContextBuildInput,
        availabilityHints: String,
        route: ModelRequestRoute
    ): String = buildString {
        appendLine("Context route: vision model.")
        appendLine("Request route: ${route.label}.")
        appendLine("The model receives the privacy-masked screenshot. Text below is a compact locator and memory supplement.")
        appendLine()
        append(basePrompt)
        appendAvailabilityHints(availabilityHints)
    }
}

private class AutoGlmContextAdapter : ModelContextAdapter {
    override val label: String = "autoglm_context"

    override fun buildPrompt(
        basePrompt: String,
        input: PrivacyContextOrchestrator.ContextBuildInput,
        availabilityHints: String,
        route: ModelRequestRoute
    ): String = buildString {
        append("任务：")
        append(PromptBudget.singleLineClip(input.taskGoal, PromptBudget.TASK_GOAL_MAX_CHARS))
        input.oneShotHint
            ?.let { PromptBudget.singleLineClip(it, PromptBudget.ONESHOT_HINT_MAX_CHARS) }
            ?.takeIf { it.isNotBlank() }
            ?.let { hint ->
                appendLine()
                append("提示：")
                append(hint)
            }
        appendLine()
        appendLine()
        appendLine("当前可见界面摘要：")
        appendAutoGlmVisibleTargets(input)
        appendKnownPrivacyContext(input)
        appendPrivacyPlaceholderSection(input)
        appendAvailabilityHints(availabilityHints)
    }
}

private fun StringBuilder.appendAutoGlmVisibleTargets(
    input: PrivacyContextOrchestrator.ContextBuildInput
) {
    appendLine("- package=${input.snapshot.packageName.ifBlank { "unknown" }}")
    appendLine("- ui_elements=${input.snapshot.elements.size}, ocr_regions=${input.privacyResult.redactedOcrResults.size}")
    val screenWidth = input.snapshot.screenshot.width.coerceAtLeast(1)
    val screenHeight = input.snapshot.screenshot.height.coerceAtLeast(1)
    input.snapshot.elements
        .asSequence()
        .filter { it.isClickable || it.isEditable || it.displayText.isNotBlank() }
        .take(PromptBudget.AUTO_GLM_ELEMENT_MAX_COUNT)
        .forEach { element ->
            val role = when {
                element.isEditable -> "input"
                element.isClickable -> "button"
                else -> "text"
            }
            val text = redactedTextForElement(element, input.privacyResult.redactedOcrResults)
                ?.let { PromptBudget.singleLineClip(it, PromptBudget.AUTO_GLM_ELEMENT_TEXT_MAX_CHARS) }
                ?.takeIf { it.isNotBlank() }
                ?: "(text not sent)"
            val targetX = (element.bounds.centerX() * 1000f / screenWidth).toInt().coerceIn(0, 1000)
            val targetY = (element.bounds.centerY() * 1000f / screenHeight).toInt().coerceIn(0, 1000)
            appendLine(
                "- ${element.id}: role=$role, text=$text, " +
                    "target=[${targetX},${targetY}], " +
                    "bounds=[${element.bounds.left},${element.bounds.top},${element.bounds.right},${element.bounds.bottom}]"
            )
        }
}

private fun StringBuilder.appendKnownPrivacyContext(
    input: PrivacyContextOrchestrator.ContextBuildInput
) {
    val localFields = fieldsFromTextBlockBindings(input.privacyResult.textBlockBindings)
    val savedFields = input.program.getSavedFields()
        .map { (field, placeholder) -> field to normalizePlaceholder(placeholder) }
        .filter { (_, placeholder) -> !PlaceholderFormatter.isTextBlockPlaceholder(placeholder) }
    val mergedFields = linkedMapOf<String, String>()
    savedFields.forEach { (field, placeholder) -> mergedFields[field] = placeholder }
    localFields.forEach { (field, placeholder) -> mergedFields[field] = placeholder }
    val knownFacts = input.program.getKnownPrivacyFacts()
    if (mergedFields.isEmpty() && knownFacts.isEmpty()) return

    appendLine()
    appendLine()
    appendLine("已知隐私上下文：")
    mergedFields.entries
        .take(PromptBudget.KNOWN_FIELD_MAX_ITEMS)
        .forEach { (field, placeholder) ->
            appendLine("- $field=$placeholder")
        }
    if (mergedFields.isEmpty()) {
        knownFacts
            .takeLast(PromptBudget.AUTO_GLM_KNOWN_FACT_MAX_ITEMS)
            .forEach { fact ->
                appendLine("- ${PromptBudget.singleLineClip(fact, PromptBudget.AUTO_GLM_KNOWN_FACT_MAX_CHARS)}")
            }
    }
}

private fun fieldsFromTextBlockBindings(
    textBlockBindings: Map<String, String>
): List<Pair<String, String>> {
    val fields = linkedMapOf<String, String>()
    textBlockBindings.values.forEach { text ->
        val field = canonicalPrivacyField(text) ?: return@forEach
        val placeholder = PlaceholderFormatter.PLACEHOLDER_REGEX
            .find(text)
            ?.value
            ?.let(::normalizePlaceholder)
            ?: return@forEach
        if (!PlaceholderFormatter.isTextBlockPlaceholder(placeholder)) {
            fields[field] = placeholder
        }
    }
    return fields.map { it.key to it.value }
}

private fun canonicalPrivacyField(text: String): String? {
    return when {
        text.contains("姓名") || text.contains("名字") -> "姓名"
        text.contains("手机号") || text.contains("手机") || text.contains("电话") -> "手机号"
        text.contains("邮箱") || text.contains("电子邮箱") -> "邮箱"
        text.contains("身份证") -> "身份证"
        text.contains("地址") || text.contains("住址") -> "家庭地址"
        text.contains("紧急联系人") || text.contains("联系人") -> "紧急联系人"
        else -> null
    }
}

private fun normalizePlaceholder(value: String): String {
    val trimmed = value.trim()
    if (trimmed.matches(Regex("""(?i)^(?:PHONE|NAME|ADDRESS|EMAIL|ID_CARD|BANK_CARD|CODE|ORDER|ACCOUNT|FINANCIAL|TEXT|SENSITIVE|VISUAL|MEDICAL|P|S|C)_\d+$"""))) {
        return trimmed.uppercase()
    }
    val inner = trimmed
        .removePrefix("【")
        .removeSuffix("】")
        .trim()
    return "【$inner】"
}

private fun StringBuilder.appendPrivacyPlaceholderSection(
    input: PrivacyContextOrchestrator.ContextBuildInput
) {
    val placeholders = linkedMapOf<String, String>()
    placeholders.putAll(input.taskBindings)
    input.privacyResult.primitiveRegions.forEach { region ->
        placeholders[region.placeholder] = region.category
    }
    input.privacyResult.maskedRegions.forEach { region ->
        val assignedText = input.privacyResult.textBlockBindings[region.placeholder]
        placeholders[region.placeholder] = if (assignedText.isNullOrBlank()) {
            region.category
        } else {
            "${region.category}=$assignedText"
        }
    }
    input.privacyResult.visualRegions.forEach { region ->
        placeholders[region.placeholder] = region.category
    }
    input.privacyResult.imageDetections.forEachIndexed { index, detection ->
        val existing = input.privacyResult.visualRegions.getOrNull(index)?.placeholder
        placeholders[existing ?: "[${detection.className}_${index + 1}]"] = "visual:${detection.className}"
    }
    if (placeholders.isEmpty()) return
    appendLine()
    appendLine()
    appendLine("隐私占位符：")
    placeholders.entries
        .take(PromptBudget.PLACEHOLDER_MAX_ITEMS)
        .forEach { (placeholder, category) ->
            appendLine("- $placeholder: $category")
        }
}

private fun StringBuilder.appendRedactedOcrSection(
    redactedOcrResults: List<OCRResult>,
    maxItems: Int
) {
    appendLine("Redacted OCR regions:")
    if (redactedOcrResults.isEmpty()) {
        appendLine("- none")
        return
    }
    redactedOcrResults
        .filter { it.text.isNotBlank() }
        .take(maxItems.coerceIn(0, PromptBudget.OCR_MAX_ITEMS))
        .forEachIndexed { index, ocr ->
            appendLine(
                "- ocr_${index + 1}: text=${PromptBudget.singleLineClip(ocr.text, PromptBudget.OCR_TEXT_MAX_CHARS)}, " +
                    "bounds=[${ocr.boundingBox.left.toInt()},${ocr.boundingBox.top.toInt()}," +
                    "${ocr.boundingBox.right.toInt()},${ocr.boundingBox.bottom.toInt()}], " +
                    "clickable=${ocr.isClickable}, editable=${ocr.isEditable}"
            )
        }
}

private fun StringBuilder.appendAvailabilityHints(availabilityHints: String) {
    if (availabilityHints.isBlank()) return
    appendLine()
    appendLine()
    appendLine(availabilityHints)
}
