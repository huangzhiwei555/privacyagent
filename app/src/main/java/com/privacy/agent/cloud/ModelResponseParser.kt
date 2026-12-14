package com.privacy.agent.cloud

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.privacy.agent.model.ModelRequestOptions
import java.io.StringReader

class ModelResponseParser(
    private val autoGlmActionParser: AutoGlmActionParser = AutoGlmActionParser()
) {
    private val gson = Gson()

    fun parseResponse(responseBody: String): AgentResponse {
        val json = JsonParser.parseString(responseBody).asJsonObject
        val choices = json.getAsJsonArray("choices")
        if (choices == null || choices.size() == 0) {
            return AgentResponse(
                actionType = "wait",
                reasoning = "模型返回空 choices，已降级为 wait",
                rawResponse = responseBody,
                promptTokens = json.getAsJsonObject("usage")?.get("prompt_tokens")?.asInt ?: 0,
                completionTokens = json.getAsJsonObject("usage")?.get("completion_tokens")?.asInt ?: 0
            )
        }
        val message = choices[0].asJsonObject.getAsJsonObject("message")
        val content = message.getStringOrNull("content").orEmpty()
        val reasoningContent = message.getStringOrNull("reasoning_content")
            ?: message.getStringOrNull("reasoning")
            ?: message.getStringOrNull("thinking")
        val fullContent = mergeReasoningAndAction(reasoningContent, content)

        val usage = json.getAsJsonObject("usage")
        val promptTokens = usage?.get("prompt_tokens")?.asInt ?: 0
        val completionTokens = usage?.get("completion_tokens")?.asInt ?: 0

        return parseRawModelContent(fullContent, promptTokens, completionTokens)
    }

    fun parseStreamingOrJsonResponse(responseBody: String): AgentResponse {
        val content = StringBuilder()
        var sawStreamLine = false
        var lastStreamTextKind: String? = null

        responseBody.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (!line.startsWith("data:")) return@forEach
            sawStreamLine = true
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]" || data.isBlank()) return@forEach

            val chunk = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull()
                ?: return@forEach
            val choices = chunk.getAsJsonArray("choices") ?: return@forEach
            if (choices.size() == 0) return@forEach
            val choice = choices[0].asJsonObject
            val payload = choice.getAsJsonObject("delta")
                ?: choice.getAsJsonObject("message")

            if (payload != null) {
                lastStreamTextKind = appendModelTextFields(payload, content, lastStreamTextKind)
            } else {
                choice.getStringOrNull("text")?.takeIf { it.isNotBlank() }?.let {
                    if (lastStreamTextKind != null && lastStreamTextKind != "content" && !content.endsWithLineBreak()) {
                        content.append('\n')
                    }
                    content.append(it)
                    lastStreamTextKind = "content"
                }
            }
        }

        if (!sawStreamLine) {
            return parseResponse(responseBody)
        }

        return parseRawModelContent(
            content = content.toString(),
            promptTokens = 0,
            completionTokens = 0
        )
    }

    fun buildDebugOutput(response: AgentResponse, options: ModelRequestOptions): String {
        return gson.toJson(
            mapOf(
                "record_type" to "model_response_output",
                "supports_vision" to options.supportsVision,
                "action_protocol" to if (options.enableAutoGlmProtocol) "autoglm" else "json",
                "assembled_model_text" to response.rawResponse.ifBlank { "empty assembled model text" },
                "open_autoglm_thinking" to response.reasoning.orEmpty(),
                "open_autoglm_answer" to response.parsedAction,
                "parsed" to mapOf(
                    "action_type" to response.actionType,
                    "target_coords" to response.targetCoords?.let { listOf(it.first, it.second) },
                    "coordinate_space" to response.coordinateSpace,
                    "input_text" to response.inputText,
                    "app_name" to response.appName,
                    "swipe_direction" to response.swipeDirection,
                    "is_task_complete" to response.isTaskComplete
                ),
                "usage" to mapOf(
                    "prompt_tokens" to response.promptTokens,
                    "completion_tokens" to response.completionTokens
                )
            )
        )
    }

    private fun appendModelTextFields(
        source: JsonObject,
        content: StringBuilder,
        previousKind: String?
    ): String? {
        var currentKind = previousKind
        source.getStringOrNull("reasoning_content")?.takeIf { it.isNotBlank() }?.let {
            if (currentKind != null && currentKind != "reasoning" && !content.endsWithLineBreak()) {
                content.append('\n')
            }
            content.append(it)
            currentKind = "reasoning"
        }
        source.getStringOrNull("reasoning")?.takeIf { it.isNotBlank() }?.let {
            if (currentKind != null && currentKind != "reasoning" && !content.endsWithLineBreak()) {
                content.append('\n')
            }
            content.append(it)
            currentKind = "reasoning"
        }
        source.getStringOrNull("thinking")?.takeIf { it.isNotBlank() }?.let {
            if (currentKind != null && currentKind != "reasoning" && !content.endsWithLineBreak()) {
                content.append('\n')
            }
            content.append(it)
            currentKind = "reasoning"
        }
        source.getStringOrNull("content")?.takeIf { it.isNotBlank() }?.let {
            if (currentKind != null && currentKind != "content" && !content.endsWithLineBreak()) {
                content.append('\n')
            }
            content.append(it)
            currentKind = "content"
        }
        return currentKind
    }

    private fun parseRawModelContent(
        content: String,
        promptTokens: Int,
        completionTokens: Int
    ): AgentResponse {
        autoGlmActionParser.parse(content, promptTokens, completionTokens)?.let { return it }

        val candidates = extractJsonCandidates(content)
        if (candidates.isEmpty()) {
            return AgentResponse(
                "finish",
                reasoning = content.ifBlank { "模型未返回动作。" },
                isTaskComplete = true,
                rawResponse = content,
                promptTokens = promptTokens,
                completionTokens = completionTokens
            )
        }

        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                val action = parseLenientObject(candidate)
                val type = action.getStringOrNull("type")
                val messageText = action.getStringOrNull("message")
                val actionType = when {
                    type.equals("finish", ignoreCase = true) -> "finish"
                    type.equals("wait", ignoreCase = true) -> "wait"
                    action.getStringOrNull("action").equals("analysis", ignoreCase = true) -> "finish"
                    else -> normalizeJsonAction(action.getStringOrNull("action") ?: "wait")
                }
                val x = action.getIntOrNull("x")
                val y = action.getIntOrNull("y")
                val inputText = action.getStringOrNull("text")?.takeIf { it.isNotEmpty() }
                val executableActionType = if (actionType == "input" && inputText == null) {
                    if (x != null && y != null) "tap" else "wait"
                } else {
                    actionType
                }
                val parserReason = if (actionType == "input" && inputText == null) {
                    if (x != null && y != null) {
                        "JSON input action omitted text; downgraded to tap so the field can be focused first."
                    } else {
                        "JSON input action omitted text and coordinates; downgraded to wait."
                    }
                } else {
                    null
                }
                return AgentResponse(
                    actionType = executableActionType,
                    targetCoords = if (x != null && y != null) x to y else null,
                    coordinateSpace = "sent_image",
                    inputText = inputText,
                    appName = action.getStringOrNull("app")?.takeIf { it.isNotEmpty() },
                    swipeDirection = action.getStringOrNull("direction")?.takeIf { it.isNotEmpty() },
                    reasoning = parserReason ?: messageText ?: action.getStringOrNull("reasoning"),
                    isTaskComplete = executableActionType == "finish",
                    rawResponse = content,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens
                )
            } catch (e: Exception) {
                lastError = e
            }
        }

        return AgentResponse(
            "finish",
            reasoning = "解析失败: ${lastError?.message ?: "动作 JSON 格式错误"}",
            isTaskComplete = true,
            rawResponse = content,
            promptTokens = promptTokens,
            completionTokens = completionTokens
        )
    }

    private fun mergeReasoningAndAction(reasoning: String?, content: String): String {
        val cleanedReasoning = reasoning?.trim().orEmpty()
        val cleanedContent = content.trim()
        if (cleanedReasoning.isBlank()) return cleanedContent
        if (cleanedContent.isBlank()) return cleanedReasoning
        return "$cleanedReasoning\n$cleanedContent"
    }

    private fun extractJsonCandidates(text: String): List<String> {
        val candidates = mutableListOf<String>()
        val codeBlockRegex = Regex("""```(?:json)?\s*\n?(.*?)\n?```""", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.findAll(text).forEach { match ->
            candidates += match.groupValues[1].trim()
        }

        candidates += findBalancedJsonObjects(text)

        val trimmed = text.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            candidates += trimmed
        }

        return candidates
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            .distinct()
    }

    private fun findBalancedJsonObjects(text: String): List<String> {
        val result = mutableListOf<String>()
        var start = -1
        var depth = 0
        var inString = false
        var quote = '\u0000'
        var escaped = false

        text.forEachIndexed { index, ch ->
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    inString = false
                }
                return@forEachIndexed
            }

            when (ch) {
                '"', '\'' -> {
                    inString = true
                    quote = ch
                }
                '{' -> {
                    if (depth == 0) start = index
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            result += text.substring(start, index + 1)
                            start = -1
                        }
                    }
                }
            }
        }
        return result
    }

    private fun normalizeJsonAction(action: String): String {
        return when (action.trim().lowercase()) {
            "tap", "click" -> "tap"
            "input", "type", "type_name" -> "input"
            "swipe", "scroll" -> "swipe"
            "back" -> "back"
            "home" -> "home"
            "launch" -> "launch"
            "finish", "done", "analysis" -> "finish"
            "wait" -> "wait"
            "double_tap", "double tap" -> "double_tap"
            "long_press", "long press" -> "long_press"
            else -> "wait"
        }
    }

    private fun parseLenientObject(json: String): JsonObject {
        val reader = JsonReader(StringReader(json)).apply {
            isLenient = true
        }
        return JsonParser.parseReader(reader).asJsonObject
    }

    private fun StringBuilder.endsWithLineBreak(): Boolean {
        return isNotEmpty() && (last() == '\n' || last() == '\r')
    }

    private fun JsonObject.getStringOrNull(name: String): String? {
        val value = get(name) ?: return null
        if (value.isJsonNull) return null
        return runCatching { value.asString.trim() }.getOrNull()
    }

    private fun JsonObject.getIntOrNull(name: String): Int? {
        val value = get(name) ?: return null
        if (value.isJsonNull) return null
        return runCatching { value.asInt }.getOrNull()
    }
}
