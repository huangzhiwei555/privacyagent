package com.privacy.agent.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelRequestOptionsTest {

    @Test
    fun defaultSamplingIsGreedyAndNeutral() {
        val options = ModelRequestOptions()
        assertEquals(0.0, options.temperature, 0.0)
        assertEquals(1.0, options.topP, 0.0)
        assertEquals(0.0, options.frequencyPenalty, 0.0)
    }

    @Test
    fun defaultProfileUsesNeutralSamplingDefaults() {
        val profile = ModelConfigProfile(
            id = "p",
            name = "probe",
            apiProviderId = "custom",
            apiProviderLabel = "Custom",
            serverUrl = "http://127.0.0.1:11434/v1/chat/completions",
            modelName = "probe-model",
            apiKey = ""
        )
        assertEquals(1.0, profile.topP, 0.0)
        assertEquals(0.0, profile.frequencyPenalty, 0.0)
        val options = ModelRequestOptions.fromProfile(profile)
        assertEquals(0.0, options.temperature, 0.0)
        assertEquals(1.0, options.topP, 0.0)
        assertEquals(0.0, options.frequencyPenalty, 0.0)
    }

    @Test
    fun explicitProfileValuesArePreserved() {
        val profile = ModelConfigProfile(
            id = "p",
            name = "probe",
            apiProviderId = "custom",
            apiProviderLabel = "Custom",
            serverUrl = "http://127.0.0.1:11434/v1/chat/completions",
            modelName = "probe-model",
            apiKey = "",
            temperature = 0.3,
            topP = 0.9,
            frequencyPenalty = 0.15
        )
        val options = ModelRequestOptions.fromProfile(profile)
        assertEquals(0.3, options.temperature, 0.0)
        assertEquals(0.9, options.topP, 0.0)
        assertEquals(0.15, options.frequencyPenalty, 0.0)
    }
}
