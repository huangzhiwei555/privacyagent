package com.privacy.agent.privacy

import android.content.Context
import android.graphics.RectF
import android.util.Log
import com.google.gson.GsonBuilder
import com.privacy.agent.BuildConfig
import com.privacy.agent.llama.LlamaInference

/**
 * Optional semantic privacy redactor backed by a local llama.cpp GGUF model.
 *
 * The rule redactor still handles deterministic numeric identifiers first.
 * This class is only for semantic cases such as names, addresses and other
 * sensitive phrases. If the model is disabled or fails to load, it returns no
 * extra regions instead of running a second heuristic rule set.
 */
class HaSTextRedactor(private val context: Context, private val kvStore: PrivacyKVStore) {

    companion object {
        private const val TAG = "HaSText"
        private const val PREFS_NAME = "privacy_agent"
        private const val PREF_ENABLE_LLAMA_TEXT_MODEL = "enable_llama_text_model"
        private const val MODEL_ASSET = "HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf"
        private const val N_CTX = 384
        private const val N_THREADS = 2
        private const val MAX_TOKENS = 24
        private const val MAX_SEMANTIC_INPUT_CHARS = 180
        private const val MAX_SEMANTIC_CALLS_PER_SESSION = 32
        private const val MAX_BATCH_ITEMS = 24
        private const val MAX_BATCH_CHARS = 1600
        private const val MAX_BATCH_TOKENS = 256
        private const val GENERATE_TIMEOUT_MS = 30_000L

        private val generateExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

        private val PRIVACY_SIGNAL_REGEX = Regex(
            "(姓名|名字|手机|手机号|电话|号码|身份证|地址|住址|收货|联系人|银行卡|卡号|邮箱|email|微信|QQ|账号|账户|密码|验证码|订单|快递)",
            RegexOption.IGNORE_CASE
        )
        private val RAW_IDENTIFIER_REGEX = Regex("""(@|\d{3,}|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})""")
    }

    private var llama: LlamaInference? = null
    private var isModelLoaded = false
    private var semanticCallsThisSession = 0
    private val auditJson = GsonBuilder()
        .disableHtmlEscaping()
        .setPrettyPrinting()
        .create()

    var lastError: String? = null
        private set

    var lastBatchAudit: String = ""
        private set

    data class SemanticInput(
        val id: String,
        val text: String,
        val boundingBox: RectF? = null
    )

    data class SemanticBatchResult(
        val redactedText: String,
        val regions: List<MaskedRegion>
    )

    fun init(): Boolean {
        val enabled = context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_ENABLE_LLAMA_TEXT_MODEL, true)

        if (!enabled) {
            lastError = "disabled by model config"
            isModelLoaded = false
            Log.i(TAG, "text model disabled by model config")
            return false
        }

        return try {
            Log.i(TAG, "loading text model asset=$MODEL_ASSET ctx=$N_CTX threads=$N_THREADS")
            llama = LlamaInference(context)
            isModelLoaded = llama!!.load(
                modelAssetPath = MODEL_ASSET,
                nCtx = N_CTX,
                nThreads = N_THREADS
            )
            lastError = if (isModelLoaded) null else llama?.lastError ?: "unknown load failure"
            Log.i(TAG, "text model loaded=$isModelLoaded error=$lastError")
            isModelLoaded
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "text model load exception: $lastError", e)
            isModelLoaded = false
            false
        }
    }

    fun redactSemantic(
        text: String,
        boundingBox: RectF? = null,
        sessionId: String? = null
    ): Pair<String, List<MaskedRegion>> {
        val inference = llama
        if (!isModelLoaded || inference == null || text.isBlank()) {
            return Pair(text, emptyList())
        }

        val compactText = normalizeInput(text)
        if (!shouldRunSemanticModel(compactText)) {
            return Pair(text, emptyList())
        }

        return try {
            semanticCallsThisSession++
            val prompt = buildPrompt(compactText)
            Log.i(TAG, "semantic candidate chars=${compactText.length} calls=$semanticCallsThisSession")
            val output = generateBounded(inference, prompt, MAX_TOKENS)
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "semantic output=$output")
            } else {
                Log.i(TAG, "semantic output chars=${output.length}")
            }
            if (output.startsWith("[ERROR]")) {
                lastError = output
                Log.e(TAG, "semantic model error: $output")
                return Pair(text, emptyList())
            }
            extractRedactions(text, output, boundingBox, sessionId)
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "semantic redact exception: $lastError", e)
            Pair(text, emptyList())
        }
    }

    fun redactSemanticBatch(
        items: List<SemanticInput>,
        sessionId: String? = null
    ): Map<String, SemanticBatchResult> {
        val inference = llama
        lastBatchAudit = buildBatchAudit(
            status = "skipped",
            reason = when {
                !isModelLoaded || inference == null -> "model_not_loaded"
                items.isEmpty() -> "empty_items"
                else -> "not_evaluated"
            },
            inputItems = items
        )
        if (!isModelLoaded || inference == null || items.isEmpty()) {
            return emptyMap()
        }
        if (semanticCallsThisSession >= MAX_SEMANTIC_CALLS_PER_SESSION) {
            Log.i(TAG, "semantic batch skipped: session budget exhausted")
            lastBatchAudit = buildBatchAudit(
                status = "skipped",
                reason = "session_budget_exhausted",
                inputItems = items
            )
            return emptyMap()
        }

        val candidates = selectBatchCandidates(items)
        if (candidates.isEmpty()) {
            lastBatchAudit = buildBatchAudit(
                status = "skipped",
                reason = "no_candidate_after_filter",
                inputItems = items,
                candidates = candidates
            )
            return emptyMap()
        }

        return try {
            semanticCallsThisSession++
            val prompt = buildBatchPrompt(candidates)
            Log.i(TAG, "semantic batch items=${candidates.size} chars=${prompt.length} calls=$semanticCallsThisSession")
            val output = generateBounded(inference, prompt, MAX_BATCH_TOKENS)
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "semantic batch output=${output.take(500)}")
            } else {
                Log.i(TAG, "semantic batch output chars=${output.length}")
            }
            if (output.startsWith("[ERROR]")) {
                lastError = output
                Log.e(TAG, "semantic batch model error: $output")
                lastBatchAudit = buildBatchAudit(
                    status = "model_error",
                    reason = output,
                    inputItems = items,
                    candidates = candidates,
                    prompt = prompt,
                    rawOutput = output
                )
                return emptyMap()
            }

            val outputById = parseBatchOutput(output)
            val result = candidates.mapNotNull { item ->
                val modelText = outputById[item.id] ?: return@mapNotNull null
                val (redacted, regions) = extractRedactions(
                    item.text,
                    modelText,
                    item.boundingBox,
                    sessionId
                )
                if (regions.isEmpty()) {
                    null
                } else {
                    item.id to SemanticBatchResult(redacted, regions)
                }
            }.toMap()
            lastBatchAudit = buildBatchAudit(
                status = "completed",
                reason = null,
                inputItems = items,
                candidates = candidates,
                prompt = prompt,
                rawOutput = output,
                parsedOutput = outputById,
                result = result
            )
            result
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "semantic batch exception: $lastError", e)
            lastBatchAudit = buildBatchAudit(
                status = "exception",
                reason = lastError,
                inputItems = items,
                candidates = candidates
            )
            emptyMap()
        }
    }

    private fun buildPrompt(text: String): String {
        return "Redact private info with [NAME], [ADDRESS], [SENSITIVE]. Keep other text unchanged.\nText: $text\nOutput:"
    }

    private fun buildBatchPrompt(items: List<SemanticInput>): String = buildString {
        appendLine("Redact private info with [NAME], [ADDRESS], [SENSITIVE].")
        appendLine("Keep non-private text unchanged.")
        appendLine("Return one line per item exactly as: id<TAB>redacted_text")
        appendLine("Items:")
        items.forEach { item ->
            appendLine("${item.id}\t${item.text}")
        }
        appendLine("Output:")
    }

    private fun normalizeInput(text: String): String {
        return text.replace(Regex("""\s+"""), " ").trim()
    }

    private fun shouldRunSemanticModel(text: String): Boolean {
        if (text.isBlank()) return false
        if (isUiFieldLabelOnly(text)) {
            Log.i(TAG, "semantic skipped: ui field label text=${text.take(40)}")
            return false
        }
        if (semanticCallsThisSession >= MAX_SEMANTIC_CALLS_PER_SESSION) {
            Log.i(TAG, "semantic skipped: session budget exhausted")
            return false
        }
        if (text.length > MAX_SEMANTIC_INPUT_CHARS) {
            Log.i(TAG, "semantic skipped: input too long chars=${text.length}")
            return false
        }
        val hasSignal = PRIVACY_SIGNAL_REGEX.containsMatchIn(text) || RAW_IDENTIFIER_REGEX.containsMatchIn(text)
        val hasCjkCandidate = text.contains(Regex("""[\u4e00-\u9fa5·]{2,8}"""))
        if (!hasSignal && !hasCjkCandidate) {
            Log.i(TAG, "semantic skipped: no privacy signal text=${text.take(40)}")
        }
        return hasSignal || hasCjkCandidate
    }

    private fun isUiFieldLabelOnly(text: String): Boolean {
        val normalized = text
            .replace(Regex("""\s+"""), "")
            .trim()
            .trimEnd(':', '：')
        if (normalized.isBlank()) return true

        val fieldLabels = setOf(
            "姓名", "名字", "手机号", "手机", "电话", "联系电话",
            "邮箱", "电子邮箱", "身份证", "身份证号", "地址", "详细地址",
            "家庭地址", "收货地址", "住址", "备注", "备注信息",
            "紧急联系人", "联系人", "请输入姓名", "请输入手机号",
            "请输入详细地址", "请输入备注信息", "银行卡", "银行卡尾号", "卡号",
            "验证码", "取件码", "提取码", "订单号", "订单编号", "金额",
            "余额", "价格", "微信号", "微信", "QQ", "QQ号", "账号", "账户"
        )
        if (normalized in fieldLabels) return true

        return normalized.startsWith("请输入") && normalized.length <= 14
    }

    private fun selectBatchCandidates(items: List<SemanticInput>): List<SemanticInput> {
        val selected = mutableListOf<SemanticInput>()
        var totalChars = 0
        for (item in items) {
            if (selected.size >= MAX_BATCH_ITEMS) break
            val compactText = normalizeInput(item.text)
            if (!shouldRunSemanticModel(compactText)) continue
            if (totalChars + compactText.length > MAX_BATCH_CHARS) break
            selected += item.copy(text = compactText)
            totalChars += compactText.length
        }
        return selected
    }

    private fun parseBatchOutput(output: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { line ->
                val tabIndex = line.indexOf('\t')
                val splitIndex = if (tabIndex >= 0) tabIndex else line.indexOf(':')
                if (splitIndex <= 0) return@forEach
                val id = line.substring(0, splitIndex)
                    .trim()
                    .trim('-', '*', '"', '\'')
                val text = line.substring(splitIndex + 1)
                    .trim()
                    .trim('"', '\'')
                if (id.isNotBlank() && text.isNotBlank()) {
                    result[id] = text
                }
            }
        return result
    }

    private fun buildBatchAudit(
        status: String,
        reason: String?,
        inputItems: List<SemanticInput>,
        candidates: List<SemanticInput> = emptyList(),
        prompt: String? = null,
        rawOutput: String? = null,
        parsedOutput: Map<String, String> = emptyMap(),
        result: Map<String, SemanticBatchResult> = emptyMap()
    ): String {
        return auditJson.toJson(mapOf(
            "record_type" to "隐私文本模型-批量语义脱敏",
            "status" to status,
            "reason" to reason,
            "model" to mapOf(
                "asset" to MODEL_ASSET,
                "ctx" to N_CTX,
                "threads" to N_THREADS,
                "max_tokens" to MAX_BATCH_TOKENS,
                "temperature" to 0.0f
            ),
            "输入-全部OCR文本候选" to inputItems.map { item ->
                mapOf(
                    "id" to item.id,
                    "text_len" to item.text.length,
                    "box" to boxList(item.boundingBox)
                )
            },
            "输入-进入文本模型的候选" to candidates.map { item ->
                mapOf(
                    "id" to item.id,
                    "text_len" to item.text.length,
                    "box" to boxList(item.boundingBox)
                )
            },
            "输入-完整Prompt" to if (BuildConfig.DEBUG) prompt else mapOf("chars" to (prompt?.length ?: 0)),
            "输出-模型原始输出" to if (BuildConfig.DEBUG) rawOutput else mapOf("chars" to (rawOutput?.length ?: 0)),
            "输出-按ID解析结果" to parsedOutput.mapValues { (_, value) ->
                mapOf("chars" to value.length)
            },
            "输出-合并文本回填结果" to result.map { (id, batchResult) ->
                mapOf(
                    "id" to id,
                    "redacted_text_len" to batchResult.redactedText.length,
                    "regions" to batchResult.regions.map { region ->
                        mapOf(
                            "category" to region.category,
                            "placeholder" to region.placeholder,
                            "box" to boxList(region.boundingBox)
                        )
                    }
                )
            }
        ))
    }

    private fun boxList(box: RectF?): List<Int>? {
        return if (box == null) null else listOf(
            box.left.toInt(),
            box.top.toInt(),
            box.right.toInt(),
            box.bottom.toInt()
        )
    }

    private fun extractRedactions(
        original: String,
        modelOutput: String,
        boundingBox: RectF?,
        sessionId: String?
    ): Pair<String, List<MaskedRegion>> {
        val placeholderRegex = Regex("""\[(NAME|ADDRESS|SENSITIVE)]""", RegexOption.IGNORE_CASE)
        val matches = placeholderRegex.findAll(modelOutput).toList()
        if (matches.isEmpty()) {
            return Pair(original, emptyList())
        }

        val regions = mutableListOf<MaskedRegion>()
        var result = modelOutput
        val parts = splitAroundPlaceholders(modelOutput, matches)

        matches.asReversed().forEachIndexed { reverseIndex, match ->
            val index = matches.lastIndex - reverseIndex
            val category = match.groupValues[1].lowercase()
            val originalRange = findOriginalRange(original, parts[index], parts[index + 1])
            if (originalRange != null) {
                val originalValue = original.substring(originalRange).trim()
                if (originalValue.isNotEmpty()) {
                    val placeholder = kvStore.lookupPlaceholder(originalValue, category, sessionId)
                        ?: PlaceholderFormatter.allocate(category)
                    val region = MaskedRegion(
                        originalText = originalValue,
                        placeholder = placeholder,
                        category = category,
                        boundingBox = subBox(boundingBox, original, originalRange, placeholder)
                    )
                    regions += region
                    kvStore.store(region, sessionId)
                    result = result.replaceRange(match.range, placeholder)
                }
            }
        }

        return Pair(result, regions)
    }

    private fun splitAroundPlaceholders(text: String, matches: List<MatchResult>): List<String> {
        val parts = mutableListOf<String>()
        var cursor = 0
        for (match in matches) {
            parts += text.substring(cursor, match.range.first)
            cursor = match.range.last + 1
        }
        parts += text.substring(cursor)
        return parts
    }

    private fun findOriginalRange(original: String, before: String, after: String): IntRange? {
        val beforeKey = before.takeLast(12)
        val afterKey = after.take(12)
        val start = if (beforeKey.isBlank()) {
            0
        } else {
            val idx = original.indexOf(beforeKey)
            if (idx < 0) return null
            idx + beforeKey.length
        }
        val end = if (afterKey.isBlank()) {
            original.length
        } else {
            val idx = original.indexOf(afterKey, start)
            if (idx < 0) return null
            idx
        }
        return if (start < end) start until end else null
    }

    private fun subBox(boundingBox: RectF?, text: String, range: IntRange, placeholder: String): RectF? {
        return TextRegionLocator.locate(boundingBox, text, range, placeholder)
    }

    private fun generateBounded(inference: LlamaInference, prompt: String, maxTokens: Int): String {
        val future = generateExecutor.submit<String> {
            inference.generate(prompt, maxTokens = maxTokens, temperature = 0.0f).trim()
        }
        return try {
            future.get(GENERATE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            lastError = "semantic inference timed out after ${GENERATE_TIMEOUT_MS}ms"
            "[ERROR] $lastError"
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            "[ERROR] $lastError"
        }
    }

    fun reset() {
        semanticCallsThisSession = 0
    }

    fun release() {
        llama?.release()
        llama = null
        isModelLoaded = false
    }

    fun isUsingModel(): Boolean = isModelLoaded
}
