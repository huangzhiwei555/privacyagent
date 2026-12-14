package com.privacy.agent.privacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.privacy.agent.ocr.OCRResult

class PrivacyProcessor(private val context: Context) {

    data class PrivacyResult(
        val redactedOcrResults: List<OCRResult>,
        val maskedRegions: List<MaskedRegion>,
        val processedScreenshot: Bitmap,
        val privacyBoundingBoxes: List<RectF>,
        val imageDetections: List<HaSYoloDetector.DetectionResult> = emptyList(),
        val visualRegions: List<MaskedRegion> = emptyList(),
        val primitiveRegions: List<MaskedRegion> = emptyList(),
        val textBlockBindings: Map<String, String> = emptyMap(),
        val semanticTextModelAudit: String = "",
        val textModelStatus: String = "",
        val imageModelStatus: String = "",
        val fallbackReason: String = ""
    )

    private data class RulePassItem(
        val ocr: OCRResult,
        val id: String,
        val ruleRedactedText: String,
        val ruleRegions: List<MaskedRegion>
    )

    private val kvStore = PrivacyKVStore(context)
    private val ruleRedactor = RuleBasedRedactor(kvStore)
    private val hasTextRedactor = HaSTextRedactor(context, kvStore)
    private val hasYoloDetector = HaSYoloDetector(context)
    private val entityStore = EntityStore()
    private val entityStoreEnabled = context
        .getSharedPreferences("privacy_agent", Context.MODE_PRIVATE)
        .getBoolean("entity_store_enabled", false)

    private var sessionId: String = ""
    private var textBlockCounter = 0

    fun initModels(
        onProgress: ((String) -> Unit)? = null,
        shouldAbort: () -> Boolean = { false }
    ) {
        if (shouldAbort()) return
        onProgress?.invoke("初始化图像隐私检测模型...")
        val imageOk = hasYoloDetector.init()
        if (shouldAbort()) return
        onProgress?.invoke(
            if (imageOk) "图像模型加载成功"
            else "图像模型不可用(${hasYoloDetector.lastError})，使用Mock"
        )

        onProgress?.invoke("初始化文本脱敏模型...")
        val textOk = hasTextRedactor.init()
        if (shouldAbort()) return
        onProgress?.invoke(
            if (textOk) "文本模型加载成功"
            else "文本模型不可用(${hasTextRedactor.lastError})，使用规则引擎"
        )
    }

    fun process(ocrResults: List<OCRResult>, screenshot: Bitmap, step: Int? = null): PrivacyResult {
        val allRegions = mutableListOf<MaskedRegion>()
        val visualTextBlocks = mutableListOf<MaskedRegion>()
        val textBlockBindings = linkedMapOf<String, String>()
        val allPrivacyBoxes = mutableListOf<RectF>()
        textBlockCounter = 0

        val rulePassItems = ocrResults.mapIndexed { index, ocr ->
            val (ruleRedacted, ruleRegions) = if (isUiFieldLabelOnly(ocr.text)) {
                ocr.text to emptyList()
            } else {
                ruleRedactor.redact(ocr.text, ocr.boundingBox, sessionId)
            }
            allRegions.addAll(ruleRegions)
            RulePassItem(
                ocr = ocr,
                id = "r$index",
                ruleRedactedText = ruleRedacted,
                ruleRegions = ruleRegions
            )
        }

        val contextPassItems = rulePassItems.map { item ->
            val (contextRedacted, contextRegions) = redactSeparatedContextValue(item, ocrResults)
            if (contextRegions.isEmpty()) {
                item
            } else {
                allRegions.addAll(contextRegions)
                RulePassItem(
                    ocr = item.ocr,
                    id = item.id,
                    ruleRedactedText = contextRedacted,
                    ruleRegions = item.ruleRegions + contextRegions
                )
            }
        }

        val semanticInputs = contextPassItems.map { item ->
            HaSTextRedactor.SemanticInput(
                id = item.id,
                text = item.ruleRedactedText,
                boundingBox = item.ocr.boundingBox
            )
        }
        val semanticResults = hasTextRedactor.redactSemanticBatch(semanticInputs, sessionId)

        val refinedPrimitiveRegions = refineRegionBoxes(allRegions, ocrResults, screenshot)
        allRegions.clear()
        allRegions.addAll(refinedPrimitiveRegions)

        val initialRedactedResults = contextPassItems.map { item ->
            val semanticResult = semanticResults[item.id]
            val text = semanticResult?.redactedText ?: item.ruleRedactedText
            val semanticRegions = semanticResult?.regions.orEmpty()
            allRegions.addAll(semanticRegions)

            if ((item.ruleRegions + semanticRegions).isNotEmpty()) {
                textBlockCounter++
                val blockPlaceholder = PlaceholderFormatter.allocate("text_block")
                textBlockBindings[blockPlaceholder] = enrichWithNearbyLabel(text, item.ocr, ocrResults)
                visualTextBlocks += MaskedRegion(
                    originalText = text,
                    placeholder = blockPlaceholder,
                    category = "text_block",
                    boundingBox = item.ocr.boundingBox
                )
                item.ocr.copy(text = blockPlaceholder)
            } else {
                item.ocr.copy(text = text)
            }
        }

        val redactedResults = initialRedactedResults.map { ocr ->
            if (PlaceholderFormatter.isTextBlockPlaceholder(ocr.text)) {
                return@map ocr
            }

            val sanitizedText = sanitizeWithPrimitiveRegions(ocr.text, allRegions)
            if (sanitizedText != ocr.text) {
                textBlockCounter++
                val blockPlaceholder = PlaceholderFormatter.allocate("text_block")
                textBlockBindings[blockPlaceholder] = enrichWithNearbyLabel(sanitizedText, ocr, ocrResults)
                visualTextBlocks += MaskedRegion(
                    originalText = sanitizedText,
                    placeholder = blockPlaceholder,
                    category = "text_block",
                    boundingBox = ocr.boundingBox
                )
                ocr.copy(text = blockPlaceholder)
            } else {
                ocr
            }
        }

        visualTextBlocks.forEach { region ->
            region.boundingBox?.let { allPrivacyBoxes.add(it) }
        }

        val imageDetections = hasYoloDetector.detectPrivacyRegions(screenshot)
        val visualRegions = imageDetections.map { detection ->
            val placeholder = PlaceholderFormatter.allocate("visual")
            val region = MaskedRegion(
                originalText = detection.className,
                placeholder = placeholder,
                category = "visual:${detection.className}",
                boundingBox = detection.box
            )
            kvStore.put(placeholder, detection.className, "visual", "yolo")
            region
        }
        allPrivacyBoxes.addAll(imageDetections.map { it.box })

        val processedScreenshot = if (imageDetections.isNotEmpty()) {
            hasYoloDetector.maskRegions(
                screenshot.copy(screenshot.config ?: Bitmap.Config.ARGB_8888, true),
                imageDetections.map { it.box }
            )
        } else {
            screenshot
        }

        if (entityStoreEnabled) {
            observeEntities(allRegions, visualRegions, step)
        }

        return PrivacyResult(
            redactedOcrResults = redactedResults,
            maskedRegions = visualTextBlocks,
            processedScreenshot = processedScreenshot,
            privacyBoundingBoxes = allPrivacyBoxes,
            imageDetections = imageDetections,
            visualRegions = visualRegions,
            primitiveRegions = allRegions,
            textBlockBindings = textBlockBindings,
            semanticTextModelAudit = hasTextRedactor.lastBatchAudit,
            textModelStatus = if (hasTextRedactor.isUsingModel()) "llama.cpp" else "rule_context_fallback",
            imageModelStatus = if (hasYoloDetector.isUsingModel()) "onnx" else "disabled_or_unavailable",
            fallbackReason = buildFallbackReason()
        )
    }

    fun restoreText(text: String): String = kvStore.restore(text, sessionId)

    fun redactTaskText(text: String): Pair<String, List<MaskedRegion>> {
        val (ruleRedacted, ruleRegions) = ruleRedactor.redact(text, null, sessionId)
        val (semanticRedacted, semanticRegions) = hasTextRedactor.redactSemantic(
            text = ruleRedacted,
            boundingBox = null,
            sessionId = sessionId
        )
        return semanticRedacted to (ruleRegions + semanticRegions)
    }

    private fun sanitizeWithPrimitiveRegions(text: String, regions: List<MaskedRegion>): String {
        var sanitized = text
        regions.sortedByDescending { it.originalText.length }.forEach { region ->
            if (region.originalText.isNotEmpty()) {
                sanitized = sanitized.replace(region.originalText, region.placeholder)
            }
        }
        return sanitized
    }

    private fun redactSeparatedContextValue(
        item: RulePassItem,
        ocrResults: List<OCRResult>
    ): Pair<String, List<MaskedRegion>> {
        if (item.ruleRegions.isNotEmpty()) return item.ruleRedactedText to emptyList()
        if (isUiFieldLabelOnly(item.ocr.text)) return item.ruleRedactedText to emptyList()
        val category = nearbyLabelCategory(item.ocr, ocrResults) ?: return item.ruleRedactedText to emptyList()
        val value = item.ocr.text.trim()
        if (!shouldRedactSeparatedValue(category, value)) return item.ruleRedactedText to emptyList()

        val placeholder = kvStore.lookupPlaceholder(value, category, sessionId)
            ?: PlaceholderFormatter.allocate(category)
        val region = MaskedRegion(
            originalText = value,
            placeholder = placeholder,
            category = category,
            boundingBox = item.ocr.boundingBox
        )
        kvStore.store(region, sessionId)
        return placeholder to listOf(region)
    }

    private fun enrichWithNearbyLabel(text: String, ocr: OCRResult, ocrResults: List<OCRResult>): String {
        val normalized = text.replace("\n", " ").replace(Regex("""\s+"""), " ").trim()
        if (normalized.isBlank()) return text
        if (containsFieldLabel(normalized)) return normalized
        val label = nearbyLabelText(ocr, ocrResults) ?: return normalized
        return "$label: $normalized"
    }

    private fun nearbyLabelCategory(target: OCRResult, ocrResults: List<OCRResult>): String? {
        val label = nearbyLabelText(target, ocrResults) ?: return null
        return when {
            label.contains("姓名") || label.contains("名字") || label.contains("联系人") || label.contains("收货人") -> "name"
            label.contains("地址") || label.contains("住址") -> "address"
            label.contains("手机号") || label.contains("手机") || label.contains("电话") -> "phone"
            label.contains("邮箱") -> "email"
            label.contains("身份证") -> "idcard"
            label.contains("银行卡") || label.contains("卡号") -> "bankcard"
            label.contains("验证码") || label.contains("取件码") || label.contains("提取码") -> "code"
            label.contains("订单") -> "order"
            label.contains("微信") || label.contains("QQ") || label.contains("账号") || label.contains("账户") -> "account"
            label.contains("金额") || label.contains("余额") || label.contains("价格") -> "financial"
            else -> null
        }
    }

    private fun nearbyLabelText(target: OCRResult, ocrResults: List<OCRResult>): String? {
        val targetBox = target.boundingBox
        return ocrResults
            .asSequence()
            .filter { it !== target }
            .mapNotNull { candidate ->
                val label = normalizeLabel(candidate.text) ?: return@mapNotNull null
                val box = candidate.boundingBox
                val verticalOverlap = overlapLength(targetBox.top, targetBox.bottom, box.top, box.bottom)
                val minHeight = minOf(targetBox.height(), box.height()).coerceAtLeast(1f)
                val sameRow = verticalOverlap / minHeight >= 0.35f
                val leftGap = targetBox.left - box.right
                val aboveGap = targetBox.top - box.bottom
                val score = when {
                    sameRow && leftGap >= -24f && leftGap <= 420f -> leftGap.coerceAtLeast(0f)
                    aboveGap >= 0f && aboveGap <= 80f &&
                        kotlin.math.abs(box.centerX() - targetBox.centerX()) <= 220f -> 1000f + aboveGap
                    else -> return@mapNotNull null
                }
                label to score
            }
            .minByOrNull { it.second }
            ?.first
    }

    private fun normalizeLabel(text: String): String? {
        val normalized = text.replace(Regex("""\s+"""), "").trim().trimEnd(':', '：')
        if (normalized.isBlank() || normalized.length > 12) return null
        return when {
            normalized.contains("姓名") -> "姓名"
            normalized.contains("名字") -> "姓名"
            normalized.contains("手机号") -> "手机号"
            normalized == "手机" || normalized.contains("联系电话") || normalized == "电话" -> "手机号"
            normalized.contains("邮箱") -> "邮箱"
            normalized.contains("身份证") -> "身份证"
            normalized.contains("银行卡") || normalized.contains("卡号") -> "银行卡"
            normalized.contains("验证码") -> "验证码"
            normalized.contains("取件码") -> "取件码"
            normalized.contains("提取码") -> "提取码"
            normalized.contains("订单号") || normalized.contains("订单编号") || normalized == "订单" -> "订单号"
            normalized.contains("微信号") || normalized == "微信" -> "微信号"
            normalized == "QQ" || normalized.contains("QQ号") -> "QQ号"
            normalized.contains("账号") || normalized.contains("账户") -> "账号"
            normalized.contains("金额") -> "金额"
            normalized.contains("余额") -> "余额"
            normalized.contains("价格") -> "价格"
            normalized.contains("家庭地址") || normalized.contains("收货地址") ||
                normalized == "地址" || normalized == "住址" -> "地址"
            normalized.contains("紧急联系人") -> "紧急联系人"
            else -> null
        }
    }

    private fun containsFieldLabel(text: String): Boolean {
        return listOf("姓名", "名字", "手机号", "手机", "电话", "邮箱", "身份证", "地址", "住址", "联系人")
            .any { text.contains(it, ignoreCase = true) }
    }

    private fun shouldRedactSeparatedValue(category: String, value: String): Boolean {
        if (isUiFieldLabelOnly(value)) return false
        return when (category) {
            "name" -> value.matches(Regex("""[\u4e00-\u9fa5·]{2,8}"""))
            "address" -> value.length in 2..90 && value.any { it in '\u4e00'..'\u9fa5' }
            "phone" -> value.filter { it.isDigit() }.matches(Regex("""1[3-9]\d{9}"""))
            "email" -> value.matches(Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"""))
            "idcard" -> value.matches(Regex("""\d{17}[\dXx]"""))
            "bankcard" -> value.filter { it.isDigit() }.length in 16..19
            "code" -> value.matches(Regex("""[A-Za-z0-9]{4,8}"""))
            "order" -> value.matches(Regex("""[A-Za-z0-9_-]{8,32}"""))
            "account" -> value.matches(Regex("""[A-Za-z][A-Za-z0-9_\-]{4,30}""")) ||
                value.matches(Regex("""[1-9]\d{4,12}"""))
            "financial" -> value.contains(Regex("""[￥¥]?\s*\d+(?:\.\d+)?"""))
            else -> false
        }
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
        return normalized in fieldLabels ||
            (normalized.startsWith("请输入") && normalized.length <= 14)
    }

    fun newSession() {
        sessionId = kvStore.newSession()
        entityStore.newSession()
        PlaceholderFormatter.reset()
        ruleRedactor.reset()
        hasTextRedactor.reset()
    }

    fun entitySnapshot(): List<Entity> =
        if (entityStoreEnabled) entityStore.entities() else emptyList()

    private fun observeEntities(
        regions: List<MaskedRegion>,
        visualRegions: List<MaskedRegion>,
        step: Int?
    ) {
        regions.forEach { region ->
            val value = region.originalText.trim()
            if (value.isEmpty()) return@forEach
            entityStore.observe(
                EntityCandidate(
                    type = region.category,
                    value = value,
                    modality = Modality.OCR,
                    box = region.boundingBox?.let(::boxList),
                    step = step,
                    source = "pipeline"
                )
            )
        }
        visualRegions.forEach { region ->
            val className = region.category.removePrefix("visual:")
            if (className.isEmpty()) return@forEach
            entityStore.observe(
                EntityCandidate(
                    type = "visual:$className",
                    value = className,
                    modality = Modality.VISION,
                    box = region.boundingBox?.let(::boxList),
                    step = step,
                    source = "yolo"
                )
            )
        }
    }

    private fun boxList(box: android.graphics.RectF): List<Int> = listOf(
        box.left.toInt(),
        box.top.toInt(),
        box.right.toInt(),
        box.bottom.toInt()
    )

    fun clearSession() {
        newSession()
    }

    private fun overlapLength(aStart: Float, aEnd: Float, bStart: Float, bEnd: Float): Float {
        return (minOf(aEnd, bEnd) - maxOf(aStart, bStart)).coerceAtLeast(0f)
    }

    private fun refineRegionBoxes(
        regions: List<MaskedRegion>,
        ocrResults: List<OCRResult>,
        screenshot: Bitmap
    ): List<MaskedRegion> {
        if (regions.isEmpty()) return regions

        return regions.map { region ->
            val original = region.originalText.trim()
            if (original.isEmpty()) return@map region

            val candidate = ocrResults
                .asSequence()
                .mapNotNull { ocr ->
                    val range = findRange(ocr.text, original) ?: return@mapNotNull null
                    val area = ocr.boundingBox.width() * ocr.boundingBox.height()
                    ocr to (range to area)
                }
                .filter { (_, rangeAndArea) ->
                    val area = rangeAndArea.second
                    val current = region.boundingBox
                    val currentArea = current?.let { it.width() * it.height() } ?: Float.MAX_VALUE
                    current == null || area < currentArea * 0.85f
                }
                .minWithOrNull(
                    compareBy<Pair<OCRResult, Pair<IntRange, Float>>> { it.second.second }
                        .thenBy { it.first.text.length }
                )

            if (candidate == null) {
                region
            } else {
                val ocr = candidate.first
                val range = candidate.second.first
                val pixelBox = PixelTextLocator.locate(
                    bitmap = screenshot,
                    parent = ocr.boundingBox,
                    text = ocr.text,
                    range = range,
                    placeholder = region.placeholder
                )
                val refinedBox = pixelBox ?: TextRegionLocator.locate(
                    parent = ocr.boundingBox,
                    text = ocr.text,
                    range = range,
                    placeholder = region.placeholder
                )
                region.copy(boundingBox = refinedBox ?: region.boundingBox)
            }
        }
    }

    private fun findRange(text: String, needle: String): IntRange? {
        val exact = text.indexOf(needle)
        if (exact >= 0) return exact until exact + needle.length

        val compactText = text.filterNot { it.isWhitespace() }
        val compactNeedle = needle.filterNot { it.isWhitespace() }
        if (compactNeedle.isEmpty()) return null

        val compactIndex = compactText.indexOf(compactNeedle)
        if (compactIndex < 0) return null

        var compactPos = 0
        var start = -1
        var end = -1
        text.forEachIndexed { index, ch ->
            if (!ch.isWhitespace()) {
                if (compactPos == compactIndex) start = index
                if (compactPos == compactIndex + compactNeedle.length - 1) end = index + 1
                compactPos++
            }
        }
        return if (start >= 0 && end > start) start until end else null
    }

    fun getModelStatus(): String {
        val textStatus = if (hasTextRedactor.isUsingModel()) "llama.cpp模型" else "规则引擎"
        val imageStatus = if (hasYoloDetector.isUsingModel()) "ONNX模型" else "不可用/已关闭"
        return "文本脱敏: $textStatus, 图像检测: $imageStatus"
    }

    fun close() {
        hasTextRedactor.release()
        hasYoloDetector.release()
        kvStore.close()
    }

    private fun buildFallbackReason(): String {
        val reasons = mutableListOf<String>()
        if (!hasTextRedactor.isUsingModel()) {
            reasons += "text=${hasTextRedactor.lastError ?: "model_not_loaded"}"
        }
        if (!hasYoloDetector.isUsingModel()) {
            reasons += "image=${hasYoloDetector.lastError ?: "model_not_loaded"}"
        }
        return reasons.joinToString("; ")
    }
}
