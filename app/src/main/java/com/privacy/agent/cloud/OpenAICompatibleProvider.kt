package com.privacy.agent.cloud

import android.graphics.Bitmap
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.privacy.agent.model.ModelRequestOptions
import com.privacy.agent.prompt.PromptFewShot
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

open class OpenAICompatibleProvider(
    baseUrl: String = DEFAULT_LOCAL_URL,
    override val model: String = DEFAULT_LOCAL_MODEL,
    protected val options: ModelRequestOptions = ModelRequestOptions(),
    protected val route: ModelRequestRoute = ModelRequestRoute.resolve(
        apiProviderId = "custom",
        baseUrl = baseUrl,
        options = options
    ),
    private val parser: ModelResponseParser = ModelResponseParser(),
    private val coordinateMapper: CoordinateMapper = CoordinateMapper()
) : ModelProvider {
    companion object {
        const val DEFAULT_LOCAL_URL = "http://localhost:11434/v1/chat/completions"
        const val DEFAULT_LOCAL_MODEL = "qwen2.5-vl:7b"
        const val DASHSCOPE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
        const val DASHSCOPE_MODEL = "qwen2.5-vl-72b-instruct"
        const val DEEPSEEK_URL = "https://api.deepseek.com/chat/completions"
        const val DEEPSEEK_MODEL = "deepseek-v4-flash"

        fun normalizeServerUrl(rawUrl: String): String {
            val input = rawUrl.trim()
            require(input.isNotEmpty()) { "服务地址不能为空" }

            val withScheme = if (input.startsWith("http://") || input.startsWith("https://")) {
                input
            } else {
                "http://$input"
            }

            val parsed = withScheme.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("服务地址格式错误: $rawUrl")

            val host = parsed.host.lowercase()
            if (parsed.scheme == "http" && !isAllowedCleartextHost(host)) {
                throw IllegalArgumentException("HTTP URL is only allowed for localhost or private LAN hosts. Use HTTPS for public model APIs: $rawUrl")
            }
            val path = parsed.encodedPath.trimEnd('/')
            val normalizedPath = when {
                host == "api.deepseek.com" && (path.isEmpty() || path == "/" || path == "/v1" || path == "/v1/chat/completions") -> {
                    "/chat/completions"
                }
                path.endsWith("/chat/completions") || path == "/chat/completions" -> path
                path.isEmpty() || path == "/" -> {
                    if (host.contains("dashscope.aliyuncs.com")) {
                        "/compatible-mode/v1/chat/completions"
                    } else {
                        "/v1/chat/completions"
                    }
                }
                path.endsWith("/v1") -> "$path/chat/completions"
                path.endsWith("/v4") -> "$path/chat/completions"
                path.endsWith("/compatible-mode") -> "$path/v1/chat/completions"
                else -> path
            }

            return parsed.newBuilder()
                .encodedPath(normalizedPath)
                .build()
                .toString()
        }

        fun isAllowedCleartextHost(host: String): Boolean {
            val normalized = host.trim().lowercase().removeSurrounding("[", "]")
            if (normalized == "localhost" || normalized == "::1") return true

            val parts = normalized.split(".")
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false

            return when {
                octets[0] == 10 -> true
                octets[0] == 127 -> true
                octets[0] == 169 && octets[1] == 254 -> true
                octets[0] == 172 && octets[1] in 16..31 -> true
                octets[0] == 192 && octets[1] == 168 -> true
                else -> false
            }
        }
    }

    override val endpointUrl: String = normalizeServerUrl(baseUrl)

    private val client = OkHttpClient.Builder()
        .retryOnConnectionFailure(true)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

    final override var lastDebugInput: String = ""
        private set

    final override var lastDebugOutput: String = ""
        private set

    override suspend fun sendAndGetAction(
        maskBitmap: Bitmap,
        taskPrompt: String,
        apiKey: String
    ): AgentResponse = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val localMaskImageUrl = if (
            route.useLocalOpenAiCompatibleFormat &&
            route.sendVisionInput &&
            isLoopbackModelHost()
        ) {
            MaskImageHttpServer.publish(maskBitmap)
        } else {
            null
        }
        // Only encode the mask when it will actually be sent. Text-only routes and
        // loopback routes that fetch the image over HTTP do not need a base64 payload.
        val needBase64Image = route.sendVisionInput && localMaskImageUrl == null
        val encodedImage = if (needBase64Image) {
            bitmapToBase64(maskBitmap)
        } else {
            EncodedModelImage(
                base64 = "",
                mimeType = "application/octet-stream",
                originalWidth = maskBitmap.width,
                originalHeight = maskBitmap.height,
                sentWidth = maskBitmap.width,
                sentHeight = maskBitmap.height,
                scaleX = 1f,
                scaleY = 1f
            )
        }
        val jsonRequest = buildChatRequest(
            encodedImage = encodedImage,
            promptForModel = taskPrompt,
            apiKey = apiKey,
            localMaskImageUrl = localMaskImageUrl,
            stream = false
        )

        val response = try {
            executeJsonRequestWithRetry(jsonRequest, retryCount = 1)
        } catch (jsonError: Exception) {
            if (route.useLocalOpenAiCompatibleFormat) {
                throw IOException(
                    "模型请求失败: json=${jsonError.message ?: jsonError.javaClass.simpleName}; " +
                        "local custom route skips stream retry",
                    jsonError
                )
            }
            val streamRequest = buildChatRequest(
                encodedImage = encodedImage,
                promptForModel = taskPrompt,
                apiKey = apiKey,
                localMaskImageUrl = localMaskImageUrl,
                stream = true
            )
            runCatching {
                executeStreamingRequestWithRetry(streamRequest, retryCount = 1)
            }.getOrElse { streamError ->
                throw IOException(
                    "模型请求失败: json=${jsonError.message ?: jsonError.javaClass.simpleName}; " +
                        "stream=${streamError.message ?: streamError.javaClass.simpleName}",
                    streamError
                )
            }
        }

        lastDebugOutput = parser.buildDebugOutput(response, options)
        coordinateMapper.mapToScreen(
            response,
            encodedImage,
            options.enableAutoGlmProtocol,
            options.coordinateSpace
        )
    }

    private fun buildChatRequest(
        encodedImage: EncodedModelImage,
        promptForModel: String,
        apiKey: String,
        localMaskImageUrl: String?,
        stream: Boolean
    ): Request {
        val requestBody = buildProviderRequestBody(
            encodedImage = encodedImage,
            promptForModel = promptForModel,
            localMaskImageUrl = localMaskImageUrl,
            stream = stream
        )
        val requestBodyText = requestBody.toString()
        lastDebugInput = gson.toJson(
            mapOf(
                "record_type" to "model_request_input",
                "provider" to this::class.java.simpleName,
                "request_route" to route.label,
                "endpoint" to endpointUrl,
                "system_prompt" to systemPrompt,
                "image_payload" to if (route.sendVisionInput) {
                    mapOf(
                        "type" to "image_url",
                        "mime" to encodedImage.mimeType,
                        "original_size" to "${encodedImage.originalWidth}x${encodedImage.originalHeight}",
                        "sent_size" to "${encodedImage.sentWidth}x${encodedImage.sentHeight}",
                        "base64_chars" to encodedImage.base64.length,
                        "url" to MaskImageHttpServer.redactUrl(localMaskImageUrl),
                        "base64" to "omitted; see saved mask image for exact visual input"
                    )
                } else {
                    mapOf(
                        "type" to "not_sent",
                        "reason" to if (options.supportsVision) {
                            "request route is text-only"
                        } else {
                            "selected model config does not support vision"
                        }
                    )
                },
                "user_prompt" to promptForModel,
                "request_parameters" to mapOf(
                    "model" to model,
                    "max_tokens" to effectiveMaxTokens(),
                    "configured_max_tokens" to options.maxTokens,
                    "temperature" to options.temperature,
                    "top_p" to options.topP,
                    "frequency_penalty" to options.frequencyPenalty,
                    "supports_vision" to options.supportsVision,
                    "send_vision_input" to route.sendVisionInput,
                    "action_protocol" to actionProtocolLabel,
                    "stream" to stream,
                    "request_body_chars" to requestBodyText.length
                )
            )
        )

        val requestBuilder = Request.Builder()
            .url(endpointUrl)
            .addHeader("Content-Type", "application/json")
            .post(requestBodyText.toRequestBody("application/json".toMediaType()))

        if (apiKey.isNotBlank()) {
            requestBuilder.addHeader("Authorization", "Bearer $apiKey")
        }

        return beforeSendRequest(requestBuilder.build(), stream)
    }

    protected open fun buildProviderRequestBody(
        encodedImage: EncodedModelImage,
        promptForModel: String,
        localMaskImageUrl: String?,
        stream: Boolean
    ): JsonObject {
        val userContent: Any = if (route.sendVisionInput) {
            listOf(
                mapOf(
                    "type" to "image_url",
                    "image_url" to mapOf(
                        "url" to buildImageUrl(encodedImage, localMaskImageUrl)
                    )
                ),
                mapOf("type" to "text", "text" to promptForModel)
            )
        } else {
            promptForModel
        }

        return JsonObject().apply {
            addProperty("model", model)
            add(
                "messages",
                gson.toJsonTree(
                    listOf(
                        mapOf("role" to "system", "content" to systemPrompt),
                        mapOf("role" to "user", "content" to userContent)
                    )
                )
            )
            addProperty("max_tokens", effectiveMaxTokens())
            addProperty("temperature", options.temperature)
            addProperty("top_p", options.topP)
            addProperty("frequency_penalty", options.frequencyPenalty)
            addProperty("stream", stream)
            if (route.provider == ModelRequestRoute.ProviderFamily.DEEPSEEK) {
                add("response_format", gson.toJsonTree(mapOf("type" to "json_object")))
            }
        }
    }

    protected open fun buildImageUrl(
        encodedImage: EncodedModelImage,
        localMaskImageUrl: String? = null
    ): String {
        return localMaskImageUrl ?: "data:${encodedImage.mimeType};base64,${encodedImage.base64}"
    }

    private fun isLoopbackModelHost(): Boolean {
        val host = runCatching { endpointUrl.toHttpUrlOrNull()?.host?.lowercase() }.getOrNull() ?: return false
        return host == "localhost" || host == "127.0.0.1" || host == "::1"
    }

    protected open fun beforeSendRequest(request: Request, stream: Boolean): Request = request

    private fun effectiveMaxTokens(): Int {
        return options.maxTokens
    }

    private suspend fun executeJsonRequestWithRetry(request: Request, retryCount: Int): AgentResponse {
        coroutineContext.ensureActive()
        var lastError: IOException? = null
        for (attempt in 0..retryCount) {
            coroutineContext.ensureActive()
            try {
                return executeCall(request) { body ->
                    parser.parseResponse(body)
                }
            } catch (e: IOException) {
                lastError = e
                if (attempt == retryCount) {
                    throw IOException(
                        "网络请求失败: ${request.url} (${e.message ?: "unexpected end of stream"})",
                        e
                    )
                }
            }
        }
        throw IOException("网络请求失败: ${request.url}", lastError)
    }

    private suspend fun executeStreamingRequestWithRetry(request: Request, retryCount: Int): AgentResponse {
        coroutineContext.ensureActive()
        var lastError: IOException? = null
        for (attempt in 0..retryCount) {
            coroutineContext.ensureActive()
            try {
                return executeCall(request) { body ->
                    parser.parseStreamingOrJsonResponse(body)
                }
            } catch (e: IOException) {
                lastError = e
                if (attempt == retryCount) {
                    throw IOException(
                        "网络请求失败: ${request.url} (${e.message ?: "unexpected end of stream"})",
                        e
                    )
                }
            }
        }
        throw IOException("网络请求失败: ${request.url}", lastError)
    }

    private suspend fun executeCall(
        request: Request,
        parseBody: (String) -> AgentResponse
    ): AgentResponse = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        try {
            call.execute().use { response ->
                val body = response.body?.string() ?: throw RuntimeException("模型返回为空")
                if (!response.isSuccessful) {
                    throw RuntimeException("API错误 ${response.code}: $body")
                }
                if (cont.isActive) {
                    cont.resume(parseBody(body))
                }
            }
        } catch (e: IOException) {
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        } catch (e: RuntimeException) {
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        }
    }

    private fun bitmapToBase64(bitmap: Bitmap): EncodedModelImage {
        val prepared = prepareBitmapForRequest(bitmap)
        val stream = ByteArrayOutputStream()
        val format = if (route.useLocalOpenAiCompatibleFormat) {
            Bitmap.CompressFormat.JPEG
        } else {
            Bitmap.CompressFormat.PNG
        }
        val quality = if (route.useLocalOpenAiCompatibleFormat) 82 else 100
        prepared.bitmap.compress(format, quality, stream)
        if (prepared.bitmap !== bitmap) {
            prepared.bitmap.recycle()
        }
        val mimeType = if (route.useLocalOpenAiCompatibleFormat) "image/jpeg" else "image/png"
        return EncodedModelImage(
            base64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP),
            mimeType = mimeType,
            originalWidth = bitmap.width,
            originalHeight = bitmap.height,
            sentWidth = prepared.width,
            sentHeight = prepared.height,
            scaleX = prepared.width.toFloat() / bitmap.width.coerceAtLeast(1),
            scaleY = prepared.height.toFloat() / bitmap.height.coerceAtLeast(1)
        )
    }

    private data class PreparedBitmap(
        val bitmap: Bitmap,
        val width: Int,
        val height: Int
    )

    private fun prepareBitmapForRequest(bitmap: Bitmap): PreparedBitmap {
        if (!route.useLocalOpenAiCompatibleFormat) {
            return PreparedBitmap(bitmap, bitmap.width, bitmap.height)
        }
        val maxSide = 1280
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) {
            return PreparedBitmap(bitmap, bitmap.width, bitmap.height)
        }
        val scale = maxSide.toFloat() / longest
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return PreparedBitmap(
            bitmap = Bitmap.createScaledBitmap(bitmap, width, height, true),
            width = width,
            height = height
        )
    }

    protected open val systemPrompt: String
        get() = when {
            options.enableAutoGlmProtocol -> autoGlmSystemPrompt
            options.supportsVision -> genericVisionJsonActionSystemPrompt
            else -> textOnlyJsonActionSystemPrompt
        }

    private val actionProtocolLabel: String
        get() = when {
            route.protocol == ModelRequestRoute.ActionProtocol.AUTO_GLM -> "autoglm"
            options.supportsVision -> "json_vision"
            else -> "json_text"
        }

    private val autoGlmSystemPrompt = """
你是手机操作智能体。请根据当前屏幕、任务目标、历史步骤和已知上下文，只决定下一步动作。
每次只能输出一个动作；执行后系统会重新截图并再次询问你，不要一次性输出多步操作。
敏感信息已替换为占位符；需要引用或输入时，必须原样使用占位符，不要猜测真实值。
如果任务要求分析、识别、总结、返回字段计划，或明确要求不要操作，请使用 finish(message="...") 返回结果，不要执行 Tap/Type 等动作。

输出格式：
<think>{think}</think>
<answer>{action}</answer>

action 只能是一行，使用以下格式之一：
- do(action="Launch", app="应用名")
- do(action="Tap", element=[x,y])
- do(action="Type", text="xxx")
- do(action="Type", element=[x,y], text="xxx")
- do(action="Swipe", start=[x1,y1], end=[x2,y2])
- do(action="Back")
- do(action="Home")
- do(action="Wait", duration="1 seconds")
- finish(message="xxx")

坐标使用 0-1000 相对坐标系。
界面上下文中的 e1/e2/e8 等 id 只是阅读标签，不能作为 element 参数；element 必须写成 [x,y]。
""".trimIndent() + "\n\n" + PromptFewShot.renderAutoGlm()

    private val genericVisionJsonActionSystemPrompt = """
You are a mobile UI automation agent for Android. You will receive a privacy-masked screenshot and text context.
Decide exactly one next action. The app will execute it, take a new screenshot, and ask again.
Sensitive values have been replaced by placeholders. Never infer, reveal, or invent plaintext private values.
When sensitive content must be typed or quoted, use the placeholder exactly as provided.

Output format:
Return exactly one JSON object. Do not use Markdown. Do not add extra text before or after JSON.

Action schema:
- Tap a point:
  {"action":"tap","x":100,"y":200,"reasoning":"why this point should be tapped"}
- Double tap a point:
  {"action":"double_tap","x":100,"y":200,"reasoning":"why double tap is needed"}
- Long press a point:
  {"action":"long_press","x":100,"y":200,"reasoning":"why long press is needed"}
- Type into the currently focused input:
  {"action":"input","text":"PLACEHOLDER_OR_TEXT","reasoning":"why this text should be entered"}
- Tap an input and then type:
  {"action":"input","x":100,"y":200,"text":"PLACEHOLDER_OR_TEXT","reasoning":"why this field should be filled"}
- Swipe from an area in one direction:
  {"action":"swipe","x":500,"y":800,"direction":"up","reasoning":"why scrolling is needed"}
- Go back:
  {"action":"back","reasoning":"why back is needed"}
- Go home:
  {"action":"home","reasoning":"why home is needed"}
- Launch an app:
  {"action":"launch","app":"app name","reasoning":"why this app should be opened"}
- Wait briefly:
  {"action":"wait","reasoning":"what you are waiting for"}
- Finish the task:
  {"action":"finish","message":"final result or reason","reasoning":"why the task is complete"}

Coordinate rules:
- x and y are pixel coordinates in the screenshot you receive.
- Choose the center of the target UI element when possible.
- For swipe, x/y is the start point; direction must be one of: up, down, left, right.

Decision rules:
- Use only one action per response.
- Prefer visible UI evidence from the masked screenshot and provided OCR/UI context.
- If the task is read-only or analysis-only, use finish with the answer.
- If you cannot safely continue, use finish with a short reason.
""".trimIndent() + "\n\n" + PromptFewShot.renderJson()

    private val textOnlyJsonActionSystemPrompt = """
You are a mobile UI automation agent for Android. You will receive text-only observations: task goal, OCR text, UI elements, bounds, privacy placeholders, and recent actions.
You will not receive an image. Decide exactly one next action from the text context.
Sensitive values have been replaced by placeholders. Never infer, reveal, or invent plaintext private values.
When sensitive content must be typed or quoted, use the placeholder exactly as provided.

Output format:
Return exactly one JSON object. Do not use Markdown. Do not add extra text before or after JSON.

Action schema:
- Tap a UI element or screen point:
  {"action":"tap","x":100,"y":200,"reasoning":"why this element should be tapped"}
- Double tap a UI element or screen point:
  {"action":"double_tap","x":100,"y":200,"reasoning":"why double tap is needed"}
- Long press a UI element or screen point:
  {"action":"long_press","x":100,"y":200,"reasoning":"why long press is needed"}
- Type into the currently focused input:
  {"action":"input","text":"PLACEHOLDER_OR_TEXT","reasoning":"why this text should be entered"}
- Tap an input and then type:
  {"action":"input","x":100,"y":200,"text":"PLACEHOLDER_OR_TEXT","reasoning":"why this field should be filled"}
- Swipe from an area in one direction:
  {"action":"swipe","x":500,"y":800,"direction":"up","reasoning":"why scrolling is needed"}
- Go back:
  {"action":"back","reasoning":"why back is needed"}
- Go home:
  {"action":"home","reasoning":"why home is needed"}
- Launch an app:
  {"action":"launch","app":"app name","reasoning":"why this app should be opened"}
- Wait briefly:
  {"action":"wait","reasoning":"what you are waiting for"}
- Finish the task:
  {"action":"finish","message":"final result or reason","reasoning":"why the task is complete"}

Coordinate rules:
- x and y are Android screen pixel coordinates.
- Use the center of the provided element bounds: centerX=(left+right)/2, centerY=(top+bottom)/2.
- If only OCR bounds are available, use the center of the OCR box.
- For swipe, x/y is the start point; direction must be one of: up, down, left, right.

Decision rules:
- Use only one action per response.
- Base actions only on provided OCR/UI text and bounds.
- Do not tap guessed locations when no bound or reliable target exists; use wait, back, launch, or finish with a reason.
- If the task is read-only or analysis-only, use finish with the answer.
""".trimIndent() + "\n\n" + PromptFewShot.renderJson()
}
