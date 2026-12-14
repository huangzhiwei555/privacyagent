package com.privacy.agent.context

/**
 * Privacy-aware structured task program.
 *
 * The cloud prompt may contain placeholder semantics, but never local plaintext
 * values. Plaintext restore stays in PrivacyKVStore on the phone.
 */
class PrivacyAwareSTP {

    data class STPEntry(
        val role: SemanticRole,
        val content: String,
        val privacyBinding: Map<String, String>? = null,
        val timestamp: Long = System.currentTimeMillis()
    )

    private var taskGoal: String = ""
    private val history = mutableListOf<STPEntry>()
    private val globalVars = mutableMapOf<String, String>()
    private val privacyBindings = mutableMapOf<String, SemanticRole>()
    private val maxHistory = 10

    fun initTask(goal: String, bindings: Map<String, String>? = null) {
        taskGoal = goal
        history.clear()
        globalVars.clear()
        privacyBindings.clear()
        bindings?.forEach { (placeholder, category) ->
            privacyBindings[placeholder] = SemanticRole.fromCategory(category)
        }
        history.add(STPEntry(SemanticRole.GENERIC_TEXT, goal))
    }

    fun updateStep(
        stepDescription: String,
        bindings: Map<String, String>? = null
    ) {
        bindings?.forEach { (placeholder, category) ->
            privacyBindings[placeholder] = SemanticRole.fromCategory(category)
        }

        history.add(
            STPEntry(
                role = SemanticRole.GENERIC_TEXT,
                content = stepDescription,
                privacyBinding = bindings
            )
        )

        if (history.size > maxHistory) {
            compressHistory()
        }
    }

    fun setVariable(key: String, value: String) {
        globalVars[key] = value
    }

    private fun compressHistory() {
        if (history.size <= maxHistory / 2) return

        val keepCount = maxHistory / 2
        val oldEntries = history.take(history.size - keepCount)
        val summary = oldEntries.joinToString("; ") { it.content.take(50) }

        val recentEntries = history.takeLast(keepCount)
        history.clear()
        history.add(STPEntry(SemanticRole.GENERIC_TEXT, "[history_summary] $summary"))
        history.addAll(recentEntries)
    }

    fun buildPrompt(): String = buildString {
        appendLine("## Task goal")
        appendLine(taskGoal)

        if (privacyBindings.isNotEmpty()) {
            appendLine()
            appendLine("## Privacy placeholders")
            appendLine("Placeholders are redacted local-only values. Reason from their semantic type only; do not claim to know the original value.")
            privacyBindings.forEach { (placeholder, role) ->
                appendLine("- $placeholder: type=${role.name}")
            }
        }

        if (globalVars.isNotEmpty()) {
            appendLine()
            appendLine("## Context variables")
            globalVars.forEach { (k, v) -> appendLine("- $k = $v") }
        }

        if (history.size > 1) {
            appendLine()
            appendLine("## Step history")
            history.forEachIndexed { i, entry ->
                appendLine("${i + 1}. ${entry.content}")
            }
        }
    }

    fun getPrivacyBindings(): Map<String, SemanticRole> = privacyBindings.toMap()

    fun stepCount(): Int = history.size
}
