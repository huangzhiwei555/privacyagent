package com.privacy.agent.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoGlmActionParserTest {
    private val parser = AutoGlmActionParser()

    @Test
    fun parsesTapWithNormalizedCoordinates() {
        val response = parser.parse(
            content = """
                <think>需要点击提交按钮</think>
                <answer>do(action="Tap", element=[520,860])</answer>
            """.trimIndent(),
            promptTokens = 11,
            completionTokens = 7
        )

        requireNotNull(response)
        assertEquals("tap", response.actionType)
        assertEquals(520 to 860, response.targetCoords)
        assertEquals("normalized_1000", response.coordinateSpace)
        assertFalse(response.isTaskComplete)
    }

    @Test
    fun parsesTypeWithPlaceholderText() {
        val response = parser.parse(
            content = """do(action="Type", text="【p1】")""",
            promptTokens = 0,
            completionTokens = 0
        )

        requireNotNull(response)
        assertEquals("input", response.actionType)
        assertEquals("【p1】", response.inputText)
    }

    @Test
    fun downgradesTypeWithoutTextToTapWhenElementExists() {
        val response = parser.parse(
            content = """do(action="Type", element=[100,200])""",
            promptTokens = 0,
            completionTokens = 0
        )

        requireNotNull(response)
        assertEquals("tap", response.actionType)
        assertEquals(100 to 200, response.targetCoords)
        assertNull(response.inputText)
    }

    @Test
    fun downgradesElementIdWithoutCoordinatesToWait() {
        val response = parser.parse(
            content = """do(action="Tap", element=8)""",
            promptTokens = 0,
            completionTokens = 0
        )

        requireNotNull(response)
        assertEquals("wait", response.actionType)
        assertNull(response.targetCoords)
    }

    @Test
    fun parsesFinishMessage() {
        val response = parser.parse(
            content = """finish(message="已经完成页面分析")""",
            promptTokens = 3,
            completionTokens = 5
        )

        requireNotNull(response)
        assertEquals("finish", response.actionType)
        assertTrue(response.isTaskComplete)
        assertEquals("已经完成页面分析", response.reasoning)
    }
}
