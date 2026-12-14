package com.privacy.agent.privacy

/**
 * Deterministic placeholder allocation aligned with thesis format: PHONE_1, NAME_2, etc.
 */
object PlaceholderFormatter {

    private val counters = mutableMapOf<String, Int>()

    /** Matches PHONE_1, ID_CARD_2, TEXT_3 and legacy 【p1】 / 【text1】 forms. */
    val PLACEHOLDER_REGEX = Regex(
        """(?<!\w)((?:PHONE|NAME|ADDRESS|EMAIL|ID_CARD|BANK_CARD|CODE|ORDER|ACCOUNT|FINANCIAL|TEXT|SENSITIVE|VISUAL|MEDICAL|P|S|C)_\d+|【(?:p|s|c|phone|email|id|bank|name|address|text|sensitive|medical|financial)\d*】)(?!\w)""",
        RegexOption.IGNORE_CASE
    )

    fun categoryPrefix(category: String): String {
        return when (category.lowercase()) {
            "phone" -> "PHONE"
            "name" -> "NAME"
            "address" -> "ADDRESS"
            "email" -> "EMAIL"
            "idcard", "id_card" -> "ID_CARD"
            "bankcard", "bank_card" -> "BANK_CARD"
            "code" -> "CODE"
            "order" -> "ORDER"
            "account" -> "ACCOUNT"
            "financial" -> "FINANCIAL"
            "text_block", "text" -> "TEXT"
            "sensitive" -> "SENSITIVE"
            "visual" -> "VISUAL"
            "medical" -> "MEDICAL"
            else -> category.uppercase().replace('-', '_').take(20)
        }
    }

    fun allocate(category: String): String {
        val prefix = categoryPrefix(category)
        val next = (counters[prefix] ?: 0) + 1
        counters[prefix] = next
        return "${prefix}_$next"
    }

    fun isTextBlockPlaceholder(placeholder: String): Boolean {
        return placeholder.matches(Regex("""(?i)^TEXT_\d+$""")) ||
            placeholder.matches(Regex("""^【text\d*】$""", RegexOption.IGNORE_CASE))
    }

    fun isKnownPlaceholder(text: String): Boolean {
        return PLACEHOLDER_REGEX.containsMatchIn(text)
    }

    fun reset() {
        counters.clear()
    }
}
