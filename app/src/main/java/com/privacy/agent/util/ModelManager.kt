package com.privacy.agent.util

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * 模型管理器 —— 负责从assets复制模型到内部存储缓存
 * 首次启动时复制，后续直接从缓存读取
 */
object ModelManager {

    private const val MODELS_DIR = "models"

    /**
     * 获取模型文件路径，如果缓存中不存在则从assets复制
     * @param context 上下文
     * @param assetPath assets中的相对路径，如 "has_image_onnx/sensitive_seg_best.onnx"
     * @return 内部存储中的文件绝对路径
     */
    fun getModelPath(context: Context, assetPath: String): String {
        val cacheDir = File(context.filesDir, MODELS_DIR)
        val targetFile = File(cacheDir, assetPath)

        if (targetFile.exists()) {
            return targetFile.absolutePath
        }

        // 首次使用，从assets复制
        targetFile.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input ->
            FileOutputStream(targetFile).use { output ->
                input.copyTo(output, bufferSize = 1024 * 1024)
            }
        }

        return targetFile.absolutePath
    }

    /**
     * 批量准备模型文件
     * @return 各模型路径的Map
     */
    fun prepareAllModels(context: Context, onProgress: ((String) -> Unit)? = null): Map<String, String> {
        val models = mapOf(
            "has_image" to "has_image_onnx/sensitive_seg_best.onnx",
            "has_image_labels" to "has_image_onnx/labels.txt",
            "has_text" to "HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf"
        )

        val paths = mutableMapOf<String, String>()
        models.forEach { (key, assetPath) ->
            try {
                onProgress?.invoke("准备模型: $assetPath")
                paths[key] = getModelPath(context, assetPath)
            } catch (e: Exception) {
                onProgress?.invoke("模型不可用: $assetPath (${e.message})")
            }
        }
        return paths
    }

    /** 检查模型是否已缓存 */
    fun isModelCached(context: Context, assetPath: String): Boolean {
        return File(context.filesDir, "$MODELS_DIR/$assetPath").exists()
    }

    /** 获取缓存目录大小(MB) */
    fun getCacheSizeMB(context: Context): Float {
        val dir = File(context.filesDir, MODELS_DIR)
        if (!dir.exists()) return 0f
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024f * 1024f)
    }

    /** 清除模型缓存 */
    fun clearCache(context: Context) {
        File(context.filesDir, MODELS_DIR).deleteRecursively()
    }
}
