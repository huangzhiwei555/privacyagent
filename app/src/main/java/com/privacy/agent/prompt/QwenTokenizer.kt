package com.privacy.agent.prompt

import com.google.gson.JsonParser
import java.io.File
import java.text.Normalizer

/**
 * Exact tokenizer for the Qwen family (Qwen2 / Qwen2.5 / Qwen3): ByteLevel BPE
 * with the Qwen cl100k-style pre-tokenization regex, loading a HuggingFace
 * `tokenizer.json` (vocab + merges + Split/ByteLevel pre-tokenizer).
 *
 * Used by prompt-budget tests/tools only; the Android runtime never loads it.
 * Special added tokens (e.g. `<|endoftext|>`) are not interpreted here because
 * decision prompts never contain them; plain text is tokenized exactly like
 * the reference BPE implementation.
 */
class QwenTokenizer private constructor(
    private val idByToken: Map<String, Int>,
    private val mergeRanks: Map<String, Int>
) {
    private val pretokenizeRegex = Regex(
        """(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\r\n\p{L}\p{N}]?\p{L}+|\p{N}| ?[^\s\p{L}\p{N}]+[\r\n]*|\s*[\r\n]+|\s+(?!\S)|\s+"""
    )
    private val byteToUnicode: CharArray = buildByteToUnicode()

    fun encode(text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val ids = ArrayList<Int>()
        var cursor = 0
        pretokenizeRegex.findAll(normalized).forEach { match ->
            if (match.range.first > cursor) {
                // Defensive: tokenize any uncovered gap as one piece.
                encodePiece(normalized.substring(cursor, match.range.first), ids)
            }
            encodePiece(match.value, ids)
            cursor = match.range.last + 1
        }
        if (cursor < normalized.length) {
            encodePiece(normalized.substring(cursor), ids)
        }
        return ids
    }

    fun countTokens(text: String): Int = encode(text).size

    private fun encodePiece(piece: String, ids: MutableList<Int>) {
        if (piece.isEmpty()) return
        val token = byteLevelEncode(piece)
        for (symbol in bpe(token)) {
            val id = idByToken[symbol]
                ?: throw IllegalStateException("Token not found in Qwen vocabulary: ${symbol.take(40)}")
            ids.add(id)
        }
    }

    private fun byteLevelEncode(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            sb.append(byteToUnicode[b.toInt() and 0xFF])
        }
        return sb.toString()
    }

    private fun bpe(token: String): List<String> {
        if (token.length <= 1) return listOf(token)
        var parts = token.map { it.toString() }
        while (parts.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIndex = -1
            for (i in 0 until parts.size - 1) {
                val rank = mergeRanks[parts[i] + " " + parts[i + 1]]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestIndex = i
                }
            }
            if (bestIndex < 0) break
            val merged = parts[bestIndex] + parts[bestIndex + 1]
            val next = ArrayList<String>(parts.size - 1)
            var i = 0
            while (i < parts.size) {
                if (i == bestIndex) {
                    next.add(merged)
                    i += 2
                } else {
                    next.add(parts[i])
                    i += 1
                }
            }
            parts = next
        }
        return parts
    }

    companion object {
        fun load(file: File): QwenTokenizer {
            val root = JsonParser.parseString(file.readText(Charsets.UTF_8)).asJsonObject
            val model = root.getAsJsonObject("model")
            val vocab = HashMap<String, Int>(160_000)
            model.getAsJsonObject("vocab").entrySet().forEach { (token, id) ->
                vocab[token] = id.asInt
            }
            val mergesArray = model.getAsJsonArray("merges")
            val mergeRanks = HashMap<String, Int>(mergesArray.size() * 2)
            mergesArray.forEachIndexed { rank, element ->
                mergeRanks[element.asString] = rank
            }
            return QwenTokenizer(vocab, mergeRanks)
        }

        private fun buildByteToUnicode(): CharArray {
            val direct = BooleanArray(256)
            val chars = ArrayList<Char>(256)
            for (b in 33..126) { direct[b] = true; chars.add(b.toChar()) }
            for (b in 161..172) { direct[b] = true; chars.add(b.toChar()) }
            for (b in 174..255) { direct[b] = true; chars.add(b.toChar()) }
            var extra = 0
            val table = CharArray(256)
            var charIndex = 0
            for (b in 0..255) {
                if (direct[b]) {
                    table[b] = chars[charIndex++]
                } else {
                    table[b] = (256 + extra).toChar()
                    extra++
                }
            }
            return table
        }
    }
}
