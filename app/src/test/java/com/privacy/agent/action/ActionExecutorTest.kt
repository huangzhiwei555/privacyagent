package com.privacy.agent.action

import com.privacy.agent.cloud.AgentResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionExecutorTest {

    private class FakeSink(private val result: Boolean = true) : ActionSink {
        val seen = mutableListOf<AgentResponse>()

        override suspend fun execute(response: AgentResponse): Boolean {
            seen += response
            return result
        }
    }

    private val executor = ActionExecutor()

    @Test
    fun tapDispatchesToSink() = runBlocking {
        val sink = FakeSink()
        val result = executor.execute(
            sink,
            AgentResponse(actionType = "tap", targetCoords = 10 to 20)
        )

        assertTrue(result.success)
        assertEquals(1, sink.seen.size)
        assertEquals("tap", sink.seen[0].actionType)
    }

    @Test
    fun inputWithoutTextIsRejectedBeforeSink() = runBlocking {
        val sink = FakeSink()
        val result = executor.execute(sink, AgentResponse(actionType = "input"))

        assertFalse(result.success)
        assertTrue(sink.seen.isEmpty())
    }

    @Test
    fun waitDoesNotNeedSink() = runBlocking {
        val sink = FakeSink()
        val result = executor.execute(sink, AgentResponse(actionType = "wait"))

        assertTrue(result.success)
        assertTrue(sink.seen.isEmpty())
    }

    @Test
    fun unknownActionFailsWithoutCallingSink() = runBlocking {
        val sink = FakeSink()
        val result = executor.execute(sink, AgentResponse(actionType = "teleport"))

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().contains("No skill"))
        assertTrue(sink.seen.isEmpty())
    }

    @Test
    fun sinkFailurePropagates() = runBlocking {
        val result = executor.execute(FakeSink(result = false), AgentResponse(actionType = "back"))
        assertFalse(result.success)
    }

    @Test
    fun launchWithoutAppNameIsRejected() = runBlocking {
        val sink = FakeSink()
        val result = executor.execute(sink, AgentResponse(actionType = "launch"))

        assertFalse(result.success)
        assertTrue(sink.seen.isEmpty())
    }
}
