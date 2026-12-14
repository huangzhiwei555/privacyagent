package com.privacy.agent.eval

import com.privacy.agent.util.StepDataStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyDetectionEvaluatorTest {
    @Test
    fun buildsAnnotationTemplateFromStepDetections() {
        val template = PrivacyDetectionEvaluator.buildAnnotationTemplateJson(
            listOf(sampleStep())
        )

        assertTrue(template.contains("\"stepIndex\": 1"))
        assertTrue(template.contains("\"placeholder\": \"【p1】"))
        assertTrue(template.contains("\"annotations\": []"))
    }

    @Test
    fun evaluatesPrecisionRecallF1WithIouMatching() {
        val annotations = """
            [
              {
                "stepIndex": 1,
                "annotations": [
                  {"category":"phone","box":[10,10,110,60]},
                  {"category":"email","box":[300,300,420,360]}
                ]
              }
            ]
        """.trimIndent()

        val metrics = PrivacyDetectionEvaluator.evaluateFromJson(
            steps = listOf(sampleStep()),
            annotationJson = annotations
        )

        requireNotNull(metrics)
        assertEquals(1, metrics.truePositive)
        assertEquals(1, metrics.falsePositive)
        assertEquals(1, metrics.falseNegative)
        assertEquals(0.5, metrics.precision, 0.0001)
        assertEquals(0.5, metrics.recall, 0.0001)
        assertEquals(0.5, metrics.f1, 0.0001)
    }

    private fun sampleStep(): StepDataStore.StepData {
        return StepDataStore.StepData(
            stepIndex = 1,
            screenshotPath = "/tmp/step1.jpg",
            maskPath = "/tmp/step1_mask.jpg",
            ocrCount = 2,
            redactedCount = 1,
            imageDetections = 0,
            action = "tap",
            reasoning = null,
            durationMs = 100,
            privacyValues = listOf(
                StepDataStore.PrivacyValueRecord(
                    uuid = "u1",
                    placeholder = "【p1】",
                    originalValue = "【p1】",
                    category = "phone",
                    box = listOf(10, 10, 110, 60),
                    source = "primitive"
                ),
                StepDataStore.PrivacyValueRecord(
                    uuid = "u2",
                    placeholder = "【p2】",
                    originalValue = "【p2】",
                    category = "name",
                    box = listOf(180, 10, 260, 60),
                    source = "primitive"
                )
            )
        )
    }
}
