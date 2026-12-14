package com.privacy.agent.privacy

import com.privacy.agent.cloud.AgentResponse
import com.privacy.agent.ocr.OCRResult

/**
 * Trusted local policy point for "available but invisible" privacy.
 *
 * It keeps plaintext sensitive values on-device, verifies outbound model
 * prompts, and mediates model actions before execution.
 */
class PrivacyGatekeeper {

    data class Exposure(
        val placeholder: String,
        val category: String,
        val source: String
    )

    data class OutboundDecision(
        val sanitizedText: String,
        val exposureCount: Int,
        val exposures: List<Exposure>
    ) {
        val allowed: Boolean
            get() = exposureCount == 0
    }

    data class ActionDecision(
        val responseForExecution: AgentResponse,
        val safeInputText: String?,
        val restoredInputText: String?,
        val blocked: Boolean,
        val reason: String?,
        val exposureCount: Int,
        val exposures: List<Exposure>
    )

    data class InputFieldContext(
        val fieldLabel: String,
        val expectedCategories: Set<String> = FillFieldCategory.expectedCategories(fieldLabel)
    )

    private data class DerivedCandidate(
        val label: String,
        val placeholderLabel: String,
        val value: Double,
        val unit: String,
        val kind: DerivedKind,
        val box: String
    )

    private enum class DerivedKind {
        PRICE,
        SIZE
    }

    private val sensitiveValues = linkedMapOf<String, MaskedRegion>()

    fun reset() {
        sensitiveValues.clear()
    }

    fun register(regions: List<MaskedRegion>) {
        regions.forEach { region ->
            val value = region.originalText.trim()
            if (value.length >= 2 && region.placeholder.isNotBlank()) {
                sensitiveValues[region.placeholder] = region.copy(originalText = value)
            }
        }
    }

    fun inspectAndSanitizeOutbound(
        text: String,
        extraRegions: List<MaskedRegion> = emptyList()
    ): OutboundDecision {
        val candidates = candidateRegions(extraRegions)
        var sanitized = text
        val exposures = mutableListOf<Exposure>()
        candidates
            .sortedByDescending { it.originalText.length }
            .forEach { region ->
                val original = region.originalText.trim()
                if (original.length < 2) return@forEach
                if (!PrivacyTextNormalizer.containsNormalized(sanitized, original)) return@forEach
                exposures += Exposure(
                    placeholder = region.placeholder,
                    category = region.category,
                    source = "outbound_prompt"
                )
                sanitized = replaceNormalized(sanitized, original, region.placeholder)
            }
        return OutboundDecision(
            sanitizedText = sanitized,
            exposureCount = exposures.distinctBy { it.placeholder to it.source }.size,
            exposures = exposures.distinctBy { it.placeholder to it.source }
        )
    }

    fun countOutboundExposure(
        text: String,
        extraRegions: List<MaskedRegion> = emptyList()
    ): Int {
        if (text.isBlank()) return 0
        return candidateRegions(extraRegions)
            .asSequence()
            .map { it.originalText.trim() }
            .filter { it.length >= 2 }
            .distinct()
            .count { PrivacyTextNormalizer.containsNormalized(text, it) }
    }

    fun buildAvailabilityHints(
        taskGoal: String,
        originalTaskGoal: String,
        originalOcrResults: List<OCRResult>,
        redactedOcrResults: List<OCRResult>,
        extraRegions: List<MaskedRegion> = emptyList()
    ): String {
        val intent = inferDerivedIntent("$taskGoal\n$originalTaskGoal")
            ?: return ""

        val candidates = originalOcrResults
            .mapIndexedNotNull { index, ocr ->
                val redacted = redactedOcrResults.getOrNull(index)?.text.orEmpty()
                extractCandidate(
                    originalText = ocr.text,
                    redactedText = redacted,
                    boxText = formatBox(ocr),
                    extraRegions = extraRegions
                )
            }
            .filter { it.kind == intent.kind }

        if (candidates.size < 2) return ""

        val sorted = if (intent.preferLower) {
            candidates.sortedBy { it.value }
        } else {
            candidates.sortedByDescending { it.value }
        }
        val selected = sorted.first()

        return buildString {
            appendLine("Privacy Gatekeeper 本地可用性提示（available but invisible）：")
            appendLine("- 该提示由端侧基于原始 OCR 计算，只暴露比较关系，不暴露原始数值。")
            appendLine("- 任务需要比较${if (intent.kind == DerivedKind.PRICE) "价格" else "规格/容量"}；目标=${intent.description}。")
            appendLine("- 推荐选择: ${selected.placeholderLabel}，位置=${selected.box}。")
            appendLine("- 排序(${if (intent.preferLower) "从低到高" else "从高到低"}):")
            sorted.forEachIndexed { index, candidate ->
                appendLine("  ${index + 1}. ${candidate.placeholderLabel} (${candidate.unit}_rank=${index + 1}, box=${candidate.box})")
            }
            appendLine("- 不要向云端要求或输出原始价格/容量；如需点击，点击推荐项或其附近按钮。")
        }.trim()
    }

    fun guardAction(
        response: AgentResponse,
        candidateInputText: String?,
        restoreText: (String) -> String,
        extraRegions: List<MaskedRegion> = emptyList(),
        fieldContext: InputFieldContext? = null
    ): ActionDecision {
        if (!response.actionType.equals("input", ignoreCase = true)) {
            return ActionDecision(
                responseForExecution = response,
                safeInputText = null,
                restoredInputText = null,
                blocked = false,
                reason = null,
                exposureCount = 0,
                exposures = emptyList()
            )
        }

        val originalInput = candidateInputText ?: response.inputText
        if (originalInput.isNullOrBlank()) {
            return ActionDecision(
                responseForExecution = response,
                safeInputText = originalInput,
                restoredInputText = null,
                blocked = true,
                reason = "input action has no text",
                exposureCount = 0,
                exposures = emptyList()
            )
        }

        val outbound = inspectAndSanitizeOutbound(originalInput, extraRegions)
        if (outbound.sanitizedText == originalInput && looksLikeUnmappedPii(originalInput)) {
            return ActionDecision(
                responseForExecution = response.copy(inputText = null),
                safeInputText = originalInput,
                restoredInputText = null,
                blocked = true,
                reason = "input text looks like unmapped PII",
                exposureCount = 1,
                exposures = listOf(
                    Exposure(
                        placeholder = "UNMAPPED_PII",
                        category = PiiPatternDetector.detectCategories(originalInput).firstOrNull() ?: "unknown",
                        source = "action_input"
                    )
                )
            )
        }

        val categoryMismatch = validatePlaceholderCategories(
            inputText = outbound.sanitizedText,
            fieldContext = fieldContext,
            extraRegions = extraRegions
        )
        if (categoryMismatch != null) {
            return ActionDecision(
                responseForExecution = response.copy(inputText = null),
                safeInputText = outbound.sanitizedText,
                restoredInputText = null,
                blocked = true,
                reason = categoryMismatch,
                exposureCount = 1,
                exposures = listOf(
                    Exposure(
                        placeholder = "CATEGORY_MISMATCH",
                        category = fieldContext?.fieldLabel ?: "unknown",
                        source = "action_input"
                    )
                )
            )
        }

        val restored = restoreText(outbound.sanitizedText)
        return ActionDecision(
            responseForExecution = response.copy(inputText = restored),
            safeInputText = outbound.sanitizedText,
            restoredInputText = restored,
            blocked = false,
            reason = if (outbound.exposureCount > 0) "raw input rewritten to placeholder before restore" else null,
            exposureCount = outbound.exposureCount,
            exposures = outbound.exposures.map { it.copy(source = "action_input") }
        )
    }

    private fun candidateRegions(extraRegions: List<MaskedRegion>): List<MaskedRegion> {
        val merged = linkedMapOf<String, MaskedRegion>()
        sensitiveValues.values.forEach { merged[it.placeholder] = it }
        extraRegions.forEach { region ->
            if (region.originalText.trim().length >= 2) {
                merged[region.placeholder] = region.copy(originalText = region.originalText.trim())
            }
        }
        return merged.values.toList()
    }

    private fun looksLikeUnmappedPii(text: String): Boolean {
        val normalized = text.trim()
        if (PlaceholderFormatter.isKnownPlaceholder(normalized)) return false
        if (normalized.contains(Regex("""\u3010[^】]+】"""))) return false
        return PiiPatternDetector.containsLikelyPii(normalized)
    }

    private fun validatePlaceholderCategories(
        inputText: String,
        fieldContext: InputFieldContext?,
        extraRegions: List<MaskedRegion>
    ): String? {
        if (fieldContext == null || fieldContext.expectedCategories.isEmpty()) return null

        val placeholders = PlaceholderFormatter.PLACEHOLDER_REGEX
            .findAll(inputText)
            .map { it.value }
            .distinct()
            .toList()
        if (placeholders.isEmpty()) return null

        placeholders.forEach { placeholder ->
            val region = sensitiveValues[placeholder]
                ?: extraRegions.firstOrNull { it.placeholder.equals(placeholder, ignoreCase = true) }
            val category = region?.category ?: categoryFromPlaceholderPrefix(placeholder)
            if (!FillFieldCategory.isCategoryCompatible(fieldContext.fieldLabel, category)) {
                return "placeholder $placeholder ($category) incompatible with field ${fieldContext.fieldLabel}"
            }
        }
        return null
    }

    private fun categoryFromPlaceholderPrefix(placeholder: String): String {
        val prefix = placeholder.substringBefore('_').uppercase()
        return when (prefix) {
            "PHONE" -> "phone"
            "NAME" -> "name"
            "ADDRESS" -> "address"
            "EMAIL" -> "email"
            "ID", "ID_CARD" -> "idcard"
            "BANK", "BANK_CARD" -> "bankcard"
            "CODE" -> "code"
            "ORDER" -> "order"
            "ACCOUNT" -> "account"
            "TEXT" -> "text"
            else -> prefix.lowercase()
        }
    }

    private data class DerivedIntent(
        val kind: DerivedKind,
        val preferLower: Boolean,
        val description: String
    )

    private fun inferDerivedIntent(text: String): DerivedIntent? {
        val normalized = text.lowercase()
        val asksPrice = containsAny(normalized, listOf("便宜", "价格", "价钱", "多少钱", "低价", "更贵", "最贵", "cheaper", "price", "cost"))
        if (asksPrice) {
            val preferHigher = containsAny(normalized, listOf("更贵", "最贵", "最高价", "highest", "expensive"))
            return DerivedIntent(
                kind = DerivedKind.PRICE,
                preferLower = !preferHigher,
                description = if (preferHigher) "找更贵/最贵" else "找更便宜/最低价"
            )
        }

        val asksSize = containsAny(normalized, listOf("大杯", "小杯", "容量", "规格", "大小", "更大", "更小", "最大", "最小", "ml", "毫升", "size"))
        if (asksSize) {
            val preferLower = containsAny(normalized, listOf("小杯", "更小", "最小", "small", "smaller"))
            return DerivedIntent(
                kind = DerivedKind.SIZE,
                preferLower = preferLower,
                description = if (preferLower) "找更小规格" else "找更大规格"
            )
        }

        return null
    }

    private fun extractCandidate(
        originalText: String,
        redactedText: String,
        boxText: String,
        extraRegions: List<MaskedRegion>
    ): DerivedCandidate? {
        val price = extractPrice(originalText)
        val size = extractSize(originalText)
        val match = price ?: size ?: return null
        val kind = if (price != null) DerivedKind.PRICE else DerivedKind.SIZE
        val label = buildSafeLabel(
            originalText = originalText,
            redactedText = redactedText,
            matchedText = match.raw,
            extraRegions = extraRegions
        )
        if (label.isBlank()) return null
        return DerivedCandidate(
            label = label,
            placeholderLabel = label.take(80),
            value = match.value,
            unit = match.unit,
            kind = kind,
            box = boxText
        )
    }

    private data class NumericMatch(
        val raw: String,
        val value: Double,
        val unit: String
    )

    private fun extractPrice(text: String): NumericMatch? {
        val patterns = listOf(
            Regex("""(?:[￥¥]\s*)(\d+(?:\.\d+)?)"""),
            Regex("""(\d+(?:\.\d+)?)\s*(?:元|块|rmb|RMB)""")
        )
        return patterns
            .asSequence()
            .mapNotNull { regex ->
                regex.find(text)?.let { match ->
                    val number = match.groupValues[1].toDoubleOrNull() ?: return@let null
                    NumericMatch(raw = match.value, value = number, unit = "price")
                }
            }
            .firstOrNull()
    }

    private fun extractSize(text: String): NumericMatch? {
        val regex = Regex("""(\d+(?:\.\d+)?)\s*(ml|mL|ML|毫升|l|L|升|g|G|克|kg|KG|千克|cm|CM|厘米|寸)""")
        val match = regex.find(text) ?: return null
        val number = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].lowercase()
        val normalized = when (unit) {
            "l", "升" -> number * 1000
            "kg", "千克" -> number * 1000
            else -> number
        }
        return NumericMatch(raw = match.value, value = normalized, unit = "size")
    }

    private fun buildSafeLabel(
        originalText: String,
        redactedText: String,
        matchedText: String,
        extraRegions: List<MaskedRegion>
    ): String {
        val base = if (redactedText.isNotBlank()) redactedText else originalText
        var safe = inspectAndSanitizeOutbound(base, extraRegions).sanitizedText
        safe = safe.replace(matchedText, "")
            .replace(Regex("""[￥¥]?\s*\d+(?:\.\d+)?\s*(?:元|块|rmb|RMB|ml|mL|ML|毫升|l|L|升|g|G|克|kg|KG|千克|cm|CM|厘米|寸)?"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', ':', '：', '-', '—', ',', '，', '|')
        return safe.ifBlank { base.take(40) }
    }

    private fun formatBox(ocr: OCRResult): String {
        val box = ocr.boundingBox
        return "[${box.left.toInt()},${box.top.toInt()},${box.right.toInt()},${box.bottom.toInt()}]"
    }

    private fun containsAny(text: String, needles: List<String>): Boolean {
        return needles.any { text.contains(it.lowercase()) }
    }

    private fun replaceNormalized(text: String, original: String, placeholder: String): String {
        val normHay = PrivacyTextNormalizer.normalize(text)
        val normNeedle = PrivacyTextNormalizer.normalize(original)
        if (!normHay.contains(normNeedle)) return text

        val builder = StringBuilder()
        var i = 0
        while (i < text.length) {
            var matched = false
            for (end in text.length downTo i + 1) {
                val slice = text.substring(i, end)
                if (PrivacyTextNormalizer.normalize(slice) == normNeedle) {
                    builder.append(placeholder)
                    i = end
                    matched = true
                    break
                }
            }
            if (!matched) {
                builder.append(text[i])
                i++
            }
        }
        return builder.toString()
    }
}
