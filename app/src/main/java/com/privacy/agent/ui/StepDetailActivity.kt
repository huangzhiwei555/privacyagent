package com.privacy.agent.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.privacy.agent.databinding.ActivityStepDetailBinding
import com.privacy.agent.util.StepDataStore
import com.privacy.agent.util.StepImageLoader
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 步骤详情页 —— 展示每步的截图、掩码图、OCR结果、动作
 * 用于毕设演示和论文案例分析
 */
class StepDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStepDetailBinding
    private var currentStep = 0
    private var renderJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStepDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarSteps.setNavigationOnClickListener { finish() }

        StepDataStore.load(this)

        currentStep = intent.getIntExtra("step_index", 0)

        binding.btnPrev.setOnClickListener {
            if (currentStep > 0) {
                currentStep--
                showStep(currentStep)
            }
        }

        binding.btnNext.setOnClickListener {
            if (currentStep < StepDataStore.stepCount() - 1) {
                currentStep++
                showStep(currentStep)
            }
        }

        if (StepDataStore.stepCount() > 0) {
            showStep(currentStep)
        } else {
            binding.tvStepIndicator.text = "暂无步骤数据"
            binding.btnPrev.isEnabled = false
            binding.btnNext.isEnabled = false
            binding.tvActionInfo.text = "执行动作: 无"
            binding.tvReadableLog.text = "暂无运行日志"
            binding.tvReasoning.text = "暂无推理信息"
        }
    }

    override fun onDestroy() {
        renderJob?.cancel()
        clearImageViews()
        super.onDestroy()
    }

    private fun showStep(index: Int) {
        val step = StepDataStore.getStep(index) ?: return
        val total = StepDataStore.stepCount()

        binding.tvStepIndicator.text = "第 ${step.stepIndex} 步 / 共 ${total} 步"
        binding.btnPrev.isEnabled = index > 0
        binding.btnNext.isEnabled = index < total - 1

        binding.tvOcrInfo.text = "OCR识别: ${step.ocrCount} 个文本区域"
        binding.tvPrivacyInfo.text = "隐私检测: 文本${step.redactedCount}个, 图像${step.imageDetections}个"
        val actionText = StepDataStore.formatAction(step)
        binding.tvActionInfo.text = if (step.actionX != null && step.actionY != null) {
            "执行动作: $actionText"
        } else {
            "执行动作: $actionText（本步无点击坐标）"
        }
        binding.tvDuration.text = "耗时: ${step.durationMs}ms"
        binding.tvReadableLog.text = buildString {
            append(step.readableLog ?: buildLegacyReadableLog(step))
            val gatekeeperText = buildGatekeeperText(step)
            if (gatekeeperText.isNotBlank()) {
                appendLine()
                appendLine()
                append(gatekeeperText)
            }
        }
        binding.tvReasoning.text = buildReasoningText(step)

        clearImageViews()
        binding.tvOcrInfo.append(" · 图片加载中…")

        renderJob?.cancel()
        renderJob = lifecycleScope.launch {
            val screenshot = withContext(Dispatchers.IO) {
                step.screenshotPath?.let { path ->
                    StepImageLoader.decode(path)?.let { markActionTarget(it, step) }
                }
            }
            val mask = withContext(Dispatchers.IO) {
                step.maskPath?.let { StepImageLoader.decode(it) }
            }
            val debug = withContext(Dispatchers.IO) {
                step.debugPath?.let { StepImageLoader.decode(it) }
            }

            binding.ivScreenshot.setImageBitmap(screenshot)
            binding.ivMask.setImageBitmap(mask)
            binding.ivDebugOverlay.setImageBitmap(debug)
            binding.tvOcrInfo.text = "OCR识别: ${step.ocrCount} 个文本区域"
        }
    }

    private fun clearImageViews() {
        binding.ivScreenshot.setImageDrawable(null)
        binding.ivMask.setImageDrawable(null)
        binding.ivDebugOverlay.setImageDrawable(null)
    }

    private fun buildReasoningText(step: StepDataStore.StepData): String {
        step.reasoning?.takeIf { it.isNotBlank() }?.let { return it }
        step.modelOutput?.takeIf { it.isNotBlank() }?.let { output ->
            splitOpenAutoGlmThinking(output)?.let { return it }

            val think = Regex("""<think>(.*?)</think>""", RegexOption.DOT_MATCHES_ALL)
                .find(output)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
            if (!think.isNullOrBlank()) return think

            val answer = Regex("""<answer>(.*?)</answer>""", RegexOption.DOT_MATCHES_ALL)
                .find(output)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
            return buildString {
                appendLine("模型未返回 <think> 推理过程。")
                if (!answer.isNullOrBlank()) {
                    appendLine("动作正文: $answer")
                } else {
                    appendLine("模型输出: ${output.take(500)}")
                }
            }.trim()
        }
        return "模型未返回推理过程"
    }

    private fun splitOpenAutoGlmThinking(output: String): String? {
        val finishIndex = output.indexOf("finish(message=", ignoreCase = true)
        if (finishIndex >= 0) {
            return output.substring(0, finishIndex)
                .replace("<think>", "")
                .replace("</think>", "")
                .replace("<answer>", "")
                .trim()
                .takeIf { it.isNotBlank() }
        }

        val doIndex = output.indexOf("do(action=", ignoreCase = true)
        if (doIndex >= 0) {
            return output.substring(0, doIndex)
                .replace("<think>", "")
                .replace("</think>", "")
                .replace("<answer>", "")
                .trim()
                .takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun buildLegacyReadableLog(step: StepDataStore.StepData): String = buildString {
        appendLine("步骤: 第 ${step.stepIndex} 步")
        appendLine("OCR文本区域: ${step.ocrCount}")
        appendLine("隐私检测: 文本${step.redactedCount}个, 图像${step.imageDetections}个")
        appendLine("动作: ${StepDataStore.formatAction(step)}")
        appendLine("耗时: ${step.durationMs}ms")
        appendLine()
        appendLine("模型说明:")
        appendLine(step.reasoning ?: "无")
    }

    private fun buildGatekeeperText(step: StepDataStore.StepData): String {
        if (step.gatekeeperEvents.isEmpty() && step.blockedReason.isNullOrBlank()) return ""
        return buildString {
            appendLine("守门事件:")
            step.blockedReason?.takeIf { it.isNotBlank() }?.let {
                appendLine("- blocked_reason=$it")
            }
            step.gatekeeperEvents.forEachIndexed { index, event ->
                append("- ${index + 1}. stage=${event.stage}, event=${event.event}")
                append(", blocked=${event.blocked}")
                if (event.exposureCount > 0) append(", exposure=${event.exposureCount}")
                event.reason?.takeIf { it.isNotBlank() }?.let { append(", reason=$it") }
                event.safeInputText?.takeIf { it.isNotBlank() }?.let { append(", safe_input=$it") }
                event.restoredInputText?.takeIf { it.isNotBlank() }?.let { append(", restored_input=$it") }
                if (event.x != null && event.y != null) append(", xy=(${event.x},${event.y})")
                appendLine()
            }
        }.trim()
    }

    private fun markActionTarget(source: Bitmap, step: StepDataStore.StepData): Bitmap {
        val x = step.actionX ?: return source
        val y = step.actionY ?: return source

        val mutable = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(mutable)
        val minSide = min(mutable.width, mutable.height).toFloat()
        val radius = (minSide * 0.04f).coerceIn(24f, 72f)

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 255, 0, 0)
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.2f).coerceIn(4f, 14f)
        }
        val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.YELLOW
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.12f).coerceIn(3f, 10f)
        }

        val cx = x.toFloat().coerceIn(0f, (mutable.width - 1).toFloat())
        val cy = y.toFloat().coerceIn(0f, (mutable.height - 1).toFloat())
        canvas.drawCircle(cx, cy, radius, fill)
        canvas.drawCircle(cx, cy, radius, stroke)
        canvas.drawLine(cx - radius, cy, cx + radius, cy, cross)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, cross)
        return mutable
    }
}
