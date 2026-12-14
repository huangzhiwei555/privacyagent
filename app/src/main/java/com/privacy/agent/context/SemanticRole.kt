package com.privacy.agent.context

/**
 * 语义角色枚举 —— 用于PrivacyAwareSTP中标记隐私占位符的语义类型
 * 这是论文创新点：在AgentProg的STP结构中增加privacy_binding字段
 */
enum class SemanticRole {
    /** 人名 */
    NAME,
    /** 电话号码 */
    PHONE,
    /** 地址 */
    ADDRESS,
    /** 电子邮箱 */
    EMAIL,
    /** 身份证号 */
    ID_CARD,
    /** 银行卡号 */
    BANK_CARD,
    /** 通用敏感文本 */
    GENERIC_TEXT;

    companion object {
        /** 从隐私类别字符串映射到语义角色 */
        fun fromCategory(category: String): SemanticRole = when (category) {
            "phone" -> PHONE
            "name" -> NAME
            "address" -> ADDRESS
            "email" -> EMAIL
            "idcard" -> ID_CARD
            "bankcard" -> BANK_CARD
            else -> GENERIC_TEXT
        }
    }
}
