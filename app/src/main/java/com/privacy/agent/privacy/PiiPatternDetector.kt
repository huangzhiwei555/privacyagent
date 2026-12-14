package com.privacy.agent.privacy

/**
 * Shared rule-based PII detector used by inbound gatekeeper checks.
 * Keeps pattern logic aligned with [RuleBasedRedactor].
 */
object PiiPatternDetector {

    private val corePatterns = mapOf(
        "phone" to Regex("""(?<!\d)1[3-9]\d{9}(?!\d)"""),
        "idcard" to Regex("""(?<!\d)\d{17}[\dXx](?!\d)"""),
        "bankcard" to Regex("""(?<!\d)\d{16,19}(?!\d)"""),
        "email" to Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
    )

    private val plus86PhonePattern = Regex("""(?:\+?86[\s-]?)?1[3-9]\d{9}""")
    private val spacedPhonePattern = Regex("""1[3-9](?:[\s-]?\d){9}""")
    private val spacedBankCardPattern = Regex("""(?:\d[\s-]?){16,19}""")

    fun containsLikelyPii(text: String): Boolean {
        return detectCategories(text).isNotEmpty()
    }

    fun detectCategories(text: String): Set<String> {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return emptySet()
        if (PlaceholderFormatter.isKnownPlaceholder(trimmed)) return emptySet()

        val normalized = PrivacyTextNormalizer.normalize(trimmed)
        val hits = linkedSetOf<String>()

        corePatterns.forEach { (category, pattern) ->
            if (pattern.containsMatchIn(normalized)) {
                hits += category
            }
        }

        if (plus86PhonePattern.containsMatchIn(normalized) || spacedPhonePattern.containsMatchIn(normalized)) {
            hits += "phone"
        }

        val bankDigits = spacedBankCardPattern.find(normalized)?.value?.filter { it.isDigit() }
        if (bankDigits != null && bankDigits.length in 16..19) {
            hits += "bankcard"
        }

        return hits
    }
}
