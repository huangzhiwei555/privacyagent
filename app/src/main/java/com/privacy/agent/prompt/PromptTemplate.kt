package com.privacy.agent.prompt

/**
 * Frozen skeleton of the decision-model user prompt.
 *
 * The wording, section headings and ordering here are static and versioned:
 * changing them is a prompt-version bump (see [VERSION]), never a runtime
 * decision. Dynamic values go through [PromptBudget] before being inserted.
 */
object PromptTemplate {
    const val VERSION = "prompt-v2"

    const val HEADING_TASK = "任务："
    const val HEADING_SUBTASK = "当前子任务："
    const val HEADING_RULES = "执行规则："
    const val HEADING_OBSERVATION = "当前观察："
    const val HEADING_RECENT_STEPS = "最近执行："
    const val HEADING_HISTORY = "历史摘要："
    const val HEADING_KNOWN = "已知内容："
    const val HEADING_PAGE_CONTENT = "当前页内容："
    const val NONE = "无"

    val RULES_BLOCK: String = listOf(
        HEADING_RULES,
        "- 每一步只输出一个动作。",
        "- 如果最近一步 Launch 成功，且当前截图已进入目标应用，不要重复 Launch。",
        "- 如果最近一步执行失败，请换一种可行方式，例如点击当前屏幕图标、返回重试，或在无法继续时 finish 说明原因。",
        "- 不要猜测被占位符替换的隐私原文；需要输入隐私内容时只能使用占位符。"
    ).joinToString("\n")
}
