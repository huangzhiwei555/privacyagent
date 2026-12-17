package com.privacy.agent.prompt

/**
 * Hard limits for the decision-model prompt.
 *
 * Every dynamic value that can grow with screen content or step count goes
 * through one of these caps, so prompt size is bounded and reproducible for
 * the same inputs. Keep this class pure Kotlin (no Android types) so unit
 * tests can exercise it on the JVM.
 *
 * Tier sizes are calibrated against Qwen2.5 token counts: the saturated
 * worst-case prompt must fit a 4k-token budget (see TOTAL_PROMPT_MAX_TOKENS_QWEN),
 * while a typical ACT prompt stays around 150 tokens.
 */
object PromptBudget {
    const val TASK_GOAL_MAX_CHARS = 160
    const val SUBTASK_LABEL_MAX_CHARS = 40

    const val OBSERVATION_MAX_LINES = 5
    const val OBSERVATION_LINE_MAX_CHARS = 120
    const val ACTION_HINTS_MAX_ITEMS = 4
    const val ACTION_HINT_MAX_CHARS = 24

    const val RECENT_STEPS_MAX = 3
    const val STEP_ACTION_MAX_CHARS = 90
    const val STEP_RESULT_MAX_CHARS = 70

    const val HISTORY_MAX_ITEMS = 4
    const val HISTORY_LINE_MAX_CHARS = 120
    const val SUBTASK_RESULT_MAX_CHARS = 100

    const val KNOWN_FACTS_MAX_ITEMS = 4
    const val KNOWN_FACT_MAX_CHARS = 150

    const val ANALYZE_TEXT_BLOCKS_MAX = 7
    const val ANALYZE_TEXT_BLOCK_MAX_CHARS = 120

    const val ELEMENT_MAX_COUNT = 16
    const val ELEMENT_TEXT_MAX_CHARS = 60
    const val AUTO_GLM_ELEMENT_MAX_COUNT = 10
    const val AUTO_GLM_ELEMENT_TEXT_MAX_CHARS = 40
    const val LOCAL_AUTO_GLM_ELEMENT_MAX_COUNT = 12
    const val LOCAL_AUTO_GLM_ELEMENT_TEXT_MAX_CHARS = 48

    const val PLACEHOLDER_MAX_ITEMS = 16
    const val KNOWN_FIELD_MAX_ITEMS = 8
    const val AUTO_GLM_KNOWN_FACT_MAX_ITEMS = 4
    const val AUTO_GLM_KNOWN_FACT_MAX_CHARS = 140
    const val OCR_MAX_ITEMS = 20
    const val OCR_TEXT_MAX_CHARS = 80

    const val ONESHOT_HINT_MAX_CHARS = 160

    /**
     * Hard cap for the whole user-message prompt. Derived from the section
     * caps above with every section saturated plus headroom; enforced as a
     * final safety net in PrivacyAgentProgram.buildPrompt().
     */
    const val TOTAL_PROMPT_MAX_CHARS = 4500

    /**
     * Exact Qwen-token ceiling paired with [TOTAL_PROMPT_MAX_CHARS], counted
     * with [QwenTokenizer] against Qwen2.5 `tokenizer.json` (cross-checked
     * with tiktoken on the same text). Worst case = 3,419 tokens (3,592
     * chars), typical = 150 tokens (306 chars); this leaves 677 tokens
     * headroom under the 4,096-token budget.
     */
    const val TOTAL_PROMPT_MAX_TOKENS_QWEN = 4096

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
