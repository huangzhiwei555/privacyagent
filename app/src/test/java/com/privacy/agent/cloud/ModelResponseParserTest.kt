package com.privacy.agent.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelResponseParserTest {
    private val parser = ModelResponseParser()

    @Test
    fun downgradesJsonInputWithoutTextToTapWhenCoordinatesExist() {
        val response = parser.parseStreamingOrJsonResponse(
            """
            {
              "choices": [
                {
                  "message": {
                    "content": "{\"action\":\"input\",\"x\":120,\"y\":240}"
                  }
                }
              ],
              "usage": {"prompt_tokens": 1, "completion_tokens": 1}
            }
            """.trimIndent()
        )

        assertEquals("tap", response.actionType)
        assertEquals(120 to 240, response.targetCoords)
        assertNull(response.inputText)
    }

    @Test
    fun downgradesJsonInputWithoutTextOrCoordinatesToWait() {
        val response = parser.parseStreamingOrJsonResponse(
            """
            {
              "choices": [
                {
                  "message": {
                    "content": "{\"action\":\"input\"}"
                  }
                }
              ],
              "usage": {"prompt_tokens": 1, "completion_tokens": 1}
            }
            """.trimIndent()
        )

        assertEquals("wait", response.actionType)
        assertNull(response.targetCoords)
        assertNull(response.inputText)
    }

    @Test
    fun downgradesEmptyChoicesToWait() {
        val response = parser.parseResponse(
            """
            {
              "choices": [],
              "usage": {"prompt_tokens": 0, "completion_tokens": 0}
            }
            """.trimIndent()
        )

        assertEquals("wait", response.actionType)
    }
}
