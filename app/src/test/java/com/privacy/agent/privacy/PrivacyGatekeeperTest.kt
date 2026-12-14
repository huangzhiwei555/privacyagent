package com.privacy.agent.privacy

import com.privacy.agent.cloud.AgentResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyGatekeeperTest {

    @Test
    fun outboundInspectionRewritesRegisteredPlaintext() {
        val gatekeeper = PrivacyGatekeeper()
        gatekeeper.register(
            listOf(
                MaskedRegion(
                    originalText = "13800138000",
                    placeholder = "PHONE_1",
                    category = "phone"
                )
            )
        )

        val decision = gatekeeper.inspectAndSanitizeOutbound("请填写 13800138000")

        assertFalse(decision.allowed)
        assertEquals(1, decision.exposureCount)
        assertEquals("请填写PHONE_1", decision.sanitizedText)
        assertEquals("PHONE_1", decision.exposures.single().placeholder)
    }

    @Test
    fun actionGuardRestoresPlaceholderBeforeExecution() {
        val gatekeeper = PrivacyGatekeeper()
        gatekeeper.register(
            listOf(
                MaskedRegion(
                    originalText = "13800138000",
                    placeholder = "PHONE_1",
                    category = "phone"
                )
            )
        )

        val decision = gatekeeper.guardAction(
            response = AgentResponse(actionType = "input", inputText = "PHONE_1"),
            candidateInputText = "PHONE_1",
            restoreText = { it.replace("PHONE_1", "13800138000") }
        )

        assertFalse(decision.blocked)
        assertEquals("PHONE_1", decision.safeInputText)
        assertEquals("13800138000", decision.restoredInputText)
        assertEquals("13800138000", decision.responseForExecution.inputText)
    }

    @Test
    fun actionGuardBlocksUnmappedPii() {
        val gatekeeper = PrivacyGatekeeper()

        val decision = gatekeeper.guardAction(
            response = AgentResponse(actionType = "input", inputText = "13800138000"),
            candidateInputText = "13800138000",
            restoreText = { it }
        )

        assertTrue(decision.blocked)
        assertEquals("input text looks like unmapped PII", decision.reason)
        assertEquals(1, decision.exposureCount)
        assertEquals("UNMAPPED_PII", decision.exposures.single().placeholder)
    }

    @Test
    fun actionGuardBlocksPlaceholderCategoryMismatch() {
        val gatekeeper = PrivacyGatekeeper()
        gatekeeper.register(
            listOf(
                MaskedRegion(
                    originalText = "13800138000",
                    placeholder = "PHONE_1",
                    category = "phone"
                )
            )
        )

        val decision = gatekeeper.guardAction(
            response = AgentResponse(actionType = "input", inputText = "PHONE_1"),
            candidateInputText = "PHONE_1",
            restoreText = { it },
            fieldContext = PrivacyGatekeeper.InputFieldContext(fieldLabel = "姓名")
        )

        assertTrue(decision.blocked)
        assertEquals(true, decision.reason?.contains("incompatible"))
    }
}
