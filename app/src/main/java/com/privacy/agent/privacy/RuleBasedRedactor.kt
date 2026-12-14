package com.privacy.agent.privacy

import android.graphics.RectF

/**
 * Rule-based privacy redactor used by the live mobile pipeline.
 *
 * It does not special-case debug screens or logs. If a text region contains a
 * regex privacy candidate, it is treated as a candidate and recorded. This
 * keeps the detector behavior faithful to real screenshots and makes false
 * positives visible during evaluation.
 */
class RuleBasedRedactor(private val kvStore: PrivacyKVStore) {

    private data class PrivacyMatch(
        val category: String,
        val range: IntRange,
        val value: String
    )

    private val patterns = mapOf(
        "phone" to Regex("""(?<!\d)1[3-9]\d{9}(?!\d)"""),
        "idcard" to Regex("""(?<!\d)\d{17}[\dXx](?!\d)"""),
        "bankcard" to Regex("""(?<!\d)\d{16,19}(?!\d)"""),
        "email" to Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
    )

    private val nameContextPattern = Regex("""(?:姓名|名字|联系人|收货人)\s*[:：]\s*([\u4e00-\u9fa5·]{2,8})""")
    private val nameSentencePattern = Regex("""(?:我叫|本人叫)\s*([\u4e00-\u9fa5·]{2,8})(?=\s*(?:，|,|。|；|;|${'$'}))""")
    private val addressContextPattern = Regex(
        """(?:详细地址|收货地址|家庭地址|地址|住址)\s*[:：]\s*([^\n\r]{4,80}?)(?=\s*(?:姓名|名字|联系人|收货人|手机|手机号|电话|邮箱|身份证|备注|${'$'}))"""
    )
    private val addressSentencePattern = Regex(
        """(?:我的家在|我家在|住在|居住在|来自)\s*([^\n\r，,。；;]{2,40})"""
    )
    private val codeContextPattern = Regex("""(?:验证码|取件码|提取码)\s*[:：]?\s*([A-Za-z0-9]{4,8})""")
    private val orderContextPattern = Regex("""(?:订单号|订单编号)\s*[:：]?\s*([A-Za-z0-9_-]{8,32})""")
    private val accountContextPattern = Regex("""(?:微信号|微信|QQ|账号|账户)\s*[:：]?\s*([A-Za-z][A-Za-z0-9_\-]{4,30})""")
    private val spacedBankCardPattern = Regex("""(?:银行卡(?:尾号)?|卡号)\s*[:：]?\s*([0-9][0-9 \-]{14,28}[0-9])""")

    fun redact(text: String, boundingBox: RectF? = null, sessionId: String? = null): Pair<String, List<MaskedRegion>> {
        val matches = collectMatches(text)
        var redacted = text
        val regions = mutableListOf<MaskedRegion>()

        val replacements = matches.map { match ->
            val placeholder = kvStore.lookupPlaceholder(match.value, match.category, sessionId)
                ?: PlaceholderFormatter.allocate(match.category)
            val region = MaskedRegion(
                originalText = match.value,
                placeholder = placeholder,
                category = match.category,
                boundingBox = subBox(boundingBox, text, match.range, placeholder)
            )
            Triple(match, placeholder, region)
        }

        replacements.asReversed().forEach { (match, placeholder, region) ->
            regions.add(region)
            kvStore.store(region, sessionId)
            redacted = redacted.replaceRange(match.range, placeholder)
        }

        return Pair(redacted, regions)
    }

    private fun collectMatches(text: String): List<PrivacyMatch> {
        val priority = listOf("idcard", "bankcard", "phone", "email")
        val selected = mutableListOf<PrivacyMatch>()
        for (category in priority) {
            patterns[category]!!.findAll(text).forEach { match ->
                if (isValidMatch(text, category, match.range) &&
                    selected.none { rangesOverlap(it.range, match.range) }) {
                    selected.add(PrivacyMatch(category, match.range, match.value))
                }
            }
        }
        collectContextMatches(text).forEach { match ->
            if (selected.none { rangesOverlap(it.range, match.range) }) {
                selected.add(match)
            }
        }
        return selected.sortedBy { it.range.first }
    }

    private fun collectContextMatches(text: String): List<PrivacyMatch> {
        val matches = mutableListOf<PrivacyMatch>()
        nameContextPattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            val value = valueGroup.value.trim()
            if (value.isNotEmpty()) {
                matches += PrivacyMatch("name", valueGroup.range, value)
            }
        }
        nameSentencePattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            val value = valueGroup.value.trim()
            if (value.isNotEmpty()) {
                matches += PrivacyMatch("name", valueGroup.range, value)
            }
        }
        addressContextPattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            val value = valueGroup.value.trim().trimEnd('，', ',', '。', ';', '；')
            if (value.length >= 4) {
                val start = valueGroup.range.first
                val end = start + value.length - 1
                matches += PrivacyMatch("address", start..end, value)
            }
        }
        addressSentencePattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            val value = valueGroup.value.trim()
            if (value.length >= 2) {
                val start = valueGroup.range.first
                val end = start + value.length - 1
                matches += PrivacyMatch("address", start..end, value)
            }
        }
        codeContextPattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            matches += PrivacyMatch("code", valueGroup.range, valueGroup.value.trim())
        }
        orderContextPattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            matches += PrivacyMatch("order", valueGroup.range, valueGroup.value.trim())
        }
        accountContextPattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            matches += PrivacyMatch("account", valueGroup.range, valueGroup.value.trim())
        }
        spacedBankCardPattern.findAll(text).forEach { match ->
            val valueGroup = match.groups[1] ?: return@forEach
            val value = valueGroup.value.trim()
            val digits = value.filter { it.isDigit() }
            if (digits.length in 16..19) {
                matches += PrivacyMatch("bankcard", valueGroup.range, value)
            }
        }
        return matches
    }

    private fun rangesOverlap(a: IntRange, b: IntRange): Boolean {
        return a.first <= b.last && b.first <= a.last
    }

    private fun isValidMatch(text: String, category: String, range: IntRange): Boolean {
        if (category != "phone") return true

        val before = text.substring(0, range.first).takeLast(12)
        val after = text.substring(range.last + 1).take(12)
        val context = before + text.substring(range) + after

        if (before.lastOrNull()?.let { isPathAdjacentChar(it) } == true) {
            return false
        }
        if (after.firstOrNull()?.let { isPathAdjacentChar(it) } == true) {
            return false
        }

        val pathLike = context.contains("/") ||
            context.contains("\\") ||
            context.contains(".so") ||
            context.contains("lib") ||
            context.contains("data", ignoreCase = true) ||
            context.contains("step_")
        if (pathLike) return false

        return true
    }

    private fun isPathAdjacentChar(ch: Char): Boolean {
        return ch in 'A'..'Z' ||
            ch in 'a'..'z' ||
            ch in '0'..'9' ||
            ch == '/' ||
            ch == '\\' ||
            ch == '_' ||
            ch == '-' ||
            ch == '.'
    }

    private fun subBox(boundingBox: RectF?, text: String, range: IntRange, placeholder: String): RectF? {
        return TextRegionLocator.locate(boundingBox, text, range, placeholder)
    }

    fun reset() = Unit
}
