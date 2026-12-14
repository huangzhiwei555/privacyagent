package com.privacy.agent.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class CoordinateMapperTest {
    private val mapper = CoordinateMapper()

    @Test
    fun mapsNormalizedAutoGlmCoordinatesToOriginalScreen() {
        val image = EncodedModelImage(
            base64 = "",
            mimeType = "image/jpeg",
            originalWidth = 1080,
            originalHeight = 2400,
            sentWidth = 1080,
            sentHeight = 2400,
            scaleX = 1f,
            scaleY = 1f
        )
        val mapped = mapper.mapToScreen(
            response = AgentResponse(
                actionType = "tap",
                targetCoords = 500 to 250,
                coordinateSpace = "normalized_1000"
            ),
            image = image,
            preferNormalized1000 = true
        )

        assertEquals(540 to 600, mapped.targetCoords)
        assertEquals("screen", mapped.coordinateSpace)
    }

    @Test
    fun mapsSentImageCoordinatesUsingScale() {
        val image = EncodedModelImage(
            base64 = "",
            mimeType = "image/jpeg",
            originalWidth = 2000,
            originalHeight = 1000,
            sentWidth = 1000,
            sentHeight = 500,
            scaleX = 0.5f,
            scaleY = 0.5f
        )
        val mapped = mapper.mapToScreen(
            response = AgentResponse(
                actionType = "tap",
                targetCoords = 250 to 125,
                coordinateSpace = "sent_image"
            ),
            image = image
        )

        assertEquals(500 to 250, mapped.targetCoords)
        assertEquals("screen", mapped.coordinateSpace)
    }

    @Test
    fun treatsAmbiguousNormalizedTagAsSentImageForJsonProtocol() {
        val image = EncodedModelImage(
            base64 = "",
            mimeType = "image/jpeg",
            originalWidth = 1080,
            originalHeight = 2400,
            sentWidth = 1080,
            sentHeight = 2400,
            scaleX = 1f,
            scaleY = 1f
        )
        val mapped = mapper.mapToScreen(
            response = AgentResponse(
                actionType = "tap",
                targetCoords = 500 to 800,
                coordinateSpace = "normalized_1000"
            ),
            image = image,
            preferNormalized1000 = false
        )

        assertEquals(500 to 800, mapped.targetCoords)
        assertEquals("screen", mapped.coordinateSpace)
    }
}
