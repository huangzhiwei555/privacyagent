package com.privacy.agent.prompt

import com.privacy.agent.context.PrivacyAgentProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class PromptStabilityTest {
    private val qwenTokenizer: QwenTokenizer? by lazy {
        findQwenTokenizerFile()?.let { runCatching { QwenTokenizer.load(it) }.getOrNull() }
    }

    private fun qwenTokenizerOrSkip(): QwenTokenizer {
        val tokenizer = qwenTokenizer
        assumeTrue(
            "Qwen tokenizer.json not found (put it at tools/tokenizers/qwen2.5/tokenizer.json or set PRIVACY_QWEN_TOKENIZER)",
            tokenizer != null
        )
        return tokenizer!!
    }

    @Test
    fun promptSectionOrderIsFrozenAndDeterministic() {
        val program = PrivacyAgentProgram()
        program.initTask("填写表单")
        program.observe(
            PrivacyAgentProgram.AgentObservation(
                step = 1,
                screenSummary = "step=1\n当前状态：\n- package=com.privacy.demo.target",
                actionHints = listOf("clickable_elements=1")
            )
        )

        val first = program.buildPrompt()
        val second = program.buildPrompt()
        assertEquals(first, second)

        val order = listOf(
            PromptTemplate.HEADING_TASK,
            PromptTemplate.RULES_BLOCK,
            PromptTemplate.HEADING_OBSERVATION,
            PromptTemplate.HEADING_KNOWN
        ).map { first.indexOf(it) }
        assertTrue(order.all { it >= 0 })
        assertEquals(order.sorted(), order)
        assertTrue(first.startsWith("任务：填写表单${"\n"}\n${PromptTemplate.RULES_BLOCK}\n\n当前观察："))
        assertTrue(first.trimEnd().endsWith("已知内容：\n无"))
        assertTrue(PromptTemplate.VERSION.isNotBlank())
    }

    @Test
    fun longInputsAreClippedByPromptBudget() {
        // Limits passed to the constructor must not exceed the frozen caps.
        val program = PrivacyAgentProgram(recentStepLimit = 99, memoryStepLimit = 99)
        val longGoal = "任务目标" + "长".repeat(1200)
        program.initTask(longGoal)

        repeat(20) { i ->
            program.observe(
                PrivacyAgentProgram.AgentObservation(
                    step = i + 1,
                    screenSummary = "step=${i + 1}\nok"
                )
            )
            program.recordStep(
                responseAction = "do(action=\"Tap\", element=[$i,$i])" + "a".repeat(500),
                executionResult = "result-$i-" + "r".repeat(500),
                modelMessage = "说明" + "m".repeat(500)
            )
        }

        program.observe(
            PrivacyAgentProgram.AgentObservation(
                step = 21,
                screenSummary = (1..30).joinToString("\n") { "line$it:" + "x".repeat(1500) },
                actionHints = (1..20).map { "hint$it" + "h".repeat(100) }
            )
        )
        val prompt = program.buildPrompt()

        // Task goal clipped.
        assertTrue(prompt.contains("任务：任务目标" + "长".repeat(PromptBudget.TASK_GOAL_MAX_CHARS - 4)))
        assertFalse(prompt.contains("长".repeat(PromptBudget.TASK_GOAL_MAX_CHARS + 10)))

        // Every line stays bounded.
        val maxLine = prompt.lines().maxOf { it.length }
        assertTrue("max line was $maxLine", maxLine <= PromptBudget.TASK_GOAL_MAX_CHARS + 20)
        assertFalse(prompt.contains("x".repeat(500)))
        assertFalse(prompt.contains("r".repeat(300)))
        assertTrue("prompt length was ${prompt.length}", prompt.length < 8000)

        // Observation: at most 8 screen lines + 1 hints line; hints capped to 6.
        val observation = section(prompt, PromptTemplate.HEADING_OBSERVATION)
        assertEquals(PromptBudget.OBSERVATION_MAX_LINES + 1, observation.size)
        assertTrue(observation.last().contains("hint1"))
        assertFalse(observation.last().contains("hint7"))

        // Recent steps capped to 3 even though the constructor asked for 99.
        val recent = section(prompt, PromptTemplate.HEADING_RECENT_STEPS)
        assertEquals(PromptBudget.RECENT_STEPS_MAX, recent.size)

        // Compressed history capped to 8 entries.
        val history = section(prompt, PromptTemplate.HEADING_HISTORY)
        assertEquals(PromptBudget.HISTORY_MAX_ITEMS, history.size)
        assertTrue(history.all { it.length <= PromptBudget.HISTORY_LINE_MAX_CHARS + 2 })
    }

    @Test
    fun analyzeContentAndKnownFactsStayBounded() {
        val program = PrivacyAgentProgram()
        program.initTask("分析当前界面内容")

        repeat(12) { i ->
            program.recordAnalysisResult("当前屏幕显示的是第${i + 1}段" + "敏".repeat(500))
        }
        program.observe(
            PrivacyAgentProgram.AgentObservation(
                step = 2,
                screenSummary = "step=2",
                textBlocks = (1..60).associate { "id$it" to "pageContent$it-" + "z".repeat(600) }
            )
        )
        val prompt = program.buildPrompt()

        val known = section(prompt, PromptTemplate.HEADING_KNOWN)
        assertEquals(PromptBudget.KNOWN_FACTS_MAX_ITEMS, known.size)
        val firstRetained = 12 - PromptBudget.KNOWN_FACTS_MAX_ITEMS + 1
        assertTrue(known.first().contains("第${firstRetained}段"))
        assertFalse(prompt.contains("第${firstRetained - 1}段"))
        assertTrue(known.all { it.length <= PromptBudget.KNOWN_FACT_MAX_CHARS + 2 })

        val page = section(prompt, PromptTemplate.HEADING_PAGE_CONTENT)
        assertEquals(PromptBudget.ANALYZE_TEXT_BLOCKS_MAX, page.size)
        assertTrue(page.first().contains("pageContent1-"))
        assertFalse(prompt.contains("pageContent25-"))
        assertTrue(page.all { it.length <= PromptBudget.ANALYZE_TEXT_BLOCK_MAX_CHARS + 2 })
        assertFalse(prompt.contains("z".repeat(300)))
    }

    @Test
    fun promptBudgetHelpersAreDeterministic() {
        assertEquals("a b c", PromptBudget.singleLineClip("  a\n\n b\tc  ", 100))
        assertEquals("", PromptBudget.singleLineClip(null, 10))
        assertEquals("", PromptBudget.singleLineClip("abc", 0))
        assertEquals("hel", PromptBudget.singleLineClip("hello", 3))
        assertEquals(
            listOf("l1", "l2"),
            PromptBudget.multilineClipLines("l1\n\n l2 \n l3", 2, 10)
        )
        assertEquals(
            listOf("abcd"),
            PromptBudget.multilineClipLines("abcdefghij", 1, 4)
        )
        assertEquals(emptyList<String>(), PromptBudget.multilineClipLines("   ", 8, 10))
    }

    @Test
    fun worstCasePromptStaysWithinTotalBudget() {
        val tokenizer = qwenTokenizerOrSkip()
        val program = PrivacyAgentProgram(recentStepLimit = 99, memoryStepLimit = 99)
        program.startSubTask(
            goal = "分析当前界面内容" + "务".repeat(1000),
            index = 1,
            total = 2
        )

        repeat(10) { i ->
            program.recordAnalysisResult("当前屏幕显示的是第${i + 1}段" + "情".repeat(500))
        }
        repeat(12) { i ->
            program.observe(PrivacyAgentProgram.AgentObservation(step = i + 1, screenSummary = "step=${i + 1}"))
            program.recordStep(
                responseAction = "动".repeat(400),
                executionResult = "果".repeat(400),
                modelMessage = "说".repeat(400)
            )
        }
        program.observe(
            PrivacyAgentProgram.AgentObservation(
                step = 99,
                screenSummary = (1..10).joinToString("\n") { "行" + "观".repeat(300) },
                actionHints = (1..8).map { "提" + "示".repeat(60) },
                textBlocks = (1..30).associate { "id$it" to "页" + "面".repeat(400) }
            )
        )

        val prompt = program.buildPrompt()
        val exactTokens = tokenizer.countTokens(prompt)
        println("WORST_CASE_CHARS=${prompt.length} WORST_CASE_TOKENS_QWEN=$exactTokens")
        dumpSample("worst_case", prompt)

        assertTrue(prompt.length <= PromptBudget.TOTAL_PROMPT_MAX_CHARS)
        assertTrue(
            "worst case must stay under the total cap without hitting the guard",
            prompt.length < PromptBudget.TOTAL_PROMPT_MAX_CHARS
        )
        assertTrue(exactTokens <= PromptBudget.TOTAL_PROMPT_MAX_TOKENS_QWEN)
        assertTrue("exactTokens=$exactTokens", exactTokens < PromptBudget.TOTAL_PROMPT_MAX_TOKENS_QWEN)
        assertTrue(prompt.lines().all { it.length <= PromptBudget.TASK_GOAL_MAX_CHARS + 20 })
        assertEquals(PromptBudget.RECENT_STEPS_MAX, section(prompt, PromptTemplate.HEADING_RECENT_STEPS).size)
        assertEquals(PromptBudget.HISTORY_MAX_ITEMS, section(prompt, PromptTemplate.HEADING_HISTORY).size)
        assertEquals(PromptBudget.KNOWN_FACTS_MAX_ITEMS, section(prompt, PromptTemplate.HEADING_KNOWN).size)
        assertEquals(PromptBudget.OBSERVATION_MAX_LINES + 1, section(prompt, PromptTemplate.HEADING_OBSERVATION).size)
        assertEquals(PromptBudget.ANALYZE_TEXT_BLOCKS_MAX, section(prompt, PromptTemplate.HEADING_PAGE_CONTENT).size)
    }

    @Test
    fun qwenTokenizerMatchesReferenceTokenIds() {
        val tokenizer = qwenTokenizerOrSkip()
        assertEquals(emptyList<Int>(), tokenizer.encode(""))
        assertEquals(listOf(5872, 197), tokenizer.encode("   \n\t"))
        assertEquals(listOf(68644), tokenizer.encode("abcd"))
        assertEquals(listOf(13683, 450), tokenizer.encode("abcde"))
        assertEquals(listOf(108386), tokenizer.encode("你好"))
        assertEquals(listOf(64, 293, 272, 294), tokenizer.encode("a b c d"))
        assertEquals(listOf(88802, 5122, 72651, 84184), tokenizer.encode("任务：点击按钮"))
        assertEquals(
            listOf(67949, 104144, 28311, 29, 3019, 28, 16, 198, 29, 30643, 28, 3678, 480, 22801, 28, 17),
            tokenizer.encode("当前观察：\n> step=1\n> hints=clickable_elements=2")
        )
    }

    @Test
    fun typicalPromptStaysCompact() {
        val tokenizer = qwenTokenizerOrSkip()
        val program = PrivacyAgentProgram()
        program.initTask("填写姓名和手机号")
        program.observe(
            PrivacyAgentProgram.AgentObservation(
                step = 1,
                screenSummary = "step=1\n当前状态：\n- package=com.privacy.demo.target\n" +
                    "- text_privacy_regions=2\n- image_privacy_regions=0\n- ui_elements=6",
                actionHints = listOf("clickable_elements=2", "editable_elements=2", "ocr_text_regions=5")
            )
        )
        program.recordStep("do(action=\"Tap\", element=[300,400])", "success")
        program.observe(
            PrivacyAgentProgram.AgentObservation(
                step = 2,
                screenSummary = "step=2\n当前状态：\n- package=com.privacy.demo.target"
            )
        )
        val prompt = program.buildPrompt()
        val exactTokens = tokenizer.countTokens(prompt)
        println("TYPICAL_CHARS=${prompt.length} TYPICAL_TOKENS_QWEN=$exactTokens")
        dumpSample("typical", prompt)
        assertTrue(prompt.length < 1500)
        assertTrue(exactTokens < 300)
    }

    private fun dumpSample(name: String, prompt: String) {
        val dir = File("build/prompt-samples").apply { mkdirs() }
        File(dir, "$name.txt").writeText(prompt, Charsets.UTF_8)
    }

    private fun findQwenTokenizerFile(): File? {
        val explicit = System.getProperty("privacy.qwenTokenizer")?.takeIf { it.isNotBlank() }
            ?: System.getenv("PRIVACY_QWEN_TOKENIZER")?.takeIf { it.isNotBlank() }
        if (explicit != null) {
            val file = File(explicit)
            if (file.isFile) return file
        }
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(12) {
            val current = dir ?: return null
            val candidate = File(current, "tools/tokenizers/qwen2.5/tokenizer.json")
            if (candidate.isFile) return candidate
            dir = current.parentFile
        }
        return null
    }

    private fun section(prompt: String, heading: String): List<String> {
        val start = prompt.indexOf(heading)
        if (start < 0) return emptyList()
        val after = prompt.substring(start + heading.length).removePrefix("\n")
        val end = after.indexOf("\n\n").let { if (it < 0) after.length else it }
        return after.substring(0, end).lines().filter { it.isNotBlank() }
    }
}
