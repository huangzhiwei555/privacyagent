package com.privacy.agent.cloud

import kotlin.math.abs

class AutoGlmActionParser {
    fun parse(
        content: String,
        promptTokens: Int,
        completionTokens: Int
    ): AgentResponse? {
        val parts = splitAutoGlmContent(content)
        val action = parts.action.trim()

        if (action.startsWith("finish", ignoreCase = true)) {
            val args = parseFunctionArgs(action, "finish")
            val message = args["message"]
                ?: extractFinishMessage(action)
                ?: parts.thinking.ifBlank { content.trim() }
            return AgentResponse(
                actionType = "finish",
                reasoning = parts.thinking.ifBlank { message },
                parsedAction = action,
                isTaskComplete = true,
                rawResponse = content.trim().ifBlank { formatFinishRaw(message) },
                promptTokens = promptTokens,
                completionTokens = completionTokens
            )
        }

        if (!action.startsWith("do", ignoreCase = true)) return null

        val args = parseFunctionArgs(action, "do")
        val openAction = args["action"] ?: return null
        val actionType = normalizeOpenAutoGlmAction(openAction)
        val element = parseIntPair(args["element"])
        val start = parseIntPair(args["start"])
        val end = parseIntPair(args["end"])
        val direction = args["direction"] ?: inferDirection(start, end)
        val message = args["message"] ?: args["instruction"] ?: parts.thinking
        val thinking = parts.thinking.takeIf { it.isNotBlank() }
        val inputText = args["text"]?.takeIf { it.isNotBlank() }
        val appName = args["app"]?.takeIf { it.isNotBlank() }

        if (actionType == "input" && inputText == null) {
            val fallbackAction = if (element != null || start != null) "tap" else "wait"
            return AgentResponse(
                actionType = fallbackAction,
                targetCoords = element ?: start,
                coordinateSpace = if (element != null || start != null) "normalized_1000" else "screen",
                reasoning = thinking ?: "AutoGLM 返回了缺少 text 的 Type 动作，已降级为 $fallbackAction。",
                parsedAction = action,
                rawResponse = content.trim().ifBlank { action },
                promptTokens = promptTokens,
                completionTokens = completionTokens
            )
        }

        if (actionType.requiresCoordinates() && element == null && start == null) {
            return AgentResponse(
                actionType = "wait",
                coordinateSpace = "screen",
                reasoning = thinking ?: "AutoGLM 返回了缺少 [x,y] 坐标的 $openAction 动作，已降级为 wait。",
                parsedAction = action,
                rawResponse = content.trim().ifBlank { action },
                promptTokens = promptTokens,
                completionTokens = completionTokens
            )
        }

        return AgentResponse(
            actionType = actionType,
            targetCoords = element ?: start,
            coordinateSpace = if (element != null || start != null) "normalized_1000" else "screen",
            inputText = inputText,
            appName = appName,
            swipeDirection = direction,
            reasoning = thinking ?: message.takeIf { it.isNotBlank() },
            parsedAction = action,
            isTaskComplete = actionType == "finish",
            rawResponse = content.trim().ifBlank { action },
            promptTokens = promptTokens,
            completionTokens = completionTokens
        )
    }

    private data class AutoGlmParts(val thinking: String, val action: String)

    private fun splitAutoGlmContent(content: String): AutoGlmParts {
        fun cleanThinking(text: String): String =
            text.replace("<think>", "")
                .replace("</think>", "")
                .replace("<answer>", "")
                .trim()

        val finishIndex = content.indexOf("finish(message=", ignoreCase = true)
        if (finishIndex >= 0) {
            return AutoGlmParts(
                thinking = cleanThinking(content.substring(0, finishIndex)),
                action = trimAnswerSuffix(content.substring(finishIndex))
            )
        }

        val doIndex = content.indexOf("do(action=", ignoreCase = true)
        if (doIndex >= 0) {
            return AutoGlmParts(
                thinking = cleanThinking(content.substring(0, doIndex)),
                action = trimAnswerSuffix(content.substring(doIndex))
            )
        }

        val answerRegex = Regex("""<answer>(.*?)</answer>""", RegexOption.DOT_MATCHES_ALL)
        val match = answerRegex.find(content)
        if (match != null) {
            val thinking = content.substring(0, match.range.first)
            return AutoGlmParts(cleanThinking(thinking), match.groupValues[1].trim())
        }

        return AutoGlmParts("", content.trim())
    }

    private fun trimAnswerSuffix(text: String): String {
        return text.substringBefore("</answer>")
            .trim()
            .trim('`')
            .trim()
    }

    private fun extractFinishMessage(text: String): String? {
        val functionStart = text.indexOf("finish(", ignoreCase = true)
        if (functionStart < 0) return null
        val messageStart = text.indexOf("message", functionStart, ignoreCase = true)
        if (messageStart < 0) return null
        val equals = text.indexOf('=', messageStart)
        if (equals < 0) return null

        var index = equals + 1
        while (index < text.length && text[index].isWhitespace()) index++
        if (index >= text.length) return null

        val quote = text[index]
        if (quote != '"' && quote != '\'') return null
        index++

        val message = StringBuilder()
        var escaped = false
        while (index < text.length) {
            val ch = text[index++]
            if (escaped) {
                message.append(ch)
                escaped = false
                continue
            }
            when {
                ch == '\\' -> escaped = true
                ch == quote && isLikelyFinishMessageTerminator(text, index) -> {
                    return message.toString().trim().takeIf { it.isNotBlank() }
                }
                else -> message.append(ch)
            }
        }

        return message.toString().trim().takeIf { it.isNotBlank() }
    }

    private fun isLikelyFinishMessageTerminator(text: String, indexAfterQuote: Int): Boolean {
        val suffix = text.substring(indexAfterQuote)
        if (suffix.isBlank()) return true
        val trimmedStart = suffix.trimStart()
        if (trimmedStart.startsWith(")") || trimmedStart.startsWith(",")) return true
        return suffix.startsWith("\n\n") || suffix.startsWith("\r\n\r\n")
    }

    private fun formatFinishRaw(message: String): String {
        val escaped = message.replace("\\", "\\\\").replace("\"", "\\\"")
        return "finish(message=\"$escaped\")"
    }

    private fun parseFunctionArgs(text: String, functionName: String): Map<String, String> {
        val start = text.indexOf("$functionName(", ignoreCase = true)
        if (start < 0) return emptyMap()
        val open = text.indexOf('(', start)
        val close = findMatchingParen(text, open)
        if (open < 0 || close <= open) return emptyMap()
        return parseNamedArgs(text.substring(open + 1, close))
    }

    private fun findMatchingParen(text: String, openIndex: Int): Int {
        if (openIndex < 0) return -1
        var depth = 0
        var inString = false
        var quote = '\u0000'
        var escaped = false
        for (i in openIndex until text.length) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    inString = true
                    quote = ch
                }
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun parseNamedArgs(argsText: String): Map<String, String> {
        val args = linkedMapOf<String, String>()
        var index = 0
        while (index < argsText.length) {
            while (index < argsText.length && (argsText[index].isWhitespace() || argsText[index] == ',')) index++
            val keyStart = index
            while (index < argsText.length && (argsText[index].isLetterOrDigit() || argsText[index] == '_')) index++
            val key = argsText.substring(keyStart, index).trim()
            while (index < argsText.length && argsText[index].isWhitespace()) index++
            if (key.isEmpty() || index >= argsText.length || argsText[index] != '=') break
            index++
            while (index < argsText.length && argsText[index].isWhitespace()) index++
            val valueStart = index
            val value = when {
                index < argsText.length && (argsText[index] == '"' || argsText[index] == '\'') -> {
                    val quote = argsText[index++]
                    val sb = StringBuilder()
                    var escaped = false
                    while (index < argsText.length) {
                        val ch = argsText[index++]
                        if (escaped) {
                            sb.append(ch)
                            escaped = false
                        } else if (ch == '\\') {
                            escaped = true
                        } else if (ch == quote) {
                            if (isLikelyClosingQuote(argsText, index)) {
                                break
                            }
                            sb.append(ch)
                        } else {
                            sb.append(ch)
                        }
                    }
                    sb.toString()
                }
                index < argsText.length && argsText[index] == '[' -> {
                    var depth = 0
                    while (index < argsText.length) {
                        val ch = argsText[index++]
                        if (ch == '[') depth++
                        if (ch == ']') {
                            depth--
                            if (depth == 0) break
                        }
                    }
                    argsText.substring(valueStart, index).trim()
                }
                else -> {
                    while (index < argsText.length && argsText[index] != ',') index++
                    argsText.substring(valueStart, index).trim()
                }
            }
            args[key] = value
        }
        return args
    }

    private fun isLikelyClosingQuote(text: String, indexAfterQuote: Int): Boolean {
        var index = indexAfterQuote
        while (index < text.length && text[index].isWhitespace()) index++
        return index >= text.length || text[index] == ','
    }

    private fun parseIntPair(value: String?): Pair<Int, Int>? {
        if (value.isNullOrBlank()) return null
        val numbers = Regex("""-?\d+""").findAll(value).mapNotNull { it.value.toIntOrNull() }.toList()
        return if (numbers.size >= 2) numbers[0] to numbers[1] else null
    }

    private fun inferDirection(start: Pair<Int, Int>?, end: Pair<Int, Int>?): String? {
        if (start == null || end == null) return null
        val dx = end.first - start.first
        val dy = end.second - start.second
        return if (abs(dx) > abs(dy)) {
            if (dx > 0) "right" else "left"
        } else {
            if (dy > 0) "down" else "up"
        }
    }

    private fun normalizeOpenAutoGlmAction(action: String): String {
        return when (action.trim().lowercase()) {
            "tap" -> "tap"
            "type", "type_name" -> "input"
            "swipe" -> "swipe"
            "back" -> "back"
            "home" -> "home"
            "launch" -> "launch"
            "wait" -> "wait"
            "double tap" -> "double_tap"
            "long press", "longpress" -> "long_press"
            "note", "call_api", "take_over", "interact" -> "finish"
            else -> "wait"
        }
    }

    private fun String.requiresCoordinates(): Boolean {
        return this in setOf("tap", "double_tap", "long_press", "swipe")
    }
}
