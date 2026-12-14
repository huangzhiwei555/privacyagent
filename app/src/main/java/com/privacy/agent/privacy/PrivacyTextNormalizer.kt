package com.privacy.agent.privacy

/**
 * Normalizes text before privacy substring matching (thesis §4.4.1 outbound gate).
 */
object PrivacyTextNormalizer {

    private val fullWidthDigits = mapOf(
        '０' to '0', '１' to '1', '２' to '2', '３' to '3', '４' to '4',
        '５' to '5', '６' to '6', '７' to '7', '８' to '8', '９' to '9'
    )

    fun normalize(text: String): String {
        val builder = StringBuilder(text.length)
        text.forEach { ch ->
            val mapped = fullWidthDigits[ch] ?: ch
            when (mapped) {
                ' ', '\t', '\n', '\r', '-', '—', '_', '.', '·', '，', ',', '：', ':', '；', ';' -> Unit
                else -> builder.append(mapped)
            }
        }
        return builder.toString().lowercase()
    }

    fun containsNormalized(haystack: String, needle: String): Boolean {
        if (needle.isBlank()) return false
        return normalize(haystack).contains(normalize(needle))
    }
}
