package com.privacy.agent.privacy

/**
 * Maps form field labels to expected privacy placeholder categories for inbound validation.
 */
object FillFieldCategory {

    fun canonicalField(label: String): String {
        val normalized = label.trim()
        return when {
            normalized.contains("姓名") || normalized.contains("名字") -> "姓名"
            normalized.contains("手机号") || normalized == "手机" || normalized.contains("电话") -> "手机号"
            normalized.contains("邮箱") -> "邮箱"
            normalized.contains("身份证") -> "身份证"
            normalized.contains("地址") || normalized.contains("住址") -> "家庭地址"
            normalized.contains("联系人") -> "紧急联系人"
            else -> normalized
        }
    }

    fun expectedCategories(fieldLabel: String): Set<String> {
        return when (canonicalField(fieldLabel)) {
            "姓名" -> setOf("name")
            "手机号" -> setOf("phone")
            "邮箱" -> setOf("email")
            "身份证" -> setOf("idcard", "id_card")
            "家庭地址" -> setOf("address")
            "紧急联系人" -> setOf("name", "phone", "text", "text_block")
            else -> emptySet()
        }
    }

    fun isCategoryCompatible(fieldLabel: String, placeholderCategory: String): Boolean {
        val expected = expectedCategories(fieldLabel)
        if (expected.isEmpty()) return true
        val normalizedCategory = placeholderCategory.lowercase()
        return expected.any { it.equals(normalizedCategory, ignoreCase = true) }
    }
}
