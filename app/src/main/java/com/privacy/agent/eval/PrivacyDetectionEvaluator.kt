package com.privacy.agent.eval

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.privacy.agent.util.StepDataStore

object PrivacyDetectionEvaluator {
    private const val DEFAULT_IOU_THRESHOLD = 0.5

    private val gson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .setPrettyPrinting()
        .create()

    data class RegionRecord(
        val category: String = "",
        val box: List<Int> = emptyList(),
        val source: String = "",
        val placeholder: String = ""
    )

    data class StepAnnotation(
        val stepIndex: Int,
        val screenshotPath: String? = null,
        val maskPath: String? = null,
        val detections: List<RegionRecord> = emptyList(),
        val annotations: List<RegionRecord> = emptyList()
    )

    data class Metrics(
        val annotatedStepCount: Int,
        val annotationCount: Int,
        val detectionCount: Int,
        val truePositive: Int,
        val falsePositive: Int,
        val falseNegative: Int,
        val precision: Double,
        val recall: Double,
        val f1: Double,
        val iouThreshold: Double = DEFAULT_IOU_THRESHOLD
    )

    fun buildAnnotationTemplateJson(steps: List<StepDataStore.StepData>): String {
        val entries = steps.map { step ->
            StepAnnotation(
                stepIndex = step.stepIndex,
                screenshotPath = step.screenshotPath,
                maskPath = step.maskPath,
                detections = collectDetections(step),
                annotations = emptyList()
            )
        }
        return gson.toJson(entries)
    }

    fun evaluateFromJson(
        steps: List<StepDataStore.StepData>,
        annotationJson: String,
        iouThreshold: Double = DEFAULT_IOU_THRESHOLD
    ): Metrics? {
        val annotations = parseAnnotations(annotationJson)
            .filter { it.annotations.isNotEmpty() }
        if (annotations.isEmpty()) return null

        val detectionsByStep = steps.associate { it.stepIndex to collectDetections(it) }
        var truePositive = 0
        var falseNegative = 0
        var detectionCount = 0
        var annotationCount = 0

        annotations.forEach { step ->
            val detections = detectionsByStep[step.stepIndex].orEmpty()
            val usedDetections = mutableSetOf<Int>()
            detectionCount += detections.size
            annotationCount += step.annotations.size

            step.annotations.forEach { annotation ->
                val matchIndex = detections
                    .asSequence()
                    .mapIndexed { index, detection -> index to matchScore(annotation, detection) }
                    .filter { (index, score) -> index !in usedDetections && score >= iouThreshold }
                    .maxByOrNull { it.second }
                    ?.first

                if (matchIndex == null) {
                    falseNegative++
                } else {
                    truePositive++
                    usedDetections += matchIndex
                }
            }
        }

        val falsePositive = (detectionCount - truePositive).coerceAtLeast(0)
        val precision = ratio(truePositive, truePositive + falsePositive)
        val recall = ratio(truePositive, truePositive + falseNegative)
        val f1 = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)

        return Metrics(
            annotatedStepCount = annotations.size,
            annotationCount = annotationCount,
            detectionCount = detectionCount,
            truePositive = truePositive,
            falsePositive = falsePositive,
            falseNegative = falseNegative,
            precision = precision,
            recall = recall,
            f1 = f1,
            iouThreshold = iouThreshold
        )
    }

    private fun parseAnnotations(text: String): List<StepAnnotation> {
        return runCatching {
            val type = object : TypeToken<List<StepAnnotation>>() {}.type
            gson.fromJson<List<StepAnnotation>>(text, type)
        }.getOrNull().orEmpty()
    }

    private fun collectDetections(step: StepDataStore.StepData): List<RegionRecord> {
        val records = mutableListOf<RegionRecord>()
        step.visualMaskVariables.forEach { region ->
            val box = region.box ?: return@forEach
            records += RegionRecord(
                category = region.category,
                box = box,
                source = "visual_mask",
                placeholder = region.placeholder
            )
        }
        step.privacyValues.forEach { value ->
            val box = value.box ?: return@forEach
            val candidate = RegionRecord(
                category = value.category,
                box = box,
                source = value.source,
                placeholder = value.placeholder
            )
            if (records.none { iou(it.box, candidate.box) >= 0.85 }) {
                records += candidate
            }
        }
        return records
    }

    private fun matchScore(annotation: RegionRecord, detection: RegionRecord): Double {
        if (!categoriesCompatible(annotation.category, detection.category)) return 0.0
        return iou(annotation.box, detection.box)
    }

    private fun categoriesCompatible(left: String, right: String): Boolean {
        val a = normalizeCategory(left)
        val b = normalizeCategory(right)
        return a.isBlank() || b.isBlank() || a == "privacy" || b == "privacy" || a == b
    }

    private fun normalizeCategory(value: String): String {
        return value.trim()
            .lowercase()
            .replace("text_block", "privacy")
            .replace("visual_mask", "privacy")
            .replace("idcard", "id_card")
            .replace("bankcard", "bank_card")
    }

    private fun iou(a: List<Int>, b: List<Int>): Double {
        if (a.size < 4 || b.size < 4) return 0.0
        val left = maxOf(a[0], b[0]).toDouble()
        val top = maxOf(a[1], b[1]).toDouble()
        val right = minOf(a[2], b[2]).toDouble()
        val bottom = minOf(a[3], b[3]).toDouble()
        val intersection = ((right - left).coerceAtLeast(0.0)) * ((bottom - top).coerceAtLeast(0.0))
        val areaA = ((a[2] - a[0]).coerceAtLeast(0)) * ((a[3] - a[1]).coerceAtLeast(0))
        val areaB = ((b[2] - b[0]).coerceAtLeast(0)) * ((b[3] - b[1]).coerceAtLeast(0))
        val union = areaA + areaB - intersection
        return if (union <= 0.0) 0.0 else intersection / union
    }

    private fun ratio(numerator: Int, denominator: Int): Double {
        return if (denominator <= 0) 0.0 else numerator.toDouble() / denominator
    }
}
