package com.privacy.agent.context

import com.privacy.agent.privacy.PlaceholderFormatter
import com.privacy.agent.prompt.PromptBudget
import com.privacy.agent.prompt.PromptTemplate

/**
 * Privacy-aware AgentProg layer.
 *
 * This class owns the cloud-visible task context: task mode, current
 * observation, recent action history, compressed memory, and placeholder
 * semantics. It never stores plaintext privacy values.
 *
 * Prompt text is produced from the frozen [PromptTemplate] skeleton; every
 * dynamic field is clipped through [PromptBudget] so length and ordering stay
 * bounded for identical inputs.
 */
class PrivacyAgentProgram(
    private val recentStepLimit: Int = PromptBudget.RECENT_STEPS_MAX,
    private val memoryStepLimit: Int = PromptBudget.HISTORY_MAX_ITEMS
) {
    private val effectiveRecentLimit: Int
        get() = recentStepLimit.coerceIn(0, PromptBudget.RECENT_STEPS_MAX)

    private val effectiveMemoryLimit: Int
        get() = memoryStepLimit.coerceIn(0, PromptBudget.HISTORY_MAX_ITEMS)


    enum class TaskMode {
        ACT,
        ANALYZE,
        SUMMARIZE,
        MONITOR
    }

    data class AgentObservation(
        val step: Int,
        val screenSummary: String,
        val textBlocks: Map<String, String> = emptyMap(),
        val privacyTokens: Map<String, String> = emptyMap(),
        val actionHints: List<String> = emptyList()
    )

    data class AgentStepRecord(
        val step: Int,
        val observationSummary: String,
        val parsedAction: String,
        val executionResult: String,
        val modelMessage: String? = null
    )

    private var taskGoal: String = ""
    private var taskMode: TaskMode = TaskMode.ACT
    private var currentObservation: AgentObservation? = null
    private val recentSteps = mutableListOf<AgentStepRecord>()
    private val privacyBindings = linkedMapOf<String, SemanticRole>()
    private val workingMemory = mutableListOf<String>()
    private val privacyWorkingMemory = mutableListOf<String>()
    private val subTaskMemory = mutableListOf<String>()
    private var subTaskLabel: String? = null

    fun initTask(goal: String, bindings: Map<String, String>? = null) {
        taskGoal = goal
        taskMode = inferTaskMode(goal)
        subTaskLabel = null
        currentObservation = null
        recentSteps.clear()
        privacyBindings.clear()
        workingMemory.clear()
        privacyWorkingMemory.clear()
        subTaskMemory.clear()
        bindings?.forEach { (placeholder, category) ->
            privacyBindings[placeholder] = SemanticRole.fromCategory(category)
        }
    }

    fun startSubTask(
        goal: String,
        index: Int,
        total: Int,
        bindings: Map<String, String>? = null
    ) {
        taskGoal = goal
        taskMode = inferTaskMode(goal)
        subTaskLabel = "子任务 $index/$total"
        currentObservation = null
        recentSteps.clear()
        workingMemory.clear()
        bindings?.forEach { (placeholder, category) ->
            privacyBindings[placeholder] = SemanticRole.fromCategory(category)
        }
    }

    fun recordSubTaskResult(index: Int, total: Int, goal: String, success: Boolean, message: String? = null) {
        val status = if (success) "成功" else "失败"
        val summary = PromptBudget.singleLineClip(buildString {
            append("子任务 $index/$total $status: $goal")
            message
                ?.takeIf { inferTaskMode(goal) != TaskMode.ANALYZE }
                ?.let { PromptBudget.singleLineClip(it, PromptBudget.SUBTASK_RESULT_MAX_CHARS) }
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    append("；结果=$it")
                }
        }, PromptBudget.HISTORY_LINE_MAX_CHARS)
        if (subTaskMemory.contains(summary)) return
        subTaskMemory += summary
        while (subTaskMemory.size > effectiveMemoryLimit) {
            subTaskMemory.removeAt(0)
        }
    }

    fun observe(
        observation: AgentObservation,
        bindings: Map<String, String>? = null
    ) {
        currentObservation = observation
        bindings?.forEach { (placeholder, category) ->
            privacyBindings[placeholder] = SemanticRole.fromCategory(category)
        }
        observation.privacyTokens.forEach { (placeholder, category) ->
            privacyBindings[placeholder] = SemanticRole.fromCategory(category)
        }
    }

    fun recordStep(
        responseAction: String,
        executionResult: String,
        modelMessage: String? = null
    ) {
        val observation = currentObservation ?: return
        recentSteps += AgentStepRecord(
            step = observation.step,
            observationSummary = PromptBudget.singleLineClip(
                summarizeObservation(observation),
                PromptBudget.OBSERVATION_LINE_MAX_CHARS
            ),
            parsedAction = compactAction(responseAction),
            executionResult = PromptBudget.singleLineClip(
                executionResult,
                PromptBudget.STEP_RESULT_MAX_CHARS
            ),
            modelMessage = modelMessage
                ?.let { normalizeMemoryText(it) }
                ?.take(120)
                ?.takeIf { it.isNotBlank() }
        )
        if (recentSteps.size > effectiveRecentLimit) {
            val removed = recentSteps.removeAt(0)
            workingMemory += compressStep(removed)
            while (workingMemory.size > effectiveMemoryLimit) {
                workingMemory.removeAt(0)
            }
        }
    }

    fun buildPrompt(): String = buildString {
        append(PromptTemplate.HEADING_TASK)
        appendLine(PromptBudget.singleLineClip(taskGoal, PromptBudget.TASK_GOAL_MAX_CHARS))
        appendLine()

        subTaskLabel?.takeIf { it.isNotBlank() }?.let {
            append(PromptTemplate.HEADING_SUBTASK)
            appendLine(PromptBudget.singleLineClip(it, PromptBudget.SUBTASK_LABEL_MAX_CHARS))
            appendLine()
        }

        appendLine(PromptTemplate.RULES_BLOCK)
        appendLine()

        currentObservation?.let { observation ->
            appendLine(PromptTemplate.HEADING_OBSERVATION)
            PromptBudget.multilineClipLines(
                observation.screenSummary,
                PromptBudget.OBSERVATION_MAX_LINES,
                PromptBudget.OBSERVATION_LINE_MAX_CHARS
            ).forEach { appendLine("> $it") }
            val hints = observation.actionHints
                .asSequence()
                .map { PromptBudget.singleLineClip(it, PromptBudget.ACTION_HINT_MAX_CHARS) }
                .filter { it.isNotBlank() }
                .take(PromptBudget.ACTION_HINTS_MAX_ITEMS)
                .toList()
            if (hints.isNotEmpty()) {
                appendLine("> hints=${hints.joinToString(",")}")
            }
            appendLine()
        }

        if (recentSteps.isNotEmpty()) {
            appendLine(PromptTemplate.HEADING_RECENT_STEPS)
            recentSteps.takeLast(effectiveRecentLimit).forEach { step ->
                appendLine(
                    "> step=${step.step}: " +
                        "${PromptBudget.singleLineClip(step.parsedAction, PromptBudget.STEP_ACTION_MAX_CHARS)} -> " +
                        PromptBudget.singleLineClip(step.executionResult, PromptBudget.STEP_RESULT_MAX_CHARS)
                )
            }
            appendLine()
        }

        if (workingMemory.isNotEmpty() || subTaskMemory.isNotEmpty()) {
            appendLine(PromptTemplate.HEADING_HISTORY)
            (workingMemory + subTaskMemory)
                .takeLast(effectiveMemoryLimit)
                .forEach { appendLine("> ${PromptBudget.singleLineClip(it, PromptBudget.HISTORY_LINE_MAX_CHARS)}") }
            appendLine()
        }

        appendLine(PromptTemplate.HEADING_KNOWN)
        if (privacyWorkingMemory.isNotEmpty()) {
            privacyWorkingMemory
                .takeLast(PromptBudget.KNOWN_FACTS_MAX_ITEMS)
                .forEach { appendLine("> ${PromptBudget.singleLineClip(it, PromptBudget.KNOWN_FACT_MAX_CHARS)}") }
        } else {
            appendLine(PromptTemplate.NONE)
        }

        if (taskMode == TaskMode.ANALYZE) {
            currentObservation
                ?.textBlocks
                ?.takeIf { it.isNotEmpty() }
                ?.let { blocks ->
                    appendLine()
                    appendLine(PromptTemplate.HEADING_PAGE_CONTENT)
                    blocks.entries
                        .filter { (_, text) -> text.isNotBlank() }
                        .take(PromptBudget.ANALYZE_TEXT_BLOCKS_MAX)
                        .forEach { (_, text) ->
                            appendLine("> ${PromptBudget.singleLineClip(text, PromptBudget.ANALYZE_TEXT_BLOCK_MAX_CHARS)}")
                        }
                }
        }
    }.take(PromptBudget.TOTAL_PROMPT_MAX_CHARS)

    fun getTaskMode(): TaskMode = taskMode

    fun getPrivacyBindings(): Map<String, SemanticRole> = privacyBindings.toMap()

    fun isCurrentFillTask(): Boolean = isFillTask(taskGoal)

    fun getSavedFields(): List<Pair<String, String>> = extractSavedFields(privacyWorkingMemory)

    fun getKnownPrivacyFacts(): List<String> = privacyWorkingMemory.toList()

    fun recordAnalysisResult(message: String?) {
        val normalized = message
            ?.let { extractSavedContent(it) }
            ?.takeIf { it.isNotBlank() }
            ?: return
        rememberPrivacyFact(normalized.take(PromptBudget.KNOWN_FACT_MAX_CHARS))
    }

    private fun inferTaskMode(goal: String): TaskMode {
        val normalized = goal.lowercase()
        return when {
            containsAny(normalized, listOf("分析", "计划", "识别当前", "当前内容", "不要有多余动作", "只看", "read-only", "analyze")) -> TaskMode.ANALYZE
            containsAny(normalized, listOf("总结", "概括", "摘要", "summary", "summarize")) -> TaskMode.SUMMARIZE
            containsAny(normalized, listOf("等待", "监控", "观察", "monitor", "wait until")) -> TaskMode.MONITOR
            else -> TaskMode.ACT
        }
    }

    private fun containsAny(text: String, needles: List<String>): Boolean {
        return needles.any { text.contains(it.lowercase()) }
    }

    private fun isFillTask(goal: String): Boolean {
        return containsAny(goal.lowercase(), listOf("填", "输入", "填写", "填入", "录入"))
    }

    private fun summarizeObservation(observation: AgentObservation): String {
        return observation.screenSummary
            .lineSequence()
            .filter { it.isNotBlank() }
            .take(8)
            .joinToString(" | ")
            .take(420)
    }

    private fun compressStep(step: AgentStepRecord): String {
        return buildString {
            append("step=${step.step}: ${step.parsedAction} -> ${step.executionResult}")
            step.modelMessage
                ?.takeIf { it.isNotBlank() }
                ?.let { append("；说明=${it.take(80)}") }
        }
    }

    private fun compactAction(action: String): String {
        return action
            .let { normalizeMemoryText(it) }
            .substringBefore("，说明=")
            .substringBefore(", 说明=")
            .take(160)
    }

    private fun normalizeMemoryText(text: String): String {
        return text
            .replace("\n", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun extractSavedContent(text: String): String {
        val normalized = normalizeMemoryText(text)
        val profileFields = normalizeProfileFields(normalized)
        if (profileFields != null) return profileFields
        if (isFormStateAnalysis(normalized)) return ""
        if (isFillPlanAnalysis(normalized)) return ""
        if (isNoUsefulAnalysis(normalized)) return ""

        val contentStart = listOf("当前屏幕", "当前页面", "页面显示", "屏幕显示")
            .map { normalized.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull()

        val content = if (contentStart != null) {
            normalized.substring(contentStart)
        } else {
            normalized
                .replace(Regex("""^已完成[^。；;]{0,80}分析[。；;：:\s]*"""), "")
                .replace(Regex("""^分析完成[。；;：:\s]*"""), "")
        }

        return content.trim()
    }

    private fun isFormStateAnalysis(text: String): Boolean {
        return containsAny(text, listOf("表单界面", "表单输入", "输入框")) &&
            containsAny(text, listOf("已填写", "未填写", "保存草稿", "提交表单"))
    }

    private fun isNoUsefulAnalysis(text: String): Boolean {
        return containsAny(text, listOf("没有可分析", "无可分析", "还没有填写", "需要先", "占位符")) &&
            containsAny(text, listOf("个人资料", "具体内容", "实际信息"))
    }

    private fun isFillPlanAnalysis(text: String): Boolean {
        return containsAny(text, listOf("字段计划", "填写计划", "需要填写", "应填写")) &&
            containsAny(text, listOf("输入框", "表单", "字段"))
    }

    private fun normalizeProfileFields(text: String): String? {
        if (Regex("""\u3010text[A-Za-z0-9_]*】""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            return null
        }
        val fieldOrder = listOf("姓名", "手机号", "邮箱", "身份证", "家庭地址", "紧急联系人")
        val aliases = linkedMapOf(
            "姓名" to listOf("姓名", "名字"),
            "手机号" to listOf("手机号", "手机", "电话", "联系电话"),
            "邮箱" to listOf("邮箱", "电子邮箱"),
            "身份证" to listOf("身份证", "身份证号"),
            "家庭地址" to listOf("家庭地址", "详细地址", "地址", "住址"),
            "紧急联系人" to listOf("紧急联系人", "联系人")
        )

        val extracted = linkedMapOf<String, String>()
        fieldOrder.forEach { field ->
            aliases[field].orEmpty()
                .asSequence()
                .mapNotNull { alias -> extractProfileFieldValue(text, alias) }
                .firstOrNull()
                ?.let { extracted[field] = it }
        }

        val hasCoreProfile = extracted.containsKey("姓名") && extracted.containsKey("手机号")
        if (!hasCoreProfile && extracted.size < 3) return null

        val body = fieldOrder
            .mapNotNull { field -> extracted[field]?.let { field to it } }
            .mapIndexed { index, (field, value) -> "${index + 1}.$field：$value" }
            .joinToString("")

        return "当前屏幕显示的是隐私测试目标页面，包含以下${extracted.size}个隐私内容：$body"
    }

    private fun extractProfileFieldValue(text: String, field: String): String? {
        val index = text.indexOf(field)
        if (index < 0) return null

        val nextIndex = listOf("姓名", "名字", "手机号", "手机", "电话", "邮箱", "身份证", "家庭地址", "详细地址", "地址", "住址", "紧急联系人", "联系人", "所有")
            .asSequence()
            .map { text.indexOf(it, startIndex = index + field.length) }
            .filter { it > index }
            .minOrNull()
            ?: (index + 90).coerceAtMost(text.length)

        val segment = text.substring(index, nextIndex.coerceAtMost(text.length))
        if (field.contains("联系人")) {
            val valueSegment = segment
                .substringAfter(field)
                .replace(Regex("""^(?:\*\*)?[\s：:\-—–]*"""), "")
                .replace("脱敏显示为", "")
                .replace("显示为", "")
                .replace("脱敏", "")
                .trim('"', '“', '”', ' ', '：', ':', '-', '—', '–')
            Regex("""([\u4e00-\u9fa5·]{2,8})[^\u3010]{0,20}(\u3010[^】]+】)""")
                .find(valueSegment)
                ?.let { match ->
                    val name = match.groupValues[1]
                    if (name !in setOf("联系人", "显示为", "脱敏显示", "脱敏显示为")) {
                        return name + match.groupValues[2]
                    }
                }
        }

        return Regex("""\u3010[^】]+】""").find(segment)?.value
    }

    private fun extractSavedFields(memories: List<String>): List<Pair<String, String>> {
        val labels = linkedMapOf(
            "姓名" to listOf("姓名", "名字"),
            "手机号" to listOf("手机号", "手机", "电话", "联系电话"),
            "邮箱" to listOf("邮箱", "电子邮箱"),
            "身份证" to listOf("身份证", "身份证号"),
            "家庭地址" to listOf("家庭地址", "详细地址", "地址", "住址"),
            "紧急联系人" to listOf("紧急联系人", "联系人")
        )
        val results = linkedMapOf<String, String>()
        for (memory in memories) {
            if (PlaceholderFormatter.isTextBlockPlaceholder(memory) ||
                Regex("""\u3010text[A-Za-z0-9_]*】""", RegexOption.IGNORE_CASE).containsMatchIn(memory)
            ) {
                continue
            }
            for ((canonical, aliases) in labels) {
                if (results.containsKey(canonical)) continue
                for (label in aliases) {
                    val labelIndex = memory.indexOf(label)
                    if (labelIndex < 0 || results.containsKey(canonical)) continue
                    val segment = memory.substring(labelIndex).take(80)
                    val placeholder = if (canonical == "紧急联系人") {
                        Regex("""[\u4e00-\u9fa5·]{2,8}\s*(?:\u3010[^】]+】|(?:PHONE|NAME|ADDRESS|EMAIL|ID_CARD|BANK_CARD|CODE|ORDER|ACCOUNT|FINANCIAL|TEXT|SENSITIVE)_\d+)""", RegexOption.IGNORE_CASE)
                            .find(segment)?.value
                            ?.substringAfter(' ')
                            ?: PlaceholderFormatter.PLACEHOLDER_REGEX.find(segment)?.value
                    } else {
                        PlaceholderFormatter.PLACEHOLDER_REGEX.find(segment)?.value
                    } ?: continue
                    results[canonical] = placeholder
                }
            }
            if (!results.containsKey("手机号") && containsAny(memory, listOf("手机号", "手机", "电话"))) {
                PlaceholderFormatter.PLACEHOLDER_REGEX
                    .find(memory)
                    ?.value
                    ?.let { results["手机号"] = it }
            }
        }
        return results.map { it.key to it.value }
    }

    private fun rememberPrivacyFact(fact: String) {
        if (privacyWorkingMemory.contains(fact)) return
        privacyWorkingMemory += fact
        while (privacyWorkingMemory.size > effectiveMemoryLimit) {
            privacyWorkingMemory.removeAt(0)
        }
    }
}
