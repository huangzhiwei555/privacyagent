package com.privacy.agent.cloud

import android.util.Log
import kotlin.math.roundToInt

class CoordinateMapper {
    fun mapToScreen(
        response: AgentResponse,
        image: EncodedModelImage,
        preferNormalized1000: Boolean = false,
        forcedSpace: String = "auto"
    ): AgentResponse {
        val coords = response.targetCoords ?: return response
        if (response.coordinateSpace == "screen") return response

        val effectiveSpace = when (forcedSpace) {
            "pixel" -> "sent_image"
            "normalized_1000" -> "normalized_1000"
            else -> inferEffectiveCoordinateSpace(
                response.coordinateSpace,
                coords,
                image,
                preferNormalized1000
            )
        }
        val mapped = when (effectiveSpace) {
            "screen" -> coords
            "normalized_1000" -> {
                val x = (coords.first / 1000f * image.originalWidth)
                    .roundToInt()
                    .coerceIn(0, image.originalWidth - 1)
                val y = (coords.second / 1000f * image.originalHeight)
                    .roundToInt()
                    .coerceIn(0, image.originalHeight - 1)
                x to y
            }
            else -> {
                val x = (coords.first / image.scaleX)
                    .roundToInt()
                    .coerceIn(0, image.originalWidth - 1)
                val y = (coords.second / image.scaleY)
                    .roundToInt()
                    .coerceIn(0, image.originalHeight - 1)
                x to y
            }
        }

        Log.i(
            "CoordinateMapper",
            "map coords raw=$coords declared=${response.coordinateSpace} effective=$effectiveSpace " +
                "sent=${image.sentWidth}x${image.sentHeight} " +
                "original=${image.originalWidth}x${image.originalHeight} mapped=$mapped"
        )
        return response.copy(targetCoords = mapped, coordinateSpace = "screen")
    }

    private fun inferEffectiveCoordinateSpace(
        declaredSpace: String,
        coords: Pair<Int, Int>,
        image: EncodedModelImage,
        preferNormalized1000: Boolean
    ): String {
        if (declaredSpace != "normalized_1000") return declaredSpace
        val x = coords.first
        val y = coords.second
        val inSentImage = x >= 0 && y >= 0 && x < image.sentWidth && y < image.sentHeight

        if (!preferNormalized1000 && inSentImage && x in 0..1000 && y in 0..1000) {
            return "sent_image"
        }

        if (x in 0..1000 && y in 0..1000) return "normalized_1000"

        if (inSentImage) return "sent_image"

        val inOriginalScreen = x >= 0 && y >= 0 && x < image.originalWidth && y < image.originalHeight
        if (inOriginalScreen) return "screen"

        return "normalized_1000"
    }
}
