package com.privacy.agent.agent

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.privacy.agent.accessibility.PrivacyAgentAccessibilityService
import com.privacy.agent.action.AccessibilityActionSink
import com.privacy.agent.action.ActionExecutor
import com.privacy.agent.cloud.AgentResponse
import com.privacy.agent.cloud.CloudAgentAPI
import com.privacy.agent.context.PrivacyAgentProgram
import com.privacy.agent.eval.EvaluationHelper
import com.privacy.agent.model.AgentDecisionRequest
import com.privacy.agent.model.AgentModelProvider
import com.privacy.agent.model.ModelConfigRepository
import com.privacy.agent.model.ModelRequestOptions
import com.privacy.agent.model.OpenAICompatibleAgentModelProvider
import com.privacy.agent.ocr.OCRResult
import com.privacy.agent.perception.ScreenObserver
import com.privacy.agent.privacy.FillFieldCategory
import com.privacy.agent.privacy.PrivacyPipeline
import com.privacy.agent.privacy.MaskedRegion
import com.privacy.agent.privacy.PrivacyGatekeeper
import com.privacy.agent.prompt.PrivacyContextOrchestrator
import com.privacy.agent.storage.SessionStore
import com.privacy.agent.util.StepDataStore
import com.privacy.agent.util.AccessibilityUtils
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Agent主循环 —— 端云协同的核心编排器
 * 循环流程: 截屏 -> OCR -> 隐私脱敏 -> 掩码图生成 -> 云端决策 -> 执行动作
 * 每步保存截图、掩码图和定位诊断图用于毕设展示
 */
class AgentLoop(
    private val context: Context,
    baseUrl: String = CloudAgentAPI.DEFAULT_LOCAL_URL,
    private val model: String = CloudAgentAPI.DEFAULT_LOCAL_MODEL,
    private val homeOverlayMode: Boolean = false,
    private val splitTaskMode: Boolean = true,
    private val baselineExperimentMode: Boolean = false
) {

    enum class Status { IDLE, RUNNING, COMPLETED, ERROR }

    private val screenObserver = ScreenObserver(context)
    private val privacyPipeline = PrivacyPipeline(context).apply {
        baselineMode = baselineExperimentMode
    }
    private val privacyGatekeeper = PrivacyGatekeeper()
    private val activeModelProfile = ModelConfigRepository.getActiveProfile(context)
    private val requestOptions = ModelRequestOptions.fromPreferences(context)
    private val contextOrchestrator = PrivacyContextOrchestrator()
    private val prefs = context.getSharedPreferences("privacy_agent", Context.MODE_PRIVATE)
    private val strictOutboundGate = prefs.getBoolean(KEY_STRICT_OUTBOUND_GATE, true)
    private val modelProvider: AgentModelProvider = OpenAICompatibleAgentModelProvider(
        baseUrl = baseUrl,
        model = model,
        options = requestOptions,
        apiProviderId = activeModelProfile.apiProviderId
    )
    private val actionExecutor = ActionExecutor()
    private val agentProgram = PrivacyAgentProgram()
    private val evalHelper = EvaluationHelper()
    private val detailJson = GsonBuilder()
        .disableHtmlEscaping()
        .setPrettyPrinting()
        .create()

    private val _status = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = _status

    private val _logs = MutableStateFlow("")
    val logs: StateFlow<String> = _logs

    @Volatile
    private var isRunning = false
    @Volatile
    private var isPaused = false
    private var isReleased = false

    private data class RuntimeTask(
        val original: String,
        val redacted: String,
        val privacyRegions: List<MaskedRegion>
    )

    companion object {
        private const val TAG = "AgentLoop"
        private const val MAX_STEPS = 20
        private const val STEP_DELAY_MS = 1500L
        private const val MAX_CONSECUTIVE_WAITS = 3
        private const val HOME_PACKAGE_WAIT_TIMEOUT_MS = 3000L
        private const val HOME_SETTLE_DELAY_MS = 900L
        private const val KEY_STRICT_OUTBOUND_GATE = "strict_outbound_gate"
    }

    suspend fun executeTask(taskDescription: String) {
        val apiKey = activeModelProfile.apiKey
        isRunning = true
        _status.value = Status.RUNNING
        _logs.value = ""

        // 加载历史步骤索引（持久化）
        StepDataStore.load(context)

        coroutineScope {
            val homePrepareJob = if (homeOverlayMode) {
                launch {
                    log("[启动] 已开启回主界面悬浮执行：3秒后回到手机主界面开始执行")
                    updateProgressOverlay("3秒后回到手机主界面开始执行")
                    delayWithStopCheck(1000)
                    throwIfStopped()
                    updateProgressOverlay("2秒后回到手机主界面开始执行")
                    delayWithStopCheck(1000)
                    throwIfStopped()
                    updateProgressOverlay("1秒后回到手机主界面开始执行")
                    delayWithStopCheck(1000)
                    throwIfStopped()
                    val service = PrivacyAgentAccessibilityService.instance
                    val movedHome = service?.goHome() == true
                    log(
                        if (movedHome) "[启动] 已回到手机主界面，等待模型加载完成后截图"
                        else "[启动] 回到手机主界面失败，将在当前界面继续执行"
                    )
                    updateProgressOverlay(
                        if (movedHome) "已回到主界面，等待模型加载完成"
                        else "回主界面失败，等待初始化完成"
                    )
                    if (movedHome && service != null) {
                        val packageChanged = waitUntilLeavingPrivacyAgent(service)
                        delayWithStopCheck(HOME_SETTLE_DELAY_MS)
                        log(
                            if (packageChanged) "[启动] 已离开个人AI小助手并完成主界面稳定等待"
                            else "[启动] 未确认前台包名切换，已按最长等待后继续"
                        )
                    }
                }
            } else {
                null
            }

            // 初始化模型（后台线程，避免阻塞 UI）
            withContext(Dispatchers.IO) {
                coroutineContext.ensureActive()
                if (!isRunning) return@withContext
                log("[系统] 正在加载模型...")
                updateProgressOverlay("正在初始化OCR引擎")
                screenObserver.initOcr()
                if (!isRunning) return@withContext
                if (screenObserver.lastOcrError != null) {
                    log("[OCR] 引擎初始化失败: ${screenObserver.lastOcrError}")
                } else {
                    log("[系统] OCR引擎已初始化 (binary=${screenObserver.ocrBinaryInfo})")
                }
                updateProgressOverlay("正在加载隐私检测模型")
                if (!baselineExperimentMode) {
                    privacyPipeline.initModels(
                        onProgress = { msg ->
                            log("[模型] $msg")
                            updateProgressOverlay(msg)
                        },
                        shouldAbort = { !isRunning }
                    )
                } else {
                    log("[基线] 实验模式：跳过隐私模型加载")
                }
                if (!isRunning) return@withContext
                log("[系统] ${privacyPipeline.getModelStatus()}")
            }

            homePrepareJob?.join()
            updateProgressOverlay("初始化完成，准备截图")
        }
        if (!isRunning) {
            isRunning = false
            _status.value = Status.IDLE
            hideProgressOverlay()
            return
        }

        // 新任务先清空旧数据
        privacyPipeline.newSession()
        privacyGatekeeper.reset()
        updateProgressOverlay("正在解析任务中的隐私信息")
        val runtimeTasks = try {
            withContext(Dispatchers.Default) {
                buildRuntimeTasks(taskDescription).toMutableList()
            }
        } catch (e: Exception) {
            log("[错误] 任务隐私解析失败: ${e.message ?: e.javaClass.simpleName}")
            _status.value = Status.ERROR
            updateProgressOverlay("任务解析失败，请回到个人AI小助手查看日志")
            isRunning = false
            return
        }
        throwIfStopped()
        updateProgressOverlay("任务解析完成，准备截图")
        val allTaskPrivacyRegions = runtimeTasks.flatMap { it.privacyRegions }
        privacyGatekeeper.register(allTaskPrivacyRegions)
        var currentTaskIndex = 0
        var currentTaskStep = 0
        var nextAutoGlmOneShotHint: String? = null
        val currentTask: () -> RuntimeTask = { runtimeTasks[currentTaskIndex] }
        var totalTaskCount = runtimeTasks.size
        val expandedFillTaskIndexes = mutableSetOf<Int>()

        agentProgram.initTask(
            currentTask().redacted,
            allTaskPrivacyRegions.associate { it.placeholder to it.category }
        )
        if (splitTaskMode && totalTaskCount > 1) {
            agentProgram.startSubTask(
                goal = currentTask().redacted,
                index = 1,
                total = totalTaskCount,
                bindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
            )
        }
        evalHelper.startTask(
            taskName = runtimeTasks.joinToString("；") { it.redacted },
            modelName = model,
            providerLabel = activeModelProfile.apiProviderLabel
        )
        StepDataStore.startSession(
            context = context,
            sessionId = evalHelper.snapshot().sessionId,
            taskDescription = runtimeTasks.joinToString(" ; ") { it.redacted },
            redactedTaskDescription = runtimeTasks.joinToString(" ; ") { it.redacted },
            modelName = model,
            providerLabel = activeModelProfile.apiProviderLabel
        )

        log("[开始] 任务: ${runtimeTasks.joinToString("；") { it.redacted }}")
        if (baselineExperimentMode) {
            log("[基线] 实验模式：OCR 明文直传云端，不做脱敏/掩码")
        }
        if (splitTaskMode) {
            log("[AgentProg] 分任务模式: 开启，共${totalTaskCount}个子任务")
            runtimeTasks.forEachIndexed { index, task ->
                log("[AgentProg] 子任务${index + 1}/$totalTaskCount: ${task.redacted}")
            }
        } else {
            log("[AgentProg] 分任务模式: 关闭")
        }
        log("[AgentProg] 任务模式: ${agentProgram.getTaskMode()}")

        var consecutiveWaits = 0
        var currentSubTaskHadInput = false
        var currentFillExpectedFields: Set<String> = emptySet()
        var pendingFillOriginalTask: RuntimeTask? = null

        try {
            val maxTotalSteps = MAX_STEPS * totalTaskCount
            for (step in 1..maxTotalSteps) {
                if (!isRunning) break
                currentTaskStep++
                waitIfPaused()
                throwIfStopped()
                val stepStartMs = System.currentTimeMillis()
                val displayStepIndex = StepDataStore.stepCount() + 1

                log("\n--- 第${step}步${if (splitTaskMode && totalTaskCount > 1) " / 子任务${currentTaskIndex + 1}第${currentTaskStep}步" else ""} ---")
                updateProgressOverlay("第${step}/$maxTotalSteps 步：准备截屏")
                val service = PrivacyAgentAccessibilityService.instance
                if (service == null || !AccessibilityUtils.isEnabledInSettings(context)) {
                    log(
                        "[错误] 无障碍服务不可用: " +
                            when (AccessibilityUtils.getServiceState(context)) {
                                AccessibilityUtils.ServiceState.STALE_INSTANCE ->
                                    "系统开关已关闭但实例残留，请在设置中重新开启"
                                AccessibilityUtils.ServiceState.ENABLED_NOT_CONNECTED ->
                                    "系统已开启但服务未连接，请关闭后重新开启"
                                else -> "请先开启无障碍服务"
                            }
                    )
                    _status.value = Status.ERROR
                    break
                }

                // 1. 截屏
                var t0 = System.currentTimeMillis()
                waitIfPaused()
                throwIfStopped()
                updateProgressOverlay("第${step}/$maxTotalSteps 步：截取当前屏幕")
                val snapshot = screenObserver.observe(service)
                if (snapshot == null) {
                    log("[错误] 截屏失败")
                    _status.value = Status.ERROR
                    break
                }
                throwIfStopped()
                val screenshot = snapshot.screenshot
                val ocrResults = snapshot.ocrResults
                val screenshotMs = snapshot.screenshotMs
                val ocrMs = snapshot.ocrMs
                log("[截屏] ${screenshot.width}x${screenshot.height} (${screenshotMs}ms)")

                // 默认安全模式不保存原始截图；实验/基线模式或设置中开启后会保存。
                val screenshotPath = StepDataStore.saveScreenshot(context, displayStepIndex, screenshot)
                log(
                    when {
                        screenshotPath != null -> "[保存] 原始截图: $screenshotPath"
                        baselineExperimentMode -> "[保存] 原始截图: 已跳过（请在设置中开启「保存实验对比图」或基线模式）"
                        else -> "[保存] 原始截图: 已跳过（安全模式，设置中可开启「保存实验对比图」）"
                    }
                )

                log("[OCR] 识别到${ocrResults.size}个文本区域 (${ocrMs}ms)")
                snapshot.ocrError?.let { log("[OCR] ppocr错误: $it") }

                // 3. 隐私脱敏
                t0 = System.currentTimeMillis()
                waitIfPaused()
                throwIfStopped()
                updateProgressOverlay("第${step}/$maxTotalSteps 步：端侧隐私脱敏和图像检测")
                val privacyFrame = privacyPipeline.process(snapshot, step)
                throwIfStopped()
                val privacyResult = privacyFrame.privacyResult
                val redactMs = privacyFrame.redactMs
                log("[脱敏] 文本隐私${privacyResult.primitiveRegions.size}个, 文本块${privacyResult.maskedRegions.size}个, 图像隐私${privacyResult.imageDetections.size}个 (${redactMs}ms)")
                privacyResult.imageDetections.forEach { det ->
                    val box = det.box
                    val areaRatio = (box.width() * box.height() / (screenshot.width * screenshot.height).toFloat() * 100f).toInt()
                    log(
                        "  - ${det.className} (${(det.confidence * 100).toInt()}%), " +
                            "box=[${box.left.toInt()},${box.top.toInt()},${box.right.toInt()},${box.bottom.toInt()}], area=${areaRatio}%"
                    )
                }

                // 4. 掩码图生成（在原图上遮蔽隐私文本块和图像隐私）
                t0 = System.currentTimeMillis()
                waitIfPaused()
                updateProgressOverlay("第${step}/$maxTotalSteps 步：生成隐私掩码图")
                val maskBitmap = privacyFrame.maskBitmap
                val debugBitmap = privacyFrame.debugBitmap
                val maskMs = privacyFrame.maskMs
                log("[掩码] 生成完成 (${maskMs}ms)")

                // 保存掩码图和定位诊断图用于展示
                val maskPath = StepDataStore.saveMask(context, displayStepIndex, maskBitmap)
                log("[保存] 掩码图: $maskPath")
                val debugPath = StepDataStore.saveDebugOverlay(context, displayStepIndex, debugBitmap)
                log(
                    when {
                        debugPath != null -> "[保存] 定位诊断图: $debugPath"
                        baselineExperimentMode ->
                            "[保存] 定位诊断图: 已跳过（基线模式不做隐私检测，请关闭基线后再跑隐私模式）"
                        else -> "[保存] 定位诊断图: 已跳过（请在设置中开启「保存实验对比图」）"
                    }
                )
                recycleBitmap(debugBitmap)
                recycleBitmap(screenshot)

                privacyGatekeeper.register(privacyResult.primitiveRegions)

                // 更新 AgentProg 当前观察和隐私绑定
                val taskBindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
                val isPendingFillPlanTask = pendingFillOriginalTask != null &&
                    currentTask().redacted.contains("字段计划")
                val autoGlmOneShotHint = nextAutoGlmOneShotHint
                    ?.takeUnless { isPendingFillPlanTask || isAnalysisOnlyTask(currentTask().redacted) }
                nextAutoGlmOneShotHint = null
                val contextFrame = contextOrchestrator.build(
                    input = PrivacyContextOrchestrator.ContextBuildInput(
                        step = step,
                        program = agentProgram,
                        snapshot = snapshot,
                        privacyResult = privacyResult,
                        taskBindings = taskBindings,
                        taskGoal = currentTask().redacted,
                        originalTaskGoal = currentTask().redacted,
                        originalOcrResults = ocrResults,
                        extraPrivacyRegions = allTaskPrivacyRegions + privacyResult.primitiveRegions,
                        oneShotHint = autoGlmOneShotHint
                    ),
                    options = requestOptions,
                    profile = activeModelProfile,
                    gatekeeper = privacyGatekeeper
                )
                if (contextFrame.availabilityHints.isNotBlank()) {
                    log("[PrivacyGatekeeper] 已生成本地可用性提示，用于保留比较/排序关系")
                }
                log("[Context] ${contextFrame.adapterLabel}")
                val prompt = contextFrame.prompt
                var isFillPlanTask = isPendingFillPlanTask
                var isFillExecutionTask = agentProgram.isCurrentFillTask() && !isFillPlanTask

                if (shouldExpandFillTask(currentTask().redacted) &&
                    currentTaskIndex !in expandedFillTaskIndexes &&
                    agentProgram.getSavedFields().isNotEmpty()
                ) {
                    val oldTask = currentTask()
                    val planTask = RuntimeTask(
                        original = "${oldTask.original} - 分析填写计划",
                        redacted = "分析当前可见表单字段与已知内容占位符的对应关系。只返回可填写字段计划，每项格式为“字段=占位符”；不要操作，不要输出建议。",
                        privacyRegions = oldTask.privacyRegions
                    )
                    runtimeTasks[currentTaskIndex] = planTask
                    pendingFillOriginalTask = oldTask
                    currentTaskStep = 0
                    agentProgram.startSubTask(
                        goal = planTask.redacted,
                        index = currentTaskIndex + 1,
                        total = totalTaskCount,
                        bindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
                    )
                    log("[AgentProg] 填表任务先进入计划分析: ${oldTask.redacted}")
                    isFillPlanTask = true
                    isFillExecutionTask = false
                }

                if (isFillExecutionTask && currentFillExpectedFields.isEmpty()) {
                    currentFillExpectedFields = inferExpectedFillFields(
                        taskGoal = currentTask().redacted,
                        savedFields = agentProgram.getSavedFields(),
                        ocrResults = ocrResults
                    )
                    if (currentFillExpectedFields.isNotEmpty()) {
                        log("[填表校验] 需要填写字段: ${currentFillExpectedFields.joinToString("、")}")
                    }
                }
                val fillVerification = if (isFillExecutionTask) {
                    verifyCurrentFillState(
                        expectedFields = currentFillExpectedFields,
                        savedFields = agentProgram.getSavedFields(),
                        ocrResults = ocrResults,
                        redactedOcrResults = privacyResult.redactedOcrResults,
                        textBlockBindings = privacyResult.textBlockBindings
                    ).also {
                        if (it.expected.isNotEmpty()) {
                            log("[填表校验] 已匹配=${it.matched.joinToString("、").ifBlank { "无" }}, 缺失=${it.missing.joinToString("、").ifBlank { "无" }}")
                        }
                    }
                } else {
                    FillVerification()
                }
                if (isFillExecutionTask && currentSubTaskHadInput && fillVerification.complete) {
                    agentProgram.recordSubTaskResult(
                        index = currentTaskIndex + 1,
                        total = totalTaskCount,
                        goal = currentTask().redacted,
                        success = true,
                        message = "填表校验通过"
                    )
                    if (currentTaskIndex + 1 < totalTaskCount) {
                        log("\n[子任务] ${currentTaskIndex + 1}/$totalTaskCount 填写校验通过，进入下一子任务")
                        currentTaskIndex++
                        currentTaskStep = 0
                        currentSubTaskHadInput = false
                        currentFillExpectedFields = emptySet()
                        consecutiveWaits = 0
                        agentProgram.startSubTask(
                            goal = currentTask().redacted,
                            index = currentTaskIndex + 1,
                            total = totalTaskCount,
                            bindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
                        )
                        log("[AgentProg] 当前子任务${currentTaskIndex + 1}/$totalTaskCount: ${currentTask().redacted}")
                    } else {
                        log("\n[完成] 填表校验通过，任务已完成")
                        evalHelper.markSuccess()
                        _status.value = Status.COMPLETED
                    }
                    recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                    delayBetweenSteps()
                    if (_status.value == Status.COMPLETED) break
                    continue
                }
                val redactionReport = buildRedactionReport(
                    privacyResult.primitiveRegions,
                    privacyResult.maskedRegions,
                    privacyResult.textBlockBindings,
                    privacyResult.semanticTextModelAudit,
                    privacyResult.textModelStatus,
                    privacyResult.imageModelStatus,
                    privacyResult.fallbackReason
                )
                val ocrReport = buildOcrReport(ocrResults, privacyResult.redactedOcrResults)

                // 5. 云端决策
                t0 = System.currentTimeMillis()
                waitIfPaused()
                throwIfStopped()
                updateProgressOverlay("第${step}/$maxTotalSteps 步：请求AgentProg模型")
                val outboundGate = privacyGatekeeper.inspectAndSanitizeOutbound(
                    prompt,
                    allTaskPrivacyRegions + privacyResult.primitiveRegions
                )
                if (!outboundGate.allowed) {
                    val exposureSummary = outboundGate.exposures.joinToString("; ") {
                        "${it.placeholder}:${it.category}:${it.source}"
                    }
                    if (strictOutboundGate) {
                        val cloudMs = System.currentTimeMillis() - t0
                        val stepDuration = System.currentTimeMillis() - stepStartMs
                        val actionSummary =
                            "出站守门阻断: prompt含${outboundGate.exposureCount}处原始隐私值: $exposureSummary"
                        log("[PrivacyGatekeeper] $actionSummary")
                        evalHelper.logStep(EvaluationHelper.StepRecord(
                            stepIndex = step,
                            screenshotMs = screenshotMs,
                            ocrMs = ocrMs,
                            redactMs = redactMs,
                            maskMs = maskMs,
                            cloudApiMs = cloudMs,
                            executeMs = 0,
                            action = "privacy_outbound_blocked",
                            ocrCount = ocrResults.size,
                            redactedCount = privacyResult.primitiveRegions.size,
                            imagePrivacyCount = privacyResult.imageDetections.size,
                            cloudRawPrivacyExposureCount = outboundGate.exposureCount
                        ))
                        val modelInputTrace = buildModelInputTrace(
                            maskPath,
                            requestPayloadOverride = mapOf(
                                "record_type" to "model_request_blocked",
                                "reason" to "strict outbound privacy gate",
                                "exposure_count" to outboundGate.exposureCount,
                                "exposures" to outboundGate.exposures.map {
                                    mapOf(
                                        "placeholder" to it.placeholder,
                                        "category" to it.category,
                                        "source" to it.source
                                    )
                                }
                            )
                        )
                        StepDataStore.addStep(context, StepDataStore.StepData(
                            stepIndex = displayStepIndex,
                            screenshotPath = screenshotPath,
                            maskPath = maskPath,
                            debugPath = debugPath,
                            ocrCount = ocrResults.size,
                            redactedCount = privacyResult.primitiveRegions.size,
                            imageDetections = privacyResult.imageDetections.size,
                            action = "privacy_outbound_blocked",
                            reasoning = actionSummary,
                            durationMs = stepDuration,
                            readableLog = buildReadableStepLog(
                                step = step,
                                screenshotMs = screenshotMs,
                                ocrMs = ocrMs,
                                redactMs = redactMs,
                                maskMs = maskMs,
                                cloudMs = cloudMs,
                                executeMs = 0,
                                actionSummary = actionSummary,
                                modelInput = modelInputTrace,
                                modelOutput = "blocked before request",
                                parsedResponse = "动作=privacy_outbound_blocked",
                                redactionReport = redactionReport,
                                ocrReport = ocrReport
                            ),
                            modelInput = modelInputTrace,
                            modelOutput = "blocked before request",
                            parsedResponse = "动作=privacy_outbound_blocked",
                            redactionReport = redactionReport,
                            ocrReport = ocrReport,
                            sessionId = StepDataStore.currentSessionId(),
                            taskGoal = currentTask().redacted,
                            originalTaskGoal = currentTask().redacted,
                            subTaskIndex = currentTaskIndex + 1,
                            totalSubTasks = totalTaskCount,
                            subTaskStep = currentTaskStep,
                            privacyValues = buildPrivacyValueRecords(privacyResult.primitiveRegions),
                            placeholderReplacements = buildPlaceholderReplacementRecords(
                                privacyResult.primitiveRegions,
                                privacyResult.textBlockBindings
                            ),
                            visualMaskVariables = buildVisualMaskRecords(
                                privacyResult.maskedRegions,
                                privacyResult.textBlockBindings
                            ),
                            actionExecutionResult = "privacy_outbound_blocked",
                            gatekeeperEvents = listOf(
                                StepDataStore.GatekeeperEvent(
                                    stage = "outbound_prompt",
                                    event = "raw_privacy_detected",
                                    blocked = true,
                                    reason = "strict outbound privacy gate",
                                    exposureCount = outboundGate.exposureCount
                                )
                            ),
                            blockedReason = actionSummary,
                            cloudRawPrivacyExposureCount = outboundGate.exposureCount
                        ))
                        _status.value = Status.ERROR
                        recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                        break
                    } else {
                        log(
                            "[PrivacyGatekeeper] 请求前发现${outboundGate.exposureCount}处原始隐私值，" +
                                "已改写为占位符后继续发送: $exposureSummary"
                        )
                    }
                }
                val safePrompt = outboundGate.sanitizedText
                val response: AgentResponse
                try {
                    response = modelProvider.decide(
                        AgentDecisionRequest(
                            maskBitmap = maskBitmap,
                            prompt = safePrompt,
                            apiKey = apiKey
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isRunning) {
                        throw CancellationException("User stopped agent loop", e)
                    }
                    if (e is java.io.IOException &&
                        e.message.orEmpty().contains("Canceled", ignoreCase = true)
                    ) {
                        throw CancellationException("Cloud request cancelled", e)
                    }
                    val cloudMs = System.currentTimeMillis() - t0
                    log("[错误] 云端请求失败 (${cloudMs}ms): ${e.message ?: e.javaClass.simpleName}")

                    val stepDuration = System.currentTimeMillis() - stepStartMs
                    val cloudExposureCount = privacyGatekeeper.countOutboundExposure(
                        modelProvider.lastDebugInput,
                        allTaskPrivacyRegions + privacyResult.primitiveRegions
                    )
                    evalHelper.logStep(EvaluationHelper.StepRecord(
                        stepIndex = step,
                        screenshotMs = screenshotMs,
                        ocrMs = ocrMs,
                        redactMs = redactMs,
                        maskMs = maskMs,
                        cloudApiMs = cloudMs,
                        executeMs = 0,
                        action = "cloud_error",
                        ocrCount = ocrResults.size,
                        redactedCount = privacyResult.primitiveRegions.size,
                        imagePrivacyCount = privacyResult.imageDetections.size,
                        cloudRawPrivacyExposureCount = cloudExposureCount
                    ))
                    StepDataStore.addStep(context, StepDataStore.StepData(
                        stepIndex = displayStepIndex,
                        screenshotPath = screenshotPath,
                        maskPath = maskPath,
                        debugPath = debugPath,
                        ocrCount = ocrResults.size,
                        redactedCount = privacyResult.primitiveRegions.size,
                        imageDetections = privacyResult.imageDetections.size,
                        action = "cloud_error",
                        reasoning = e.message ?: e.javaClass.simpleName,
                        durationMs = stepDuration,
                        readableLog = buildReadableStepLog(
                            step = step,
                            screenshotMs = screenshotMs,
                            ocrMs = ocrMs,
                            redactMs = redactMs,
                            maskMs = maskMs,
                            cloudMs = cloudMs,
                            executeMs = 0,
                            actionSummary = "云端请求失败: ${e.message ?: e.javaClass.simpleName}",
                            modelInput = buildModelInputTrace(maskPath),
                            modelOutput = e.stackTraceToString(),
                            parsedResponse = "动作=cloud_error",
                            redactionReport = redactionReport,
                            ocrReport = ocrReport
                        ),
                        modelInput = buildModelInputTrace(maskPath),
                        modelOutput = e.stackTraceToString(),
                        parsedResponse = "动作=cloud_error",
                        redactionReport = redactionReport,
                        ocrReport = ocrReport,
                        sessionId = StepDataStore.currentSessionId(),
                        taskGoal = currentTask().redacted,
                        originalTaskGoal = currentTask().redacted,
                        subTaskIndex = currentTaskIndex + 1,
                        totalSubTasks = totalTaskCount,
                        subTaskStep = currentTaskStep,
                        privacyValues = buildPrivacyValueRecords(privacyResult.primitiveRegions),
                        placeholderReplacements = buildPlaceholderReplacementRecords(
                            privacyResult.primitiveRegions,
                            privacyResult.textBlockBindings
                        ),
                        visualMaskVariables = buildVisualMaskRecords(
                            privacyResult.maskedRegions,
                            privacyResult.textBlockBindings
                        ),
                        actionExecutionResult = "cloud_error",
                        cloudRawPrivacyExposureCount = cloudExposureCount
                    ))

                    _status.value = Status.ERROR
                    recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                    break
                }
                val cloudMs = System.currentTimeMillis() - t0
                val cloudExposureCount = privacyGatekeeper.countOutboundExposure(
                    modelProvider.lastDebugInput,
                    allTaskPrivacyRegions + privacyResult.primitiveRegions
                )
                if (cloudExposureCount > 0) {
                    log("[隐私评估] 警告：模型请求中疑似包含${cloudExposureCount}处原始隐私文本")
                }
                val modelOutput = response.rawResponse.ifBlank { response.reasoning.orEmpty() }
                val logSanitizeRegions = allTaskPrivacyRegions + privacyResult.primitiveRegions
                val safeModelOutput = sanitizeLocalLog(modelOutput, logSanitizeRegions)
                val safeReasoning = response.reasoning?.let {
                    sanitizeLocalLog(it, logSanitizeRegions)
                }
                val safeParsedAction = sanitizeLocalLog(
                    response.parsedAction.ifBlank { response.actionType },
                    logSanitizeRegions
                )
                val safeParsedResponse = sanitizeLocalLog(
                    formatParsedResponse(response),
                    logSanitizeRegions
                )
                if (safeModelOutput.isNotBlank()) {
                    log("[模型原始输出] $safeModelOutput")
                }
                log("[思考] ${safeReasoning?.takeIf { it.isNotBlank() } ?: "无"}")
                log("[动作正文] $safeParsedAction")
                log("[解析] $safeParsedResponse (${cloudMs}ms)")

                // 记录步骤数据
                val stepDuration = System.currentTimeMillis() - stepStartMs
                val modelInputTrace = buildModelInputTrace(maskPath)
                val readableStepLog = buildReadableStepLog(
                    step = step,
                    screenshotMs = screenshotMs,
                    ocrMs = ocrMs,
                    redactMs = redactMs,
                    maskMs = maskMs,
                    cloudMs = cloudMs,
                    executeMs = if (response.isTaskComplete) 0 else null,
                    actionSummary = safeParsedResponse,
                    modelInput = modelInputTrace,
                    modelOutput = safeModelOutput,
                    parsedResponse = safeParsedResponse,
                    redactionReport = redactionReport,
                    ocrReport = ocrReport
                )
                StepDataStore.addStep(context, StepDataStore.StepData(
                    stepIndex = displayStepIndex,
                    screenshotPath = screenshotPath,
                    maskPath = maskPath,
                    debugPath = debugPath,
                    ocrCount = ocrResults.size,
                    redactedCount = privacyResult.primitiveRegions.size,
                    imageDetections = privacyResult.imageDetections.size,
                    action = response.actionType,
                    actionX = response.targetCoords?.first,
                    actionY = response.targetCoords?.second,
                    actionDirection = response.swipeDirection,
                    reasoning = safeReasoning,
                    durationMs = stepDuration,
                    readableLog = readableStepLog,
                    modelInput = modelInputTrace,
                    modelOutput = safeModelOutput,
                    parsedResponse = safeParsedResponse,
                    redactionReport = redactionReport,
                    ocrReport = ocrReport,
                    sessionId = StepDataStore.currentSessionId(),
                    taskGoal = currentTask().redacted,
                    originalTaskGoal = currentTask().redacted,
                    subTaskIndex = currentTaskIndex + 1,
                    totalSubTasks = totalTaskCount,
                    subTaskStep = currentTaskStep,
                    privacyValues = buildPrivacyValueRecords(privacyResult.primitiveRegions),
                    placeholderReplacements = buildPlaceholderReplacementRecords(
                        privacyResult.primitiveRegions,
                        privacyResult.textBlockBindings
                    ),
                    visualMaskVariables = buildVisualMaskRecords(
                        privacyResult.maskedRegions,
                        privacyResult.textBlockBindings
                    ),
                    actionInputText = response.inputText?.let { sanitizeLocalLog(it, logSanitizeRegions) },
                    cloudRawPrivacyExposureCount = cloudExposureCount,
                    promptTokens = response.promptTokens,
                    completionTokens = response.completionTokens
                ))

                // 检查任务完成
                if (response.isTaskComplete) {
                    val enforceFillVerification = fillVerification.expected.isNotEmpty()
                    if (isFillExecutionTask && enforceFillVerification && !fillVerification.complete && shouldRejectPrematureFillFinish(
                            taskGoal = currentTask().redacted,
                            currentSubTaskHadInput = currentSubTaskHadInput
                        )
                    ) {
                        log("[AgentProg] 拒绝过早完成：当前是填表任务，但本子任务还没有执行过输入动作")
                        agentProgram.recordStep(
                            responseAction = safeParsedResponse,
                            executionResult = "finish_rejected: fill task requires input action first",
                            modelMessage = safeReasoning
                        )
                        recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                        delayBetweenSteps()
                        continue
                    }
                    if (isFillExecutionTask && enforceFillVerification && !fillVerification.complete) {
                        log("[AgentProg] 拒绝完成：填表校验未通过，缺失=${fillVerification.missing.joinToString("、").ifBlank { "未知字段" }}")
                        agentProgram.recordStep(
                            responseAction = safeParsedResponse,
                            executionResult = "finish_rejected: fill verification failed",
                            modelMessage = safeReasoning
                        )
                        recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                        delayBetweenSteps()
                        continue
                    }

                    evalHelper.logStep(EvaluationHelper.StepRecord(
                        stepIndex = step,
                        screenshotMs = screenshotMs,
                        ocrMs = ocrMs,
                        redactMs = redactMs,
                        maskMs = maskMs,
                        cloudApiMs = cloudMs,
                        executeMs = 0,
                        action = response.actionType,
                        ocrCount = ocrResults.size,
                        redactedCount = privacyResult.primitiveRegions.size,
                        imagePrivacyCount = privacyResult.imageDetections.size,
                        cloudRawPrivacyExposureCount = cloudExposureCount,
                        promptTokens = response.promptTokens,
                        completionTokens = response.completionTokens
                    ))
                    agentProgram.recordStep(
                        responseAction = safeParsedResponse,
                        executionResult = "finished",
                        modelMessage = safeReasoning
                    )
                    val finishMessage = extractFinishMessageForMemory(modelOutput) ?: safeReasoning
                    if (agentProgram.getTaskMode() == PrivacyAgentProgram.TaskMode.ANALYZE) {
                        agentProgram.recordAnalysisResult(finishMessage)
                    }
                    if (pendingFillOriginalTask != null && currentTask().redacted.contains("字段计划")) {
                        var insertedTasks = buildFillFieldTasksFromPlan(
                            originalTask = pendingFillOriginalTask!!,
                            plan = modelOutput.ifBlank { finishMessage.orEmpty() },
                            savedFields = agentProgram.getSavedFields()
                        )
                        if (insertedTasks.isEmpty()) {
                            log("[AgentProg] 模型字段计划未解析出任务，尝试用当前可见表单字段兜底拆分")
                            insertedTasks = buildFillFieldTasksFromVisibleForm(
                                originalTask = pendingFillOriginalTask!!,
                                savedFields = agentProgram.getSavedFields(),
                                ocrResults = ocrResults
                            )
                        }
                        if (insertedTasks.isNotEmpty()) {
                            runtimeTasks.removeAt(currentTaskIndex)
                            runtimeTasks.addAll(currentTaskIndex, insertedTasks)
                            expandedFillTaskIndexes.addAll(currentTaskIndex until (currentTaskIndex + insertedTasks.size))
                            totalTaskCount = runtimeTasks.size
                            currentTaskStep = 0
                            currentSubTaskHadInput = false
                            currentFillExpectedFields = emptySet()
                            pendingFillOriginalTask = null
                            agentProgram.startSubTask(
                                goal = currentTask().redacted,
                                index = currentTaskIndex + 1,
                                total = totalTaskCount,
                                bindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
                            )
                            log("[AgentProg] 根据模型填写计划拆分任务: ${insertedTasks.joinToString("；") { it.redacted }}")
                            recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                            delayBetweenSteps()
                            continue
                        }
                        log("[AgentProg] 填写计划没有解析出可执行字段，且当前表单没有可匹配输入项，停止当前填表任务")
                        pendingFillOriginalTask = null
                        expandedFillTaskIndexes.add(currentTaskIndex)
                        _status.value = Status.ERROR
                        recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                        break
                    }
                    agentProgram.recordSubTaskResult(
                        index = currentTaskIndex + 1,
                        total = totalTaskCount,
                        goal = currentTask().redacted,
                        success = true,
                        message = finishMessage
                    )
                    if (currentTaskIndex + 1 < totalTaskCount) {
                        log("\n[子任务] ${currentTaskIndex + 1}/$totalTaskCount 已完成，进入下一子任务")
                        currentTaskIndex++
                        currentTaskStep = 0
                        currentSubTaskHadInput = false
                        currentFillExpectedFields = emptySet()
                        consecutiveWaits = 0
                        agentProgram.startSubTask(
                            goal = currentTask().redacted,
                            index = currentTaskIndex + 1,
                            total = totalTaskCount,
                            bindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
                        )
                        log("[AgentProg] 当前子任务${currentTaskIndex + 1}/$totalTaskCount: ${currentTask().redacted}")
                        recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                        delayBetweenSteps()
                        continue
                    } else {
                        log("\n[完成] 云端判断任务已完成")
                        evalHelper.markSuccess()
                        _status.value = Status.COMPLETED
                    }
                    recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                    break
                }

                // 6. 执行动作
                updateProgressOverlay("第${step}/$maxTotalSteps 步：执行动作 ${response.actionType}")
                val actionStartMs = System.currentTimeMillis()
                val guardedInputText = guardFillInputText(
                    response = response,
                    isFillTask = isFillExecutionTask,
                    savedFields = agentProgram.getSavedFields(),
                    fillVerification = fillVerification
                )
                val inputFieldContext = buildInputFieldContext(
                    response = response,
                    isFillTask = isFillExecutionTask,
                    fillVerification = fillVerification,
                    ocrResults = ocrResults,
                    targetCoords = response.targetCoords
                )
                val actionGate = privacyGatekeeper.guardAction(
                    response = response,
                    candidateInputText = guardedInputText ?: response.inputText,
                    restoreText = { privacyPipeline.restoreText(it) },
                    extraRegions = allTaskPrivacyRegions + privacyResult.primitiveRegions,
                    fieldContext = inputFieldContext
                )
                val gatekeeperEvents = mutableListOf<StepDataStore.GatekeeperEvent>()
                if (guardedInputText != null && guardedInputText != response.inputText) {
                    gatekeeperEvents += StepDataStore.GatekeeperEvent(
                        stage = "fill_input",
                        event = "preferred_placeholder_selected",
                        safeInputText = guardedInputText,
                        x = response.targetCoords?.first,
                        y = response.targetCoords?.second
                    )
                }
                if (response.actionType.equals("input", ignoreCase = true)) {
                    gatekeeperEvents += StepDataStore.GatekeeperEvent(
                        stage = "inbound_action",
                        event = if (actionGate.blocked) "input_blocked" else "input_checked",
                        blocked = actionGate.blocked,
                        reason = actionGate.reason,
                        exposureCount = actionGate.exposureCount,
                        safeInputText = actionGate.safeInputText,
                        restoredInputText = actionGate.restoredInputText?.let {
                            sanitizeLocalLog(it, logSanitizeRegions)
                        },
                        x = response.targetCoords?.first,
                        y = response.targetCoords?.second
                    )
                } else if (requiresTargetCoordinates(response.actionType)) {
                    gatekeeperEvents += StepDataStore.GatekeeperEvent(
                        stage = "coordinate",
                        event = if (response.targetCoords == null) "missing_coordinate" else "coordinate_checked",
                        blocked = false,
                        reason = if (response.targetCoords == null) "${response.actionType} requires target coordinates" else null,
                        x = response.targetCoords?.first,
                        y = response.targetCoords?.second
                    )
                }
                val guardedParsedResponse = if (
                    actionGate.safeInputText != null &&
                    actionGate.safeInputText != response.inputText &&
                    response.actionType.equals("input", ignoreCase = true)
                ) {
                    "$safeParsedResponse, Gatekeeper输入=${actionGate.safeInputText}"
                } else {
                    safeParsedResponse
                }
                if (actionGate.reason != null) {
                    log("[PrivacyGatekeeper] ${actionGate.reason}")
                }
                val execResponse = if (
                    response.actionType.equals("input", ignoreCase = true) &&
                    !actionGate.blocked
                ) {
                    if (actionGate.safeInputText != response.inputText) {
                        val displayInput = response.inputText
                            ?.let { sanitizeLocalLog(it, logSanitizeRegions) }
                            ?: "null"
                        log("[PrivacyGatekeeper] 模型输入 $displayInput 已改写为 ${actionGate.safeInputText} 后在端侧还原执行")
                    }
                    val inputCoords = if (
                        isFillExecutionTask &&
                        currentTask().redacted.contains("当前已聚焦") &&
                        response.targetCoords != null
                    ) {
                        log("[填表防护] 当前是输入子任务，忽略模型附带坐标，只向已聚焦输入框写入文本")
                        gatekeeperEvents += StepDataStore.GatekeeperEvent(
                            stage = "coordinate",
                            event = "input_coordinate_ignored",
                            reason = "focused input subtask writes to current focus",
                            x = response.targetCoords.first,
                            y = response.targetCoords.second
                        )
                        null
                    } else {
                        response.targetCoords
                    }
                    actionGate.responseForExecution.copy(targetCoords = inputCoords)
                } else {
                    actionGate.responseForExecution
                }

                val success = if (actionGate.blocked) {
                    log("[PrivacyGatekeeper] 已阻止不安全动作: ${actionGate.reason ?: "unknown"}")
                    false
                } else {
                    val actionResult = actionExecutor.execute(
                        AccessibilityActionSink(service),
                        execResponse
                    )
                    actionResult.message?.let { log("[技能] $it") }
                    actionResult.success
                }
                gatekeeperEvents += StepDataStore.GatekeeperEvent(
                    stage = "execution",
                    event = if (success) "action_success" else "action_failed",
                    blocked = actionGate.blocked,
                    reason = if (actionGate.blocked) actionGate.reason else null,
                    safeInputText = actionGate.safeInputText,
                    restoredInputText = actionGate.restoredInputText?.let {
                        sanitizeLocalLog(it, logSanitizeRegions)
                    },
                    x = execResponse.targetCoords?.first,
                    y = execResponse.targetCoords?.second
                )
                if (success && response.actionType.equals("input", ignoreCase = true)) {
                    currentSubTaskHadInput = true
                }
                nextAutoGlmOneShotHint = when {
                    success &&
                        response.actionType.equals("tap", ignoreCase = true) &&
                        tappedEditableElement(response, snapshot) -> {
                        "你已点击输入框，请根据任务内容，执行输入动作并正确输入内容"
                    }
                    success &&
                        response.actionType.equals("input", ignoreCase = true) -> {
                        "你已输入内容，请点击搜索"
                    }
                    else -> null
                }
                val executeMs = System.currentTimeMillis() - actionStartMs
                log("[执行] ${if (success) "成功" else "失败"} (${executeMs}ms)")
                StepDataStore.updateLastStep(context) { stepData ->
                    stepData.copy(
                        durationMs = System.currentTimeMillis() - stepStartMs,
                        readableLog = buildReadableStepLog(
                            step = step,
                            screenshotMs = screenshotMs,
                            ocrMs = ocrMs,
                            redactMs = redactMs,
                            maskMs = maskMs,
                            cloudMs = cloudMs,
                            executeMs = executeMs,
                            actionSummary = "$guardedParsedResponse, 执行=${if (success) "成功" else "失败"}",
                            modelInput = modelInputTrace,
                            modelOutput = safeModelOutput,
                            parsedResponse = safeParsedResponse,
                            redactionReport = redactionReport,
                            ocrReport = ocrReport
                        ),
                        guardedInputText = actionGate.safeInputText,
                        restoredInputText = actionGate.restoredInputText?.let {
                            sanitizeLocalLog(it, logSanitizeRegions)
                        },
                        actionExecutionResult = if (actionGate.blocked) {
                            "privacy_gate_blocked"
                        } else if (success) {
                            "success"
                        } else {
                            "failed"
                        },
                        gatekeeperEvents = stepData.gatekeeperEvents + gatekeeperEvents,
                        blockedReason = if (actionGate.blocked) actionGate.reason else stepData.blockedReason
                    )
                }
                agentProgram.recordStep(
                    responseAction = safeParsedResponse,
                    executionResult = if (actionGate.blocked) "privacy_gate_blocked" else if (success) "success" else "failed",
                    modelMessage = safeReasoning
                )

                if (shouldAutoAdvanceSubTaskAfterAction(
                        success = success,
                        actionType = response.actionType,
                        currentTaskGoal = currentTask().redacted,
                        currentTaskIndex = currentTaskIndex,
                        totalTaskCount = totalTaskCount
                    )
                ) {
                    agentProgram.recordSubTaskResult(
                        index = currentTaskIndex + 1,
                        total = totalTaskCount,
                        goal = currentTask().redacted,
                        success = true,
                        message = "动作执行成功"
                    )
                    log("\n[子任务] ${currentTaskIndex + 1}/$totalTaskCount 动作成功，进入下一子任务")
                    currentTaskIndex++
                    currentTaskStep = 0
                    currentSubTaskHadInput = false
                    currentFillExpectedFields = emptySet()
                    consecutiveWaits = 0
                    agentProgram.startSubTask(
                        goal = currentTask().redacted,
                        index = currentTaskIndex + 1,
                        total = totalTaskCount,
                        bindings = allTaskPrivacyRegions.associate { it.placeholder to it.category }
                    )
                    log("[AgentProg] 当前子任务${currentTaskIndex + 1}/$totalTaskCount: ${currentTask().redacted}")
                    recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                    delayBetweenSteps()
                    continue
                }

                // 连续 wait 检测：如果连续多次 wait 则自动完成
                if (response.actionType == "wait") {
                    consecutiveWaits++
                    if (consecutiveWaits >= MAX_CONSECUTIVE_WAITS) {
                        agentProgram.recordSubTaskResult(
                            index = currentTaskIndex + 1,
                            total = totalTaskCount,
                            goal = currentTask().redacted,
                            success = false,
                            message = "连续等待，子任务未明确完成"
                        )
                        log("\n[完成] 连续${MAX_CONSECUTIVE_WAITS}次wait，自动结束任务")
                        _status.value = if (currentTaskIndex + 1 >= totalTaskCount) Status.COMPLETED else Status.ERROR
                        recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
                        break
                    }
                } else {
                    consecutiveWaits = 0
                }

                // 记录评估数据
                evalHelper.logStep(EvaluationHelper.StepRecord(
                    stepIndex = step,
                    screenshotMs = screenshotMs,
                    ocrMs = ocrMs,
                    redactMs = redactMs,
                    maskMs = maskMs,
                    cloudApiMs = cloudMs,
                    executeMs = executeMs,
                    action = response.actionType,
                    ocrCount = ocrResults.size,
                    redactedCount = privacyResult.primitiveRegions.size,
                    imagePrivacyCount = privacyResult.imageDetections.size,
                    cloudRawPrivacyExposureCount = cloudExposureCount,
                    promptTokens = response.promptTokens,
                    completionTokens = response.completionTokens
                ))

                delayBetweenSteps()
                recycleStepBitmaps(screenshot, privacyResult.processedScreenshot, maskBitmap)
            }

            if (isRunning && _status.value == Status.RUNNING) {
                agentProgram.recordSubTaskResult(
                    index = currentTaskIndex + 1,
                    total = totalTaskCount,
                    goal = currentTask().redacted,
                    success = false,
                    message = "达到最大步数限制"
                )
                log("\n[结束] 达到最大步数限制: $maxTotalSteps")
                _status.value = Status.ERROR
            }
        } catch (e: CancellationException) {
            log("\n[系统] 任务已停止")
            if (_status.value == Status.RUNNING) {
                _status.value = Status.IDLE
            }
        } catch (e: Exception) {
            val trace = e.stackTraceToString().lines().take(5).joinToString("\n")
            log("\n[异常] ${e.javaClass.simpleName}: ${e.message ?: "无消息"}")
            log("[堆栈] $trace")
            _status.value = Status.ERROR
        } finally {
            if (isRunning) {
                if (_status.value != Status.COMPLETED) {
                    evalHelper.markFailed()
                }
                val storedSession = SessionStore.save(
                    context = context,
                    summary = evalHelper.snapshot(),
                    csv = evalHelper.exportCsv(),
                    markdown = evalHelper.reportMarkdown(),
                    steps = StepDataStore.getSteps(),
                    logs = _logs.value
                )
                StepDataStore.finishSession(
                    context = context,
                    status = _status.value.name,
                    evaluationDirPath = storedSession.dirPath,
                    summaryPath = storedSession.summaryPath,
                    csvPath = storedSession.csvPath,
                    markdownPath = storedSession.markdownPath,
                    stepsJsonPath = storedSession.stepsPath,
                    actionsJsonPath = storedSession.actionsPath,
                    privacyValuesJsonPath = storedSession.privacyValuesPath,
                    logsPath = storedSession.logsPath
                )
                log("\n${evalHelper.summary()}")
                log("[评估] CSV: ${storedSession.csvPath}")
                log("[评估] 报告: ${storedSession.markdownPath}")
                log("[展示] 共记录${StepDataStore.stepCount()}步 → 主页点「执行记录」看图片，点「实验数据」看指标")
            } else {
                log("\n[系统] 用户已停止，跳过评估归档")
            }
            updateProgressOverlay(
                when (_status.value) {
                    Status.ERROR -> "任务出错，请回到个人AI小助手查看日志"
                    Status.IDLE -> "任务已停止"
                    else -> "任务完成，请回到个人AI小助手查看详情"
                }
            )
            privacyPipeline.clearSession()
            isRunning = false
        }
    }

    private fun log(message: String) {
        Log.i(TAG, message)
        val current = _logs.value
        _logs.value = if (current.isEmpty()) message else "$current\n$message"
    }

    fun stop() {
        isRunning = false
        isPaused = false
        _status.value = Status.IDLE
        log("[系统] 用户手动停止")
        privacyPipeline.clearSession()
        hideProgressOverlay()
    }

    fun togglePause(): Boolean {
        if (!isRunning) return false
        isPaused = !isPaused
        log(if (isPaused) "[系统] 用户暂停任务" else "[系统] 用户继续任务")
        updateProgressOverlay(if (isPaused) "已暂停，点击继续恢复" else "继续执行中")
        return isPaused
    }

    fun getEvalReport(): String = evalHelper.summary()

    fun release() {
        if (isReleased) return
        isReleased = true
        hideProgressOverlay()
        privacyPipeline.clearSession()
        privacyPipeline.close()
        com.privacy.agent.cloud.MaskImageHttpServer.shutdown()
    }

    private fun updateProgressOverlay(message: String) {
        if (!homeOverlayMode) return
        PrivacyAgentAccessibilityService.instance?.showProgressOverlay(message, isPaused)
    }

    private fun hideProgressOverlay() {
        if (!homeOverlayMode) return
        PrivacyAgentAccessibilityService.instance?.hideProgressOverlay()
    }

    private suspend fun delayWithStopCheck(totalMs: Long, stepMs: Long = 100L) {
        var elapsed = 0L
        while (elapsed < totalMs) {
            throwIfStopped()
            val slice = minOf(stepMs, totalMs - elapsed)
            delay(slice)
            elapsed += slice
        }
    }

    private suspend fun delayBetweenSteps() {
        delayWithStopCheck(STEP_DELAY_MS)
    }

    private suspend fun waitIfPaused() {
        while (isPaused && isRunning) {
            updateProgressOverlay("已暂停，点击继续恢复")
            delayWithStopCheck(300)
        }
        throwIfStopped()
    }

    private suspend fun throwIfStopped() {
        coroutineContext.ensureActive()
        if (!isRunning) {
            throw CancellationException("User stopped agent loop")
        }
    }

    private suspend fun waitUntilLeavingPrivacyAgent(
        service: PrivacyAgentAccessibilityService
    ): Boolean {
        val deadline = System.currentTimeMillis() + HOME_PACKAGE_WAIT_TIMEOUT_MS
        while (isRunning && System.currentTimeMillis() < deadline) {
            val currentPackage = service.currentPackage
            if (currentPackage.isNotBlank() && currentPackage != context.packageName) {
                return true
            }
            delayWithStopCheck(100)
        }
        return false
    }

    private fun recycleStepBitmaps(
        screenshot: Bitmap,
        processedScreenshot: Bitmap,
        maskBitmap: Bitmap
    ) {
        recycleBitmap(maskBitmap)
        if (processedScreenshot !== screenshot) {
            recycleBitmap(processedScreenshot)
        }
        recycleBitmap(screenshot)
    }

    private fun recycleBitmap(bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }

    private fun buildModelInputTrace(
        maskPath: String,
        requestPayloadOverride: Any? = null
    ): String = buildString {
        appendJsonBlock(
            "模型请求-输入",
            mapOf(
                "record_type" to "模型请求-输入",
                "saved_visual_input" to mapOf(
                    "mask_image" to maskPath,
                    "note" to "The model receives this mask image plus the text payload below."
                ),
                "request_payload" to (requestPayloadOverride
                    ?: parseJsonOrText(modelProvider.lastDebugInput.ifBlank { "No model request was built." }))
            )
        )
    }

    private fun buildReadableStepLog(
        step: Int,
        screenshotMs: Long,
        ocrMs: Long,
        redactMs: Long,
        maskMs: Long,
        cloudMs: Long,
        executeMs: Long?,
        actionSummary: String,
        modelInput: String,
        modelOutput: String,
        parsedResponse: String,
        redactionReport: String,
        ocrReport: String
    ): String = buildString {
        appendLine("第${step}步运行日志")
        appendLine()
        appendJsonBlock(
            "步骤运行摘要-输出",
            mapOf(
                "record_type" to "步骤运行摘要-输出",
                "step" to step,
                "pipeline" to listOf(
                    mapOf("stage" to "截取当前屏幕", "elapsed_ms" to screenshotMs),
                    mapOf("stage" to "OCR识别界面文本", "elapsed_ms" to ocrMs),
                    mapOf("stage" to "端侧隐私脱敏和图像隐私检测", "elapsed_ms" to redactMs),
                    mapOf("stage" to "生成掩码图和定位诊断图", "elapsed_ms" to maskMs),
                    mapOf("stage" to "构造 AgentProg 上下文并请求模型", "elapsed_ms" to cloudMs),
                    mapOf(
                        "stage" to "执行动作",
                        "elapsed_ms" to executeMs,
                        "note" to if (executeMs == null) "动作执行发生在解析之后；本记录保存的是模型决策与待执行动作" else "已执行"
                    )
                ),
                "action_summary" to actionSummary
            )
        )
        appendLine()
        appendLine(modelInput)
        appendLine()
        appendJsonBlock(
            "模型响应-输出",
            mapOf(
                "record_type" to "模型响应-输出",
                "assembled_model_text" to modelOutput.ifBlank { "无模型输出" }
            )
        )
        appendLine()
        appendJsonBlock(
            "动作解析-输出",
            mapOf(
                "record_type" to "动作解析-输出",
                "parsed_response" to parsedResponse
            )
        )
        appendLine()
        appendLine(redactionReport)
        appendLine()
        appendLine(ocrReport)
    }

    private fun buildOcrReport(
        originalResults: List<OCRResult>,
        redactedResults: List<OCRResult>
    ): String {
        val regions = originalResults.mapIndexed { index, ocr ->
            val box = ocr.boundingBox
            val redactedText = redactedResults.getOrNull(index)?.text ?: "(无回填文本)"
            mapOf(
                "region_id" to "region_${index + 1}",
                "box" to listOf(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt()),
                "clickable" to ocr.isClickable,
                "editable" to ocr.isEditable,
                "ocr_output" to redactedText,
                "合并文本回填" to mapOf(
                    "record_type" to "合并文本回填-脱敏调试输出（未发送给远端模型）",
                    "redacted_text" to redactedText
                )
            )
        }
        return buildString {
            appendJsonBlock(
                "OCR识别与合并文本回填-调试输出（未发送给远端模型）",
                mapOf(
                    "record_type" to "OCR识别与合并文本回填-脱敏调试输出（未发送给远端模型）",
                    "note" to "本段仅用于执行详情展示和论文调试，文本内容已脱敏，不会拼入远端 Agent 模型请求。",
                    "region_count" to originalResults.size,
                    "regions" to regions
                )
            )
        }
    }

    private fun buildRedactionReport(
        primitiveRegions: List<MaskedRegion>,
        textBlocks: List<MaskedRegion>,
        textBlockBindings: Map<String, String>,
        semanticTextModelAudit: String,
        textModelStatus: String,
        imageModelStatus: String,
        fallbackReason: String
    ): String {
        return buildString {
            appendJsonBlock(
                "隐私文本模型-输入输出",
                mapOf(
                    "record_type" to "隐私文本模型-输入输出",
                    "model_status" to mapOf(
                        "text_model" to textModelStatus,
                        "image_model" to imageModelStatus,
                        "fallback_reason" to fallbackReason.ifBlank { "none" }
                    ),
                    "audit" to mapOf(
                        "status" to if (semanticTextModelAudit.isBlank()) "no_audit" else "redacted",
                        "note" to "模型原始审计内容可能包含端侧原文，归档时仅保留脱敏结果。"
                    )
                )
            )
            appendLine()
            appendJsonBlock(
                "隐私文本赋值-输出",
                mapOf(
                    "record_type" to "隐私文本赋值-输出",
                    "primitive_assignments" to primitiveRegions.mapIndexed { index, region ->
                        mapOf(
                            "index" to index + 1,
                            "category" to region.category,
                            "source_value" to region.placeholder,
                            "placeholder" to region.placeholder,
                            "box" to boxList(region.boundingBox)
                        )
                    },
                    "text_block_assignments" to textBlockBindings.map { (placeholder, text) ->
                        mapOf(
                            "placeholder" to placeholder,
                            "assigned_text" to sanitizeLocalLog(text, primitiveRegions)
                        )
                    },
                    "visual_mask_blocks" to textBlocks.mapIndexed { index, region ->
                        mapOf(
                            "index" to index + 1,
                            "placeholder" to region.placeholder,
                            "box" to boxList(region.boundingBox)
                        )
                    },
                    "empty" to (primitiveRegions.isEmpty() && textBlocks.isEmpty() && textBlockBindings.isEmpty())
                )
            )
        }
    }

    private fun buildPrivacyValueRecords(
        primitiveRegions: List<MaskedRegion>
    ): List<StepDataStore.PrivacyValueRecord> {
        return primitiveRegions.map { region ->
            StepDataStore.PrivacyValueRecord(
                uuid = region.uuid,
                placeholder = region.placeholder,
                originalValue = "",
                safeValue = region.placeholder,
                category = region.category,
                box = boxList(region.boundingBox),
                source = "primitive"
            )
        }
    }

    private fun buildPlaceholderReplacementRecords(
        primitiveRegions: List<MaskedRegion>,
        textBlockBindings: Map<String, String>
    ): List<StepDataStore.PlaceholderReplacementRecord> {
        val primitiveRecords = primitiveRegions.map { region ->
            StepDataStore.PlaceholderReplacementRecord(
                placeholder = region.placeholder,
                replacementValue = region.placeholder,
                category = region.category,
                source = "primitive",
                box = boxList(region.boundingBox)
            )
        }
        val textBlockRecords = textBlockBindings.map { (placeholder, assignedText) ->
            StepDataStore.PlaceholderReplacementRecord(
                placeholder = placeholder,
                replacementValue = sanitizeLocalLog(assignedText, primitiveRegions),
                category = "text_block",
                source = "text_block"
            )
        }
        return primitiveRecords + textBlockRecords
    }

    private fun buildVisualMaskRecords(
        textBlocks: List<MaskedRegion>,
        textBlockBindings: Map<String, String>
    ): List<StepDataStore.VisualMaskRecord> {
        return textBlocks.map { region ->
            StepDataStore.VisualMaskRecord(
                placeholder = region.placeholder,
                assignedText = textBlockBindings[region.placeholder].orEmpty(),
                box = boxList(region.boundingBox),
                category = region.category
            )
        }
    }

    private fun boxList(box: android.graphics.RectF?): List<Int>? {
        return if (box == null) null else listOf(
            box.left.toInt(),
            box.top.toInt(),
            box.right.toInt(),
            box.bottom.toInt()
        )
    }

    private fun formatBox(box: android.graphics.RectF?): String {
        return if (box == null) {
            "unknown"
        } else {
            "[${box.left.toInt()},${box.top.toInt()},${box.right.toInt()},${box.bottom.toInt()}]"
        }
    }

    private fun StringBuilder.appendJsonBlock(title: String, value: Any) {
        appendLine("【$title】")
        appendLine("```json")
        appendLine(detailJson.toJson(value))
        appendLine("```")
    }

    private fun parseJsonOrText(value: String): Any {
        return runCatching { JsonParser.parseString(value) }.getOrElse { value }
    }

    private fun formatParsedResponse(response: AgentResponse): String = buildString {
        val displayAction = when (response.actionType) {
            "input" -> "type/input"
            else -> response.actionType
        }
        append("动作=$displayAction")
        response.targetCoords?.let { append(", 坐标=(${it.first}, ${it.second})") }
        response.inputText?.takeIf { it.isNotBlank() }?.let { append(", 输入=$it") }
        response.appName?.takeIf { it.isNotBlank() }?.let { append(", 应用=$it") }
        response.swipeDirection?.takeIf { it.isNotBlank() }?.let { append(", 方向=$it") }
        response.reasoning?.takeIf { it.isNotBlank() }?.let { append(", 说明=$it") }
        if (response.isTaskComplete) append(", 已完成=true")
    }

    private fun sanitizeLocalLog(text: String, primitiveRegions: List<MaskedRegion>): String {
        var sanitized = text
        primitiveRegions.sortedByDescending { it.originalText.length }.forEach { region ->
            if (region.originalText.isNotEmpty()) {
                sanitized = sanitized.replace(region.originalText, region.placeholder)
            }
        }
        return sanitized
    }

    private fun buildRuntimeTasks(taskDescription: String): List<RuntimeTask> {
        val rawTasks = if (splitTaskMode) splitTaskDescription(taskDescription) else listOf(taskDescription.trim())
        return rawTasks
            .filter { it.isNotBlank() }
            .map { raw ->
                val (redacted, regions) = privacyPipeline.redactTaskText(raw)
                RuntimeTask(
                    original = raw,
                    redacted = redacted.trim(),
                    privacyRegions = regions
                )
            }
            .ifEmpty {
                val (redacted, regions) = privacyPipeline.redactTaskText(taskDescription)
                listOf(RuntimeTask(taskDescription, redacted.trim(), regions))
            }
    }

    private fun splitTaskDescription(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        val punctuation = setOf('，', '。', '；', '！', '？', ',', '.', ';', '!', '?', '\n', '\r')
        text.forEach { ch ->
            if (ch in punctuation) {
                current.toString().trim().takeIf { it.isNotBlank() }?.let { result += it }
                current.clear()
            } else {
                current.append(ch)
            }
        }
        current.toString().trim().takeIf { it.isNotBlank() }?.let { result += it }
        return result
            .flatMap { splitByConnectors(it) }
            .ifEmpty { listOf(text.trim()) }
    }

    private fun splitByConnectors(text: String): List<String> {
        val normalized = text.trim()
        if (normalized.isBlank()) return emptyList()
        return normalized
            .split(Regex("""(?=然后|再|接着|随后)"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun extractFinishMessageForMemory(modelOutput: String): String? {
        val marker = "finish(message="
        val start = modelOutput.indexOf(marker, ignoreCase = true)
        if (start < 0) return modelOutput.take(180).takeIf { it.isNotBlank() }
        val afterMarker = modelOutput.substring(start + marker.length).trim()
        return afterMarker
            .trimStart('"', '\'')
            .substringBeforeLast(")")
            .trimEnd('"', '\'')
            .take(180)
            .takeIf { it.isNotBlank() }
    }

    private fun shouldAutoAdvanceSubTaskAfterAction(
        success: Boolean,
        actionType: String,
        currentTaskGoal: String,
        currentTaskIndex: Int,
        totalTaskCount: Int
    ): Boolean {
        if (!splitTaskMode || totalTaskCount <= 1 || currentTaskIndex + 1 >= totalTaskCount) return false
        if (!success) return false
        if (actionType in setOf("wait", "finish", "input")) return false

        val goal = currentTaskGoal.lowercase()
        val isSimpleNavigation = containsAny(goal, listOf("打开", "点击", "进入", "切换", "选择", "返回", "回到"))
        val needsExplicitFinish = containsAny(
            goal,
            listOf("分析", "了解", "查看", "总结", "识别", "输入", "填写", "填入", "提交", "保存", "搜索")
        )
        return isSimpleNavigation && !needsExplicitFinish
    }

    private fun tappedEditableElement(
        response: AgentResponse,
        snapshot: com.privacy.agent.perception.ScreenSnapshot
    ): Boolean {
        val coords = response.targetCoords ?: return false
        val elementHit = snapshot.elements.any { element ->
            element.isEditable &&
                element.bounds.contains(coords.first, coords.second)
        }
        if (elementHit) return true

        val x = coords.first.toFloat()
        val y = coords.second.toFloat()
        return snapshot.ocrResults.any { ocr ->
            ocr.isEditable && ocr.boundingBox.contains(x, y)
        }
    }

    private fun shouldRejectPrematureFillFinish(
        taskGoal: String,
        currentSubTaskHadInput: Boolean
    ): Boolean {
        if (currentSubTaskHadInput) return false
        return shouldExpandFillTask(taskGoal)
    }

    private fun isAnalysisOnlyTask(taskGoal: String): Boolean {
        val goal = taskGoal.lowercase()
        return containsAny(goal, listOf("分析", "识别", "总结", "字段计划", "不要操作", "不要输出建议", "只返回"))
    }

    private fun shouldExpandFillTask(taskGoal: String): Boolean {
        val goal = taskGoal.lowercase()
        if (!containsAny(goal, listOf("填", "输入", "填写", "填入", "录入"))) return false
        return !containsAny(goal, listOf("打开", "进入", "切换", "跳转", "来到"))
    }

    private data class FillVerification(
        val expected: Set<String> = emptySet(),
        val matched: Set<String> = emptySet(),
        val missing: Set<String> = emptySet()
    ) {
        val complete: Boolean
            get() = expected.isNotEmpty() && missing.isEmpty()
    }

    private fun inferExpectedFillFields(
        taskGoal: String,
        savedFields: List<Pair<String, String>>,
        ocrResults: List<OCRResult>
    ): Set<String> {
        if (savedFields.isEmpty()) return emptySet()
        val savedLabels = savedFields.map { canonicalFillField(it.first) }.toSet()
        val requested = savedLabels.filter { field ->
            fieldAliases(field).any { taskGoal.contains(it, ignoreCase = true) }
        }.toSet()
        if (requested.isNotEmpty()) return requested

        val screenText = ocrResults.joinToString("\n") { it.text }
        val visible = savedLabels.filter { field ->
            fieldAliases(field).any { screenText.contains(it, ignoreCase = true) }
        }.toSet()
        return visible.ifEmpty { savedLabels }
    }

    private fun buildFillFieldTasksFromPlan(
        originalTask: RuntimeTask,
        plan: String,
        savedFields: List<Pair<String, String>>
    ): List<RuntimeTask> {
        val savedMap = savedFields.associate { canonicalFillField(it.first) to it.second }
        val tasks = linkedMapOf<String, RuntimeTask>()
        savedMap.forEach { (field, placeholder) ->
            if (planContainsFieldPlaceholder(plan, field, placeholder)) {
                addFillMicroTasks(tasks, originalTask, field, placeholder)
            }
        }
        return tasks.values.toList()
    }

    private fun buildFillFieldTasksFromVisibleForm(
        originalTask: RuntimeTask,
        savedFields: List<Pair<String, String>>,
        ocrResults: List<OCRResult>
    ): List<RuntimeTask> {
        val screenText = ocrResults.joinToString("\n") { it.text }
        val tasks = linkedMapOf<String, RuntimeTask>()
        savedFields.forEach { (label, placeholder) ->
            val field = canonicalFillField(label)
            val visibleOnScreen = fieldAliases(field).any { alias ->
                screenText.contains(alias, ignoreCase = true)
            }
            if (visibleOnScreen) {
                addFillMicroTasks(tasks, originalTask, field, placeholder)
            }
        }
        return tasks.values.toList()
    }

    private fun addFillMicroTasks(
        tasks: MutableMap<String, RuntimeTask>,
        originalTask: RuntimeTask,
        field: String,
        placeholder: String
    ) {
        tasks["focus:$field"] = RuntimeTask(
            original = "${originalTask.original} - 聚焦$field",
            redacted = "点击${field}文本框并聚焦",
            privacyRegions = originalTask.privacyRegions
        )
        tasks["type:$field"] = RuntimeTask(
            original = "${originalTask.original} - 输入$field",
            redacted = "在当前已聚焦的${field}字段输入$placeholder",
            privacyRegions = originalTask.privacyRegions
        )
    }

    private fun planMentionsVisibleFieldAndPlaceholder(plan: String, field: String, placeholder: String): Boolean {
        val hasField = fieldAliases(field).any { plan.contains(it, ignoreCase = true) }
        val hasPlaceholder = placeholderVariants(placeholder).any { plan.contains(it, ignoreCase = true) }
        return hasField && hasPlaceholder
    }

    private fun planContainsFieldPlaceholder(plan: String, field: String, placeholder: String): Boolean {
        val aliases = fieldAliases(field)
        val variants = placeholderVariants(placeholder)
        for (alias in aliases) {
            var searchFrom = 0
            while (true) {
                val index = plan.indexOf(alias, startIndex = searchFrom, ignoreCase = true)
                if (index < 0) break
                val segmentStart = (index - 48).coerceAtLeast(0)
                val segment = plan.substring(segmentStart, (index + 120).coerceAtMost(plan.length))
                if (!isNegativeFillPlanSegment(segment) &&
                    variants.any { segment.contains(it, ignoreCase = true) }
                ) return true
                searchFrom = index + alias.length
            }
        }
        return false
    }

    private fun isNegativeFillPlanSegment(segment: String): Boolean {
        return containsAny(
            segment,
            listOf(
                "缺少", "没有", "未显示", "没看到", "找不到", "不在当前", "建议", "可能", "隐藏",
                "用户提供", "已知内容", "隐私内容", "隐私字段", "提到的", "对比"
            )
        )
    }

    private fun placeholderVariants(placeholder: String): List<String> {
        val trimmed = placeholder.trim()
        val legacyInner = trimmed
            .removePrefix("【")
            .removeSuffix("】")
            .removePrefix("[")
            .removeSuffix("]")
        val variants = mutableListOf(trimmed, "【$legacyInner】", "[$legacyInner]")
        if (trimmed.matches(Regex("""(?i)^(?:PHONE|NAME|ADDRESS|EMAIL|ID_CARD|BANK_CARD|CODE|ORDER|ACCOUNT|FINANCIAL|TEXT|SENSITIVE|VISUAL|MEDICAL|P|S|C)_\d+$"""))) {
            variants += trimmed.lowercase()
            variants += trimmed.uppercase()
        }
        return variants.distinct()
    }

    private fun verifyCurrentFillState(
        expectedFields: Set<String>,
        savedFields: List<Pair<String, String>>,
        ocrResults: List<OCRResult>,
        redactedOcrResults: List<OCRResult>,
        textBlockBindings: Map<String, String>
    ): FillVerification {
        if (expectedFields.isEmpty()) return FillVerification()

        val savedMap = savedFields.associate { canonicalFillField(it.first) to it.second }
        val originalText = ocrResults.joinToString("\n") { it.text }
        val redactedText = buildString {
            append(redactedOcrResults.joinToString("\n") { it.text })
            append('\n')
            append(textBlockBindings.values.joinToString("\n"))
        }

        val matched = expectedFields.filter { field ->
            val placeholder = savedMap[field] ?: return@filter false
            val original = privacyPipeline.restoreText(placeholder)
            redactedText.contains(placeholder) ||
                (original.isNotBlank() && original != placeholder && originalText.contains(original))
        }.toSet()

        return FillVerification(
            expected = expectedFields,
            matched = matched,
            missing = expectedFields - matched
        )
    }

    private fun guardFillInputText(
        response: AgentResponse,
        isFillTask: Boolean,
        savedFields: List<Pair<String, String>>,
        fillVerification: FillVerification
    ): String? {
        val inputText = response.inputText ?: return null
        if (!isFillTask || !response.actionType.equals("input", ignoreCase = true)) {
            return inputText
        }

        val savedMap = savedFields.associate { canonicalFillField(it.first) to it.second }
        val allowedPlaceholders = savedMap.values.toSet()
        if (inputText in allowedPlaceholders) return inputText

        val preferredField = fillVerification.missing.firstOrNull()
            ?: fillVerification.expected.firstOrNull()
        val preferredPlaceholder = preferredField?.let { savedMap[it] }
        if (!preferredPlaceholder.isNullOrBlank()) return preferredPlaceholder

        return allowedPlaceholders.firstOrNull() ?: inputText
    }

    private fun buildInputFieldContext(
        response: AgentResponse,
        isFillTask: Boolean,
        fillVerification: FillVerification,
        ocrResults: List<OCRResult>,
        targetCoords: Pair<Int, Int>?
    ): PrivacyGatekeeper.InputFieldContext? {
        if (!response.actionType.equals("input", ignoreCase = true)) return null

        val fieldLabel = when {
            isFillTask && fillVerification.missing.isNotEmpty() ->
                fillVerification.missing.first()
            isFillTask && fillVerification.expected.isNotEmpty() ->
                fillVerification.expected.first()
            else -> findOcrFieldLabelNearCoords(ocrResults, targetCoords)
        } ?: return null

        return PrivacyGatekeeper.InputFieldContext(fieldLabel = fieldLabel)
    }

    private fun findOcrFieldLabelNearCoords(
        ocrResults: List<OCRResult>,
        coords: Pair<Int, Int>?
    ): String? {
        if (coords == null) return null
        val (x, y) = coords
        val fieldKeywords = listOf("姓名", "名字", "手机", "电话", "邮箱", "身份证", "地址", "住址", "联系人")

        return ocrResults
            .asSequence()
            .filter { ocr ->
                val box = ocr.boundingBox
                val centerY = (box.top + box.bottom) / 2f
                val verticalNear = kotlin.math.abs(centerY - y) <= 180f
                val horizontalNear = box.right <= x + 260f
                verticalNear && horizontalNear
            }
            .map { it.text.trim() }
            .firstOrNull { text -> fieldKeywords.any { keyword -> text.contains(keyword) } }
            ?.let { FillFieldCategory.canonicalField(it) }
    }

    private fun canonicalFillField(label: String): String {
        return FillFieldCategory.canonicalField(label)
    }

    private fun fieldAliases(field: String): List<String> {
        return when (field) {
            "姓名" -> listOf("姓名", "名字", "请输入姓名")
            "手机号" -> listOf("手机号", "手机", "电话", "联系电话", "请输入手机号")
            "邮箱" -> listOf("邮箱", "电子邮箱", "请输入邮箱")
            "身份证" -> listOf("身份证", "身份证号", "请输入身份证")
            "家庭地址" -> listOf("家庭地址", "详细地址", "地址", "住址", "请输入详细地址")
            "紧急联系人" -> listOf("紧急联系人", "联系人")
            else -> listOf(field)
        }
    }

    private fun containsAny(text: String, needles: List<String>): Boolean {
        return needles.any { text.contains(it.lowercase()) }
    }

    private fun requiresTargetCoordinates(actionType: String): Boolean {
        return actionType.lowercase() in setOf("tap", "double_tap", "long_press", "swipe", "scroll")
    }

    private fun countCloudRawPrivacyExposure(
        cloudInput: String,
        regions: List<MaskedRegion>
    ): Int {
        if (cloudInput.isBlank() || regions.isEmpty()) return 0
        return regions
            .asSequence()
            .map { it.originalText.trim() }
            .filter { it.length >= 2 }
            .distinct()
            .count { cloudInput.contains(it) }
    }

    private fun buildAgentObservation(
        step: Int,
        ocrResults: List<OCRResult>,
        maskedRegions: List<MaskedRegion>,
        imageDetectionCount: Int,
        primitiveRegions: List<MaskedRegion> = emptyList(),
        textBlockBindings: Map<String, String> = emptyMap()
    ): PrivacyAgentProgram.AgentObservation {
        val screenSummary = buildString {
            appendLine("step=$step")
            appendLine("当前状态：")
            appendLine("- text_privacy_regions=${maskedRegions.size}")
            appendLine("- image_privacy_regions=$imageDetectionCount")
        }
        return PrivacyAgentProgram.AgentObservation(
            step = step,
            screenSummary = screenSummary,
            textBlocks = textBlockBindings,
            privacyTokens = primitiveRegions.associate { it.placeholder to it.category },
            actionHints = buildActionHints(ocrResults)
        )
    }

    private fun buildActionHints(ocrResults: List<OCRResult>): List<String> {
        val clickableCount = ocrResults.count { it.isClickable }
        val editableCount = ocrResults.count { it.isEditable }
        return buildList {
            if (clickableCount > 0) add("clickable_elements=$clickableCount")
            if (editableCount > 0) add("editable_elements=$editableCount")
        }
    }
}
