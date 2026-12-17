package com.privacy.agent.prompt

/**
 * Deterministic few-shot examples appended to the decision-model system prompts.
 *
 * Why this exists: small GUI models (e.g. GLM-Phone-9B) drift when the prompt
 * only lists a schema. Short, fixed examples anchor the output format without
 * making the prompt grow with screen content. Keep this block static: never
 * interpolate live task text, OCR text, coordinates or privacy values.
 */
object PromptFewShot {

    data class Example(
        val title: String,
        val action: String
    )

    val AUTO_GLM_EXAMPLES: List<Example> = listOf(
        Example(
            title = "点击可见按钮",
            action = """do(action="Tap", element=[520,860])"""
        ),
        Example(
            title = "向输入框填写占位符",
            action = """do(action="Type", element=[500,400], text="PHONE_1")"""
        ),
        Example(
            title = "只读分析任务",
            action = """finish(message="当前页面主要显示两项内容：姓名和手机号。")"""
        )
    )

    val JSON_EXAMPLES: List<Example> = listOf(
        Example(
            title = "Example 1 - tap a visible button",
            action = """{"action":"tap","x":512,"y":860,"reasoning":"The Submit button is visible; tap it."}"""
        ),
        Example(
            title = "Example 2 - fill an input with a provided placeholder",
            action = """{"action":"input","x":480,"y":330,"text":"PHONE_1","reasoning":"Use the provided placeholder; never invent the real value."}"""
        ),
        Example(
            title = "Example 3 - finish an analysis-only task",
            action = """{"action":"finish","message":"The page shows two fields: name and phone number.","reasoning":"The task is analysis-only."}"""
        )
    )

    fun renderAutoGlm(): String = buildString {
        appendLine("示例（只示范输出格式，不要照抄示例中的任务、坐标或文字；每次只输出一个动作）：")
        AUTO_GLM_EXAMPLES.forEach { example ->
            appendLine("示例 ${example.title}：")
            appendLine("<answer>${example.action}</answer>")
        }
    }.trimEnd()

    fun renderJson(): String = buildString {
        appendLine("Examples (format only; do not copy their task, coordinates, or text; return exactly one JSON object and no extra text):")
        JSON_EXAMPLES.forEach { example ->
            appendLine("${example.title}:")
            appendLine(example.action)
        }
    }.trimEnd()
}
