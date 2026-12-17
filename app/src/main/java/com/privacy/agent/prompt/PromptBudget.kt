package com.privacy.agent.prompt

/**
 * Hard limits for the decision-model prompt.
 *
 * Every dynamic value that can grow with screen content or step count goes
 * through one of these caps, so prompt size is bounded and reproducible for
 * the same inputs. Keep this class pure Kotlin (no Android types) so unit
 * tests can exercise it on the JVM.
 */
object PromptBudget {
    const val TASK_GOAL_MAX_CHARS = 300
    const val SUBTASK_LABEL_MAX_CHARS = 60

    const val OBSERVATION_MAX_LINES = 8
    const val OBSERVATION_LINE_MAX_CHARS = 200
    const val ACTION_HINTS_MAX_ITEMS = 6
    const val ACTION_HINT_MAX_CHARS = 40

    const val RECENT_STEPS_MAX = 3
    const val STEP_ACTION_MAX_CHARS = 160
    const val STEP_RESULT_MAX_CHARS = 120

    const val HISTORY_MAX_ITEMS = 8
    const val HISTORY_LINE_MAX_CHARS = 200
    const val SUBTASK_RESULT_MAX_CHARS = 180

    const val KNOWN_FACTS_MAX_ITEMS = 8
    const val KNOWN_FACT_MAX_CHARS = 260

    const val ANALYZE_TEXT_BLOCKS_MAX = 24
    const val ANALYZE_TEXT_BLOCK_MAX_CHARS = 220

    const val ELEMENT_MAX_COUNT = 24
    const val ELEMENT_TEXT_MAX_CHARS = 80
    const val AUTO_GLM_ELEMENT_MAX_COUNT = 14
    const val AUTO_GLM_ELEMENT_TEXT_MAX_CHARS = 48
    const val LOCAL_AUTO_GLM_ELEMENT_MAX_COUNT = 18
    const val LOCAL_AUTO_GLM_ELEMENT_TEXT_MAX_CHARS = 60

    const val PLACEHOLDER_MAX_ITEMS = 24
    const val KNOWN_FIELD_MAX_ITEMS = 12
    const val AUTO_GLM_KNOWN_FACT_MAX_ITEMS = 6
    const val AUTO_GLM_KNOWN_FACT_MAX_CHARS = 180
    const val OCR_MAX_ITEMS = 36
    const val OCR_TEXT_MAX_CHARS = 100

    const val ONESHOT_HINT_MAX_CHARS = 240

    /**
     * Hard cap for the whole user-message prompt. Derived from the section
     * caps above with every section saturated plus headroom; enforced as a
     * final safety net in PrivacyAgentProgram.buildPrompt().
     */
    const val TOTAL_PROMPT_MAX_CHARS = 13000

    /**
     * Estimated-token ceiling paired with [TOTAL_PROMPT_MAX_CHARS]. The
     * saturated worst case measured in PromptStabilityTest is 12,362 chars /
     * ~12,047 estimated tokens (2026-12-17), so this leaves a small headroom.
     */
    const val TOTAL_PROMPT_MAX_TOKENS_EST = 12500

    /**
     * Rough token estimate for prompt-budget planning (not tokenizer-exact):
     * every CJK/full-width character counts as one token, other non-space
     * characters as one quarter token. Whitespace is free.
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            when {
                ch.isWhitespace() -> Unit
                ch.code >= 0x2E80 -> cjk++
                else -> other++
            }
        }
        return cjk + (other + 3) / 4
    }

    /** Collapses newlines/whitespace to single spaces, trims, then truncates. */
    fun singleLineClip(text: String?, maxChars: Int): String {
        if (text.isNullOrEmpty() || maxChars <= 0) return ""
        val normalized = text.replace(Regex("""\s+"""), " ").trim()
        return if (normalized.length <= maxChars) normalized else normalized.take(maxChars)
    }

    /** Normalizes each non-blank line and keeps at most [maxLines] lines. */
    fun multilineClipLines(text: String?, maxLines: Int, maxCharsPerLine: Int): List<String> {
        if (text.isNullOrBlank() || maxLines <= 0) return emptyList()
        return text.lineSequence()
            .map { singleLineClip(it, maxCharsPerLine) }
            .filter { it.isNotBlank() }
            .take(maxLines)
            .toList()
    }
}
