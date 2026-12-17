package com.privacy.agent.prompt

import com.google.gson.Gson
import com.privacy.agent.cloud.AutoGlmActionParser
import com.privacy.agent.cloud.ModelResponseParser
import com.privacy.agent.cloud.OpenAICompatibleProvider
import com.privacy.agent.model.ModelRequestOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptFewShotTest {
    private val autoGlmParser = AutoGlmActionParser()
    private val responseParser = ModelResponseParser()
    private val gson = Gson()

    @Test
    fun autoGlmExamplesParseWithAutoGlmParser() {
        val answers = PromptFewShot.AUTO_GLM_EXAMPLES.map { "<answer>${it.action}</answer>" }

        val tap = autoGlmParser.parse(answers[0], 0, 0)
        assertNotNull(tap)
        assertEquals("tap", tap!!.actionType)
        assertEquals(520 to 860, tap.targetCoords)

        val input = autoGlmParser.parse(answers[1], 0, 0)
        assertNotNull(input)
        assertEquals("input", input!!.actionType)
        assertEquals(500 to 400, input.targetCoords)
        assertEquals("PHONE_1", input.inputText)

        val finish = autoGlmParser.parse(answers[2], 0, 0)
        assertNotNull(finish)
        assertEquals("finish", finish!!.actionType)
        assertTrue(finish.isTaskComplete)
    }

    @Test
    fun jsonExamplesParseWithModelResponseParser() {
        val responses = PromptFewShot.JSON_EXAMPLES.map { parseJsonContent(it.action) }

        val tap = responses[0]
        assertEquals("tap", tap.actionType)
        assertEquals(512 to 860, tap.targetCoords)

        val input = responses[1]
        assertEquals("input", input.actionType)
        assertEquals(480 to 330, input.targetCoords)
        assertEquals("PHONE_1", input.inputText)

        val finish = responses[2]
        assertEquals("finish", finish.actionType)
        assertTrue(finish.isTaskComplete)
    }

    @Test
    fun renderingIsDeterministicAndFixed() {
        assertEquals(PromptFewShot.renderAutoGlm(), PromptFewShot.renderAutoGlm())
        assertEquals(PromptFewShot.renderJson(), PromptFewShot.renderJson())
        assertTrue(PromptFewShot.renderAutoGlm().startsWith("示例（只示范输出格式"))
        assertTrue(PromptFewShot.renderJson().startsWith("Examples (format only"))
        assertTrue(PromptFewShot.JSON_EXAMPLES.all { it.action.startsWith("{") && it.action.endsWith("}") })
    }

    @Test
    fun providerSystemPromptsIncludeFewShotExamples() {
        val autoGlm = PromptProbe(ModelRequestOptions(enableAutoGlmProtocol = true)).systemText()
        assertTrue(autoGlm.contains("<answer>do(action=\"Tap\", element=[520,860])</answer>"))
        assertTrue(autoGlm.contains("<answer>finish(message="))

        val textOnly = PromptProbe(
            ModelRequestOptions(enableAutoGlmProtocol = false, supportsVision = false)
        ).systemText()
        assertTrue(textOnly.contains("Example 1 - tap a visible button"))
        assertTrue(textOnly.contains("\"action\":\"finish\""))
        assertFalse(textOnly.contains("do(action="))

        val vision = PromptProbe(
            ModelRequestOptions(enableAutoGlmProtocol = false, supportsVision = true)
        ).systemText()
        assertTrue(vision.contains("Example 2 - fill an input with a provided placeholder"))
    }

    private fun parseJsonContent(content: String) = responseParser.parseResponse(
        gson.toJson(mapOf("choices" to listOf(mapOf("message" to mapOf("content" to content)))))
    )

    private class PromptProbe(options: ModelRequestOptions) : OpenAICompatibleProvider(
        baseUrl = OpenAICompatibleProvider.DEFAULT_LOCAL_URL,
        model = "prompt-probe",
        options = options
    ) {
        fun systemText(): String = systemPrompt
    }
}
