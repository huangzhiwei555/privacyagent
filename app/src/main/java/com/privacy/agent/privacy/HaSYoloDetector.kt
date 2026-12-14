package com.privacy.agent.privacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.privacy.agent.util.ModelManager
import java.nio.FloatBuffer

/**
 * HaS-YOLO图像隐私检测器 —— 视觉层隐私过滤
 * 基于HaS-YOLO11-seg模型检测人脸、证件、二维码等视觉敏感区域
 * 21个类别: biometric_face, id_card, bank_card, qr_code, license_plate 等
 */
class HaSYoloDetector(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "privacy_agent"
        private const val PREF_ENABLE_YOLO_IMAGE_MODEL = "enable_yolo_image_model"
        private const val INPUT_SIZE = 640
        private const val CONF_THRESHOLD = 0.25f
        private const val IOU_THRESHOLD = 0.45f
        private const val NEAR_FULL_SCREEN_AREA_RATIO = 0.30f
        private const val LARGE_DOCUMENT_AREA_RATIO = 0.22f
        // 在手机截屏场景下忽略的类别（整个画面本身就是屏幕）
        private val IGNORED_CLASSES = setOf(
            "mobile_screen", "monitor_screen", "whiteboard", "paper"
        )
        private val DOCUMENT_LIKE_CLASSES = setOf(
            "receipt", "invoice", "document", "bank_statement", "bill", "ticket"
        )
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var labels: List<String> = emptyList()
    private var isInitialized = false
    private var segmentationEnabled = false
    private var maskCoeffCount = 0

    /** Logged after init; documents ONNX I/O for debugging. */
    var modelIoSummary: String = ""
        private set

    /**
     * 初始化ONNX模型
     * @return 是否初始化成功
     */
    var lastError: String? = null
        private set

    fun init(): Boolean {
        return try {
            val enabled = context
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLE_YOLO_IMAGE_MODEL, true)
            if (!enabled) {
                lastError = "disabled by model config"
                isInitialized = false
                return false
            }

            val modelPath = ModelManager.getModelPath(context, "has_image_onnx/sensitive_seg_best.onnx")
            val labelsPath = ModelManager.getModelPath(context, "has_image_onnx/labels.txt")

            labels = java.io.File(labelsPath).readLines().map {
                it.substringAfter(":").trim()
            }

            ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
            }
            ortSession = ortEnv!!.createSession(modelPath, opts)
            inspectModelIo(ortSession!!)
            isInitialized = true
            lastError = null
            true
        } catch (e: Exception) {
            val msg = "${e.javaClass.simpleName}: ${e.message}"
            android.util.Log.e("HaSYolo", "模型加载失败: $msg", e)
            lastError = msg
            isInitialized = false
            false
        }
    }

    /**
     * 检测图像中的隐私敏感区域
     */
    fun detectPrivacyRegions(bitmap: Bitmap): List<DetectionResult> {
        if (!isInitialized) return emptyList()

        val session = ortSession ?: return emptyList()
        val env = ortEnv ?: return emptyList()

        // 预处理: 缩放到640x640并归一化
        val (inputTensor, scaleX, scaleY, padX, padY) = preprocessImage(bitmap, env)

        // 推理 — YOLO11-seg 导出为 output0(检测+掩码系数) + output1(掩码原型)
        val results = session.run(mapOf("images" to inputTensor))
        val outputTensor = results[0] as OnnxTensor
        val protoTensor = if (results.size() > 1) results[1] as? OnnxTensor else null

        // 后处理: 解析检测框，若有分割头则用掩码精修框
        val detections = postprocess(
            output = outputTensor.floatBuffer,
            shape = outputTensor.info.shape,
            maskProtos = protoTensor?.floatBuffer,
            protoShape = protoTensor?.info?.shape,
            origW = bitmap.width,
            origH = bitmap.height,
            scale = scaleX,
            padX = padX,
            padY = padY
        )

        inputTensor.close()
        protoTensor?.close()
        results.close()

        return detections.filter { isUsefulPrivacyDetection(it, bitmap.width, bitmap.height) }
    }

    /** 获取检测到的边界框列表（兼容旧接口） */
    fun detectPrivacyBoxes(bitmap: Bitmap): List<RectF> {
        return detectPrivacyRegions(bitmap).map { it.box }
    }

    /**
     * 预处理图像: letterbox缩放 + 归一化
     */
    private fun preprocessImage(
        bitmap: Bitmap, env: OrtEnvironment
    ): PreprocessResult {
        val origW = bitmap.width.toFloat()
        val origH = bitmap.height.toFloat()

        // letterbox缩放: 保持宽高比
        val scale = minOf(INPUT_SIZE / origW, INPUT_SIZE / origH)
        val newW = (origW * scale).toInt()
        val newH = (origH * scale).toInt()
        val padX = (INPUT_SIZE - newW) / 2f
        val padY = (INPUT_SIZE - newH) / 2f

        // 缩放图像
        val scaled = Bitmap.createScaledBitmap(bitmap, newW, newH, true)

        // 创建640x640画布，灰色填充
        val padded = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(padded)
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(scaled, padX, padY, null)
        scaled.recycle()

        // 转为CHW float数组并归一化到[0,1]
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        padded.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        padded.recycle()

        val floatBuffer = FloatBuffer.allocate(3 * INPUT_SIZE * INPUT_SIZE)
        val area = INPUT_SIZE * INPUT_SIZE
        // R通道
        for (i in 0 until area) {
            floatBuffer.put((pixels[i] shr 16 and 0xFF) / 255f)
        }
        // G通道
        for (i in 0 until area) {
            floatBuffer.put((pixels[i] shr 8 and 0xFF) / 255f)
        }
        // B通道
        for (i in 0 until area) {
            floatBuffer.put((pixels[i] and 0xFF) / 255f)
        }
        floatBuffer.rewind()

        val shape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        val tensor = OnnxTensor.createTensor(env, floatBuffer, shape)

        return PreprocessResult(tensor, scale, scale, padX, padY)
    }

    /**
     * 后处理: 解析 YOLO 输出并应用 NMS。
     * 检测头 shape: [1, 4+numClasses(+maskDim), numBoxes]；分割模型另有 protos [1, 32, 160, 160]。
     */
    private fun postprocess(
        output: FloatBuffer,
        shape: LongArray,
        maskProtos: FloatBuffer?,
        protoShape: LongArray?,
        origW: Int,
        origH: Int,
        scale: Float,
        padX: Float,
        padY: Float
    ): List<DetectionResult> {
        output.rewind()
        maskProtos?.rewind()
        val numClasses = labels.size
        val numChannels = shape[1].toInt()
        val numBoxes = shape[2].toInt()
        val maskDim = (numChannels - 4 - numClasses).coerceAtLeast(0)
        val useSegmentation = segmentationEnabled && maskDim > 0 && maskProtos != null && protoShape != null

        val data = FloatArray(numChannels * numBoxes)
        output.get(data)

        val rawDetections = mutableListOf<RawDetection>()

        for (i in 0 until numBoxes) {
            val cx = data[0 * numBoxes + i]
            val cy = data[1 * numBoxes + i]
            val w = data[2 * numBoxes + i]
            val h = data[3 * numBoxes + i]

            var maxConf = 0f
            var maxClassId = 0
            for (c in 0 until numClasses) {
                val conf = data[(4 + c) * numBoxes + i]
                if (conf > maxConf) {
                    maxConf = conf
                    maxClassId = c
                }
            }

            if (maxConf < CONF_THRESHOLD) continue

            val x1 = ((cx - w / 2f) - padX) / scale
            val y1 = ((cy - h / 2f) - padY) / scale
            val x2 = ((cx + w / 2f) - padX) / scale
            val y2 = ((cy + h / 2f) - padY) / scale

            val box = RectF(
                x1.coerceIn(0f, origW.toFloat()),
                y1.coerceIn(0f, origH.toFloat()),
                x2.coerceIn(0f, origW.toFloat()),
                y2.coerceIn(0f, origH.toFloat())
            )

            if (box.width() <= 0f || box.height() <= 0f) continue

            val className = labels.getOrElse(maxClassId) { "unknown" }
            val coeffs = if (useSegmentation) {
                FloatArray(maskDim) { k -> data[(4 + numClasses + k) * numBoxes + i] }
            } else {
                null
            }
            rawDetections += RawDetection(box, maxConf, maxClassId, className, coeffs)
        }

        return nmsRaw(rawDetections).map { raw ->
            val refinedBox = if (useSegmentation && raw.maskCoeffs != null) {
                refineBoxWithMask(
                    raw.box,
                    raw.maskCoeffs,
                    maskProtos!!,
                    protoShape!!,
                    origW,
                    origH,
                    scale,
                    padX,
                    padY
                )
            } else {
                raw.box
            }
            DetectionResult(refinedBox, raw.confidence, raw.classId, raw.className)
        }
    }

    private fun inspectModelIo(session: OrtSession) {
        val inputs = session.inputNames.joinToString { name ->
            val info = session.inputInfo[name]?.info as? ai.onnxruntime.TensorInfo
            "$name=${info?.shape?.contentToString() ?: "?"}"
        }
        val outputs = session.outputNames.joinToString { name ->
            val info = session.outputInfo[name]?.info as? ai.onnxruntime.TensorInfo
            "$name=${info?.shape?.contentToString() ?: "?"}"
        }
        modelIoSummary = "inputs=[$inputs] outputs=[$outputs]"
        android.util.Log.i("HaSYolo", modelIoSummary)

        val firstOutput = session.outputInfo.values.firstOrNull()?.info as? ai.onnxruntime.TensorInfo
        val numClasses = labels.size
        val channels = firstOutput?.shape?.getOrNull(1)?.toInt() ?: 0
        maskCoeffCount = (channels - 4 - numClasses).coerceAtLeast(0)
        segmentationEnabled = session.outputNames.size >= 2 && maskCoeffCount > 0
        if (segmentationEnabled) {
            android.util.Log.i(
                "HaSYolo",
                "segmentation head enabled: maskCoeffCount=$maskCoeffCount"
            )
        }
    }

    private fun refineBoxWithMask(
        detBox: RectF,
        coeffs: FloatArray,
        protos: FloatBuffer,
        protoShape: LongArray,
        origW: Int,
        origH: Int,
        scale: Float,
        padX: Float,
        padY: Float
    ): RectF {
        if (protoShape.size < 4) return detBox
        val protoChannels = protoShape[1].toInt()
        val protoH = protoShape[2].toInt()
        val protoW = protoShape[3].toInt()
        if (protoChannels <= 0 || protoH <= 0 || protoW <= 0) return detBox

        val protoData = FloatArray(protoChannels * protoH * protoW)
        protos.rewind()
        protos.get(protoData)

        val letterLeft = detBox.left * scale + padX
        val letterTop = detBox.top * scale + padY
        val letterRight = detBox.right * scale + padX
        val letterBottom = detBox.bottom * scale + padY
        val protoScale = INPUT_SIZE.toFloat() / protoW

        val xStart = (letterLeft / protoScale).toInt().coerceIn(0, protoW - 1)
        val xEnd = (letterRight / protoScale).toInt().coerceIn(0, protoW - 1)
        val yStart = (letterTop / protoScale).toInt().coerceIn(0, protoH - 1)
        val yEnd = (letterBottom / protoScale).toInt().coerceIn(0, protoH - 1)
        if (xStart > xEnd || yStart > yEnd) return detBox

        var minX = protoW
        var minY = protoH
        var maxX = -1
        var maxY = -1
        for (py in yStart..yEnd) {
            for (px in xStart..xEnd) {
                var sum = 0f
                val limit = minOf(coeffs.size, protoChannels)
                for (k in 0 until limit) {
                    sum += coeffs[k] * protoData[k * protoH * protoW + py * protoW + px]
                }
                if (sigmoid(sum) >= 0.5f) {
                    if (px < minX) minX = px
                    if (py < minY) minY = py
                    if (px > maxX) maxX = px
                    if (py > maxY) maxY = py
                }
            }
        }
        if (maxX < minX || maxY < minY) return detBox

        val refined = RectF(
            ((minX * protoScale - padX) / scale).coerceIn(0f, origW.toFloat()),
            ((minY * protoScale - padY) / scale).coerceIn(0f, origH.toFloat()),
            (((maxX + 1) * protoScale - padX) / scale).coerceIn(0f, origW.toFloat()),
            (((maxY + 1) * protoScale - padY) / scale).coerceIn(0f, origH.toFloat())
        )
        return if (refined.width() > 0f && refined.height() > 0f) refined else detBox
    }

    private fun sigmoid(value: Float): Float {
        return (1.0 / (1.0 + kotlin.math.exp(-value.toDouble()))).toFloat()
    }

    /** 非极大值抑制 */
    private fun nmsRaw(detections: List<RawDetection>): List<RawDetection> {
        val sorted = detections.sortedByDescending { it.confidence }.toMutableList()
        val result = mutableListOf<RawDetection>()

        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            result.add(best)
            sorted.removeAll { iou(best.box, it.box) > IOU_THRESHOLD }
        }
        return result
    }

    /** 非极大值抑制 */
    private fun nms(detections: List<DetectionResult>): List<DetectionResult> {
        val sorted = detections.sortedByDescending { it.confidence }.toMutableList()
        val result = mutableListOf<DetectionResult>()

        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            result.add(best)
            sorted.removeAll { iou(best.box, it.box) > IOU_THRESHOLD }
        }
        return result
    }

    private fun isUsefulPrivacyDetection(
        detection: DetectionResult,
        imageWidth: Int,
        imageHeight: Int
    ): Boolean {
        if (detection.className in IGNORED_CLASSES) return false

        val imageArea = (imageWidth * imageHeight).toFloat().coerceAtLeast(1f)
        val boxAreaRatio = detection.box.width() * detection.box.height() / imageArea

        // Phone screenshots are already a UI canvas. If a detector marks most of
        // the screen as one object, the cloud agent loses the whole GUI state.
        if (boxAreaRatio >= NEAR_FULL_SCREEN_AREA_RATIO) return false

        // Document-like classes are useful when they are localized content, but
        // often false-positive on text-heavy app pages. Keep small receipts,
        // filter page-sized ones.
        if (detection.className in DOCUMENT_LIKE_CLASSES && boxAreaRatio >= LARGE_DOCUMENT_AREA_RATIO) {
            return false
        }

        return true
    }

    /** 计算IoU */
    private fun iou(a: RectF, b: RectF): Float {
        val interLeft = maxOf(a.left, b.left)
        val interTop = maxOf(a.top, b.top)
        val interRight = minOf(a.right, b.right)
        val interBottom = minOf(a.bottom, b.bottom)
        val interArea = maxOf(0f, interRight - interLeft) * maxOf(0f, interBottom - interTop)
        val unionArea = a.width() * a.height() + b.width() * b.height() - interArea
        return if (unionArea > 0) interArea / unionArea else 0f
    }

    /** 在截图上遮蔽检测到的隐私区域 */
    fun maskRegions(bitmap: Bitmap, regions: List<RectF>): Bitmap {
        if (regions.isEmpty()) return bitmap

        val mutable = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(mutable)
        val paint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }
        regions.forEach { canvas.drawRect(it, paint) }
        return mutable
    }

    fun release() {
        ortSession?.close()
        ortEnv?.close()
        ortSession = null
        ortEnv = null
        isInitialized = false
    }

    fun isUsingModel(): Boolean = isInitialized

    /** 预处理结果 */
    private data class PreprocessResult(
        val tensor: OnnxTensor,
        val scaleX: Float,
        val scaleY: Float,
        val padX: Float,
        val padY: Float
    )

    private data class RawDetection(
        val box: RectF,
        val confidence: Float,
        val classId: Int,
        val className: String,
        val maskCoeffs: FloatArray?
    )

    /** 检测结果 */
    data class DetectionResult(
        val box: RectF,
        val confidence: Float,
        val classId: Int,
        val className: String
    )
}
