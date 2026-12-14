package com.privacy.agent.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import java.io.File
import java.io.FileOutputStream

class OCRProcessor {

    companion object {
        private const val TAG = "OCRProcessor"
        private const val PREFS_NAME = "privacy_agent"
        private const val PREF_ENABLE_PPOCR_ENGINE = "enable_ppocr_engine"
        private const val PPOCR_DIR = "ppocr_lite"
        private const val BINARY_SO = "libppocr_demo.so"
        private const val DET_MODEL = "models/PP-OCRv5_mobile_det.nb"
        private const val REC_MODEL = "models/PP-OCRv5_mobile_rec.nb"
        private const val CLS_MODEL = "models/PP-LCNet_x0_25_textline_ori.nb"
        private const val LABEL_FILE = "labels/ppocr_keys_ocrv5.txt"
        private const val CONFIG_FILE = "config.txt"
        private const val TMP_INPUT = "tmp_input.jpg"
        private const val TMP_OUTPUT = "tmp_output.jpg"
        private const val PROCESS_TIMEOUT_MS = 30_000L
    }

    private var dataDir: File? = null
    private var binaryPath: String? = null
    private var nativeLibDir: String? = null
    private var initialized = false
    var binaryInfo: String = ""
        private set

    var lastError: String? = null
        private set

    fun init(context: Context) {
        try {
            val enabled = context
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLE_PPOCR_ENGINE, true)
            if (!enabled) {
                lastError = "PPOCR disabled by model config; accessibility nodes only"
                initialized = false
                binaryInfo = "disabled"
                return
            }

            val dir = File(context.filesDir, PPOCR_DIR)
            extractAssets(context, dir)

            // 优先从 nativeLibraryDir 找二进制
            val libDir = context.applicationInfo.nativeLibraryDir
            var binary = File(libDir, BINARY_SO)

            if (!binary.exists()) {
                // fallback: 从 assets 提取到 filesDir 并 chmod +x
                val fallbackBinary = File(dir, BINARY_SO)
                if (!fallbackBinary.exists()) {
                    try {
                        context.assets.open("$PPOCR_DIR/$BINARY_SO").use { input ->
                            FileOutputStream(fallbackBinary).use { output ->
                                input.copyTo(output, bufferSize = 8192)
                            }
                        }
                    } catch (_: Exception) { }
                }
                if (fallbackBinary.exists()) {
                    fallbackBinary.setExecutable(true, false)
                    binary = fallbackBinary
                    Log.w(TAG, "Using fallback binary at ${binary.absolutePath}")
                }
            }

            if (!binary.exists()) {
                lastError = "Binary not found in nativeLibraryDir($libDir) or filesDir(${dir.absolutePath})"
                Log.e(TAG, lastError!!)
                initialized = false
                return
            }

            // 列出 nativeLibraryDir 内容用于调试
            val libFiles = File(libDir).listFiles()?.map { it.name } ?: emptyList()
            Log.i(TAG, "nativeLibraryDir contents: $libFiles")

            dataDir = dir
            binaryPath = binary.absolutePath
            nativeLibDir = libDir
            initialized = true
            lastError = null
            binaryInfo = "${binary.absolutePath}, nativeLibDir=[${libFiles.joinToString()}]"
            Log.i(TAG, "PaddleOCR initialized, binary=$binaryPath, data=${dir.absolutePath}")
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "Init failed: $lastError", e)
            initialized = false
        }
    }

    fun recognize(bitmap: Bitmap): List<OCRResult> {
        // ppocr 文字识别
        val ocrResults = if (initialized && dataDir != null) {
            try {
                paddleRecognize(bitmap)
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                Log.e(TAG, "PaddleOCR failed: $lastError", e)
                emptyList()
            }
        } else {
            emptyList()
        }

        // 无障碍服务获取 UI 节点（含交互属性）
        val a11yResults = getAccessibilityResults()

        // 合并去重：ppocr 结果优先，无障碍补充不重叠的节点
        return mergeResults(ocrResults, a11yResults)
    }

    private fun getAccessibilityResults(): List<OCRResult> {
        val service = com.privacy.agent.accessibility.PrivacyAgentAccessibilityService.instance
            ?: return emptyList()
        val elements = service.getUIElements()
        return elements
            .filter { it.text.isNotBlank() || it.contentDescription.isNotBlank() }
            .filter {
                // 过滤掉过大的容器节点（宽或高超过屏幕50%的非叶子节点）
                val w = it.bounds.width()
                val h = it.bounds.height()
                w < 1000 || h < 500
            }
            .map {
                val rect = it.bounds
                val text = it.text.ifBlank { it.contentDescription }
                OCRResult(
                    text = text,
                    confidence = 0.85f,
                    boundingBox = RectF(
                        rect.left.toFloat(), rect.top.toFloat(),
                        rect.right.toFloat(), rect.bottom.toFloat()
                    ),
                    isClickable = it.isClickable,
                    isEditable = it.isEditable
                )
            }
    }

    private fun mergeResults(ocrResults: List<OCRResult>, a11yResults: List<OCRResult>): List<OCRResult> {
        val merged = ocrResults.toMutableList()
        for (a11y in a11yResults) {
            // 检查是否和已有结果高度重叠（IoU > 50%）
            val overlapIdx = merged.indexOfFirst { existing ->
                calcIoU(existing.boundingBox, a11y.boundingBox) > 0.5f
            }
            if (overlapIdx >= 0) {
                // 重叠：补充交互属性
                if (a11y.isClickable || a11y.isEditable) {
                    merged[overlapIdx] = merged[overlapIdx].copy(
                        isClickable = merged[overlapIdx].isClickable || a11y.isClickable,
                        isEditable = merged[overlapIdx].isEditable || a11y.isEditable
                    )
                }
            } else {
                // 不重叠：追加
                merged.add(a11y)
            }
        }
        return merged
    }

    private fun calcIoU(a: RectF, b: RectF): Float {
        val overlap = RectF()
        if (!overlap.setIntersect(a, b)) return 0f
        val overlapArea = overlap.width() * overlap.height()
        val aArea = a.width() * a.height()
        val bArea = b.width() * b.height()
        val unionArea = aArea + bArea - overlapArea
        return if (unionArea > 0) overlapArea / unionArea else 0f
    }

    private fun paddleRecognize(bitmap: Bitmap): List<OCRResult> {
        val dir = dataDir!!
        val binary = binaryPath!!
        val libDir = nativeLibDir!!
        val inputFile = File(dir, TMP_INPUT)
        val outputFile = File(dir, TMP_OUTPUT)

        FileOutputStream(inputFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }

        val cmd = listOf(
            binary,
            File(dir, DET_MODEL).absolutePath,
            File(dir, REC_MODEL).absolutePath,
            File(dir, CLS_MODEL).absolutePath,
            inputFile.absolutePath,
            outputFile.absolutePath,
            File(dir, LABEL_FILE).absolutePath,
            File(dir, CONFIG_FILE).absolutePath
        )

        val pb = ProcessBuilder(cmd)
        pb.directory(dir)
        pb.environment()["LD_LIBRARY_PATH"] = libDir
        pb.redirectErrorStream(true)

        val process = pb.start()
        val stdout = process.inputStream.bufferedReader().readText()
        val exited = process.waitFor(PROCESS_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!exited) {
            process.destroyForcibly()
            lastError = "ppocr_demo timed out after ${PROCESS_TIMEOUT_MS}ms"
            Log.e(TAG, lastError!!)
            return mockRecognize(bitmap)
        }

        val exitCode = process.exitValue()
        Log.i(TAG, "ppocr_demo exit=$exitCode, output=${summarizeOutput(stdout)}")

        if (exitCode != 0) {
            lastError = "ppocr_demo exit=$exitCode, output: ${stdout.take(500)}"
            Log.e(TAG, lastError!!)
            return mockRecognize(bitmap)
        }

        val results = parseOutput(stdout, bitmap.width, bitmap.height)
        inputFile.delete()
        outputFile.delete()

        return if (results.isEmpty()) {
            Log.w(TAG, "No OCR results parsed, falling back to mock")
            mockRecognize(bitmap)
        } else {
            results
        }
    }
    /**
     * Parse ppocr_demo stdout. Standard PaddleOCR Lite output format:
     * box: x1,y1,x2,y2,x3,y3,x4,y4  (4 corner points)
     * text: <recognized_text>  score: <confidence>
     *
     * If format differs, raw lines are logged for debugging.
     */
    private fun parseOutput(stdout: String, imgWidth: Int, imgHeight: Int): List<OCRResult> {
        val results = mutableListOf<OCRResult>()
        val lines = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]

            // Pattern 1: "x1,y1,x2,y2,x3,y3,x4,y4 text score"
            val singleLinePattern = Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)\s+(.+?)\s+([\d.]+)\s*$""")
            val m1 = singleLinePattern.find(line)
            if (m1 != null) {
                val coords = (1..8).map { m1.groupValues[it].toFloat() }
                val text = m1.groupValues[9]
                val score = m1.groupValues[10].toFloatOrNull() ?: 0.9f
                val box = coordsToRectF(coords)
                results.add(OCRResult(text, score, box))
                i++
                continue
            }

            // Pattern 2: two-line format "box: coords" then "text: xxx  score: 0.95"
            if (line.startsWith("box:") || line.matches(Regex("""^\d+[,\s]+\d+.*"""))) {
                val coordStr = line.removePrefix("box:").trim()
                val coords = Regex("""\d+""").findAll(coordStr).map { it.value.toFloat() }.toList()
                if (coords.size >= 8 && i + 1 < lines.size) {
                    val nextLine = lines[i + 1]
                    val textMatch = Regex("""(?:text:\s*)?(.+?)(?:\s+score:\s*([\d.]+))?$""").find(nextLine)
                    if (textMatch != null) {
                        val text = textMatch.groupValues[1].trim()
                        val score = textMatch.groupValues[2].toFloatOrNull() ?: 0.9f
                        val box = coordsToRectF(coords.take(8))
                        if (text.isNotEmpty()) {
                            results.add(OCRResult(text, score, box))
                        }
                        i += 2
                        continue
                    }
                }
            }

            i++
        }
        return results
    }

    private fun coordsToRectF(coords: List<Float>): RectF {
        val xs = listOf(coords[0], coords[2], coords[4], coords[6])
        val ys = listOf(coords[1], coords[3], coords[5], coords[7])
        return RectF(xs.min(), ys.min(), xs.max(), ys.max())
    }

    private fun summarizeOutput(output: String): String {
        val lines = output.lines().filter { it.isNotBlank() }
        val preview = lines
            .take(8)
            .joinToString(" | ") { it.replace(Regex("\\s+"), " ").take(120) }
        return "lines=${lines.size}, preview=$preview"
    }

    private fun extractAssets(context: Context, targetDir: File) {
        if (File(targetDir, CONFIG_FILE).exists()) return
        targetDir.mkdirs()
        extractDir(context, PPOCR_DIR, targetDir)
    }

    private fun extractDir(context: Context, assetPath: String, targetDir: File) {
        val assets = context.assets
        val list = assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            val targetFile = File(targetDir, File(assetPath).name)
            if (!targetFile.exists()) {
                targetFile.parentFile?.mkdirs()
                assets.open(assetPath).use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output, bufferSize = 8192)
                    }
                }
            }
        } else {
            for (child in list) {
                val childAssetPath = "$assetPath/$child"
                val childTarget = File(targetDir, child)
                val subList = assets.list(childAssetPath)
                if (subList != null && subList.isNotEmpty()) {
                    childTarget.mkdirs()
                    extractDir(context, childAssetPath, childTarget)
                } else {
                    extractDir(context, childAssetPath, targetDir)
                }
            }
        }
    }

    private fun mockRecognize(bitmap: Bitmap): List<OCRResult> {
        val service = com.privacy.agent.accessibility.PrivacyAgentAccessibilityService.instance
            ?: return emptyList()

        val elements = service.getUIElements()
        if (elements.isEmpty()) return emptyList()

        return elements
            .filter { it.text.isNotBlank() || it.contentDescription.isNotBlank() }
            .map {
                val rect = it.bounds
                val text = it.text.ifBlank { it.contentDescription }
                OCRResult(
                    text = text,
                    confidence = 0.9f,
                    boundingBox = RectF(
                        rect.left.toFloat(), rect.top.toFloat(),
                        rect.right.toFloat(), rect.bottom.toFloat()
                    ),
                    isClickable = it.isClickable,
                    isEditable = it.isEditable
                )
            }
    }
}
