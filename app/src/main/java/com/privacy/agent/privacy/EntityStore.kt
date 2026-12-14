package com.privacy.agent.privacy

import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/**
 * Phase 0 entity registry: one stable id + placeholder per (type, canonical value)
 * inside a session, with occurrences recorded per modality.
 *
 * This class does not touch the existing PrivacyKVStore yet; it is the tested
 * core that the pipeline will dual-write to in the next phase.
 */
class EntityStore(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    private var sessionId: String = ""
    private var nextEntityNumber: Int = 1

    private val entitiesById = linkedMapOf<String, Entity>()
    private val entityIdByKey = hashMapOf<String, String>()
    private val entityIdByPlaceholder = linkedMapOf<String, String>()
    private val occurrencesById = linkedMapOf<String, MutableList<EntityOccurrence>>()
    private val counters = mutableMapOf<String, Int>()

    fun newSession(): String {
        sessionId = UUID.randomUUID().toString()
        entitiesById.clear()
        entityIdByKey.clear()
        entityIdByPlaceholder.clear()
        occurrencesById.clear()
        counters.clear()
        nextEntityNumber = 1
        return sessionId
    }

    fun currentSessionId(): String = sessionId

    fun observe(candidate: EntityCandidate): Entity {
        if (sessionId.isBlank()) newSession()
        val value = candidate.value.trim()
        require(value.isNotEmpty()) { "entity value must not be blank" }
        val type = candidate.type.trim().ifBlank { "other" }
        val canonical = normalize(value)
        require(canonical.isNotEmpty()) { "entity value has no canonical form: $value" }

        val existing = findExact(type, canonical)
            ?: findFuzzy(type, canonical)
            ?: create(type, value, canonical, candidate.confidence)

        recordOccurrence(existing.id, candidate, value)
        return existing
    }

    fun find(value: String, type: String? = null): Entity? {
        val canonical = normalize(value)
        if (canonical.isEmpty()) return null
        if (type != null) {
            findExact(type, canonical)?.let { return it }
            return findFuzzy(type, canonical)
        }
        return entitiesById.values.firstOrNull { it.canonical == canonical }
    }

    fun byId(id: String): Entity? = entitiesById[id]

    fun placeholderOf(id: String): String? = entitiesById[id]?.placeholder

    fun entities(): List<Entity> = entitiesById.values.toList()

    fun occurrences(id: String): List<EntityOccurrence> =
        occurrencesById[id]?.toList().orEmpty()

    fun resolve(text: String): String {
        if (text.isEmpty() || entityIdByPlaceholder.isEmpty()) return text
        var result = text
        entityIdByPlaceholder.keys
            .sortedByDescending { it.length }
            .forEach { placeholder ->
                val id = entityIdByPlaceholder[placeholder] ?: return@forEach
                val entity = entitiesById[id] ?: return@forEach
                result = result.replace(placeholder, entity.value)
            }
        return result
    }

    fun eraseSession() {
        newSession()
    }

    private fun create(type: String, value: String, canonical: String, confidence: Float): Entity {
        val id = "E_" + nextEntityNumber.toString().padStart(4, '0')
        nextEntityNumber += 1
        val placeholder = allocatePlaceholder(type)
        val entity = Entity(
            id = id,
            type = type,
            value = value,
            canonical = canonical,
            placeholder = placeholder,
            confidence = confidence,
            createdAt = clock()
        )
        entitiesById[id] = entity
        entityIdByKey[key(type, canonical)] = id
        entityIdByPlaceholder[placeholder] = id
        return entity
    }

    private fun findExact(type: String, canonical: String): Entity? {
        val id = entityIdByKey[key(type, canonical)] ?: return null
        return entitiesById[id]
    }

    private fun findFuzzy(type: String, canonical: String): Entity? {
        if (canonical.length < 3 || type.startsWith("visual:")) return null
        val maxDistance = max(1, canonical.length / 5)
        return entitiesById.values
            .asSequence()
            .filter { it.type == type }
            .filter { abs(it.canonical.length - canonical.length) <= maxDistance }
            .map { it to similarity(it.canonical, canonical) }
            .filter { it.second >= 0.85 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun recordOccurrence(id: String, candidate: EntityCandidate, surface: String) {
        val list = occurrencesById.getOrPut(id) { mutableListOf() }
        val occurrence = EntityOccurrence(
            modality = candidate.modality,
            surface = surface,
            box = candidate.box,
            step = candidate.step,
            source = candidate.source
        )
        if (list.none { it == occurrence }) list += occurrence
    }

    private fun allocatePlaceholder(type: String): String {
        val prefix = placeholderPrefix(type)
        val next = (counters[prefix] ?: 0) + 1
        counters[prefix] = next
        return "${prefix}_$next"
    }

    private fun key(type: String, canonical: String): String = "$type\u0000$canonical"

    companion object {
        private val DROPPED = " \t\n\r-—_·，,：:；;.".toSet()

        fun placeholderPrefix(type: String): String = when (type.lowercase()) {
            "phone" -> "PHONE"
            "name" -> "NAME"
            "address" -> "ADDRESS"
            "email" -> "EMAIL"
            "idcard", "id_card" -> "ID_CARD"
            "bankcard", "bank_card" -> "BANK_CARD"
            "code" -> "CODE"
            "order" -> "ORDER"
            "account" -> "ACCOUNT"
            "financial" -> "FINANCIAL"
            "text_block", "text" -> "TEXT"
            "sensitive" -> "SENSITIVE"
            "visual" -> "VISUAL"
            "medical" -> "MEDICAL"
            else -> type.uppercase().replace('-', '_').take(20)
        }

        fun normalize(value: String): String {
            val builder = StringBuilder(value.length)
            value.forEach { raw ->
                val ch = when (raw) {
                    in '０'..'９' -> '0' + (raw - '０')
                    else -> raw
                }
                if (ch in DROPPED) return@forEach
                builder.append(ch.lowercaseChar())
            }
            return builder.toString()
        }

        fun similarity(a: String, b: String): Double {
            if (a == b) return 1.0
            val longest = max(a.length, b.length)
            if (longest == 0) return 1.0
            return 1.0 - levenshtein(a, b).toDouble() / longest
        }

        private fun levenshtein(a: String, b: String): Int {
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            var previous = IntArray(b.length + 1) { it }
            var current = IntArray(b.length + 1)
            for (i in 1..a.length) {
                current[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] = minOf(
                        current[j - 1] + 1,
                        previous[j] + 1,
                        previous[j - 1] + cost
                    )
                }
                val swap = previous
                previous = current
                current = swap
            }
            return previous[b.length]
        }
    }
}
