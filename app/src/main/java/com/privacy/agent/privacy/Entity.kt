package com.privacy.agent.privacy

/**
 * Session-scoped entity model for Phase 0 of the EntityStore migration.
 *
 * Deliberately free of Android types so it can be unit-tested on the JVM and
 * reused by the prompt/audit layers later.
 */
enum class Modality {
    TASK,
    OCR,
    A11Y,
    VISION,
    TEXT_BLOCK
}

data class EntityOccurrence(
    val modality: Modality,
    val surface: String,
    val box: List<Int>? = null,
    val step: Int? = null,
    val source: String = ""
)

data class Entity(
    val id: String,
    val type: String,
    val value: String,
    val canonical: String,
    val placeholder: String,
    val confidence: Float,
    val createdAt: Long
)

data class EntityCandidate(
    val type: String,
    val value: String,
    val modality: Modality,
    val box: List<Int>? = null,
    val step: Int? = null,
    val confidence: Float = 1.0f,
    val source: String = ""
)
