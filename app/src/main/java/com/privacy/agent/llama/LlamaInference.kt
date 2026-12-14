package com.privacy.agent.llama

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.util.Log
import com.privacy.agent.util.ModelManager
import java.io.File

/**
 * Thin llama.cpp JNI wrapper for the local HaS text model.
 */
class LlamaInference(private val context: Context) {

    companion object {
        private const val TAG = "LlamaInference"
        private const val DEFAULT_CTX_SIZE = 256
        private const val DEFAULT_THREADS = 2
        private const val DEFAULT_MAX_TOKENS = 64
        private const val DEFAULT_TEMPERATURE = 0.0f

        init {
            System.loadLibrary("llama-jni")
        }
    }

    private var modelHandle: Long = 0

    var lastError: String? = null
        private set

    fun load(
        modelAssetPath: String = "HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf",
        nCtx: Int = DEFAULT_CTX_SIZE,
        nThreads: Int = DEFAULT_THREADS
    ): Boolean {
        return try {
            logMemory("before model path")
            val modelPath = ModelManager.getModelPath(context, modelAssetPath)
            val file = File(modelPath)
            if (!file.exists()) {
                lastError = "model file not found: $modelPath"
                Log.e(TAG, lastError!!)
                return false
            }

            val sizeMB = file.length() / (1024 * 1024)
            Log.i(TAG, "loading model=$modelPath size=${sizeMB}MB ctx=$nCtx threads=$nThreads")
            logMemory("before nativeLoadModel")

            modelHandle = nativeLoadModel(modelPath, nCtx, nThreads)
            if (modelHandle == 0L) {
                val nativeError = nativeGetLastError().ifBlank { "nativeLoadModel returned 0" }
                lastError = nativeError
                Log.e(TAG, "model load failed: $nativeError")
                logMemory("after failed nativeLoadModel")
                false
            } else {
                lastError = null
                Log.i(TAG, "model load success handle=$modelHandle")
                logMemory("after nativeLoadModel")
                true
            }
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "model load exception: $lastError", e)
            logMemory("after load exception")
            false
        }
    }

    fun isLoaded(): Boolean = modelHandle != 0L

    fun generate(
        prompt: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        temperature: Float = DEFAULT_TEMPERATURE
    ): String {
        if (modelHandle == 0L) return "[ERROR] model not loaded"
        return try {
            Log.i(TAG, "generate promptChars=${prompt.length} maxTokens=$maxTokens temperature=$temperature")
            logMemory("before nativeGenerate")
            val output = nativeGenerate(prompt, maxTokens, temperature)
            val nativeError = nativeGetLastError()
            if (nativeError.isNotBlank()) {
                Log.e(TAG, "nativeGenerate warning/error: $nativeError")
            }
            Log.i(TAG, "generate outputChars=${output.length}")
            logMemory("after nativeGenerate")
            output
        } catch (e: Throwable) {
            val msg = "[ERROR] ${e.javaClass.simpleName}: ${e.message}"
            lastError = msg
            Log.e(TAG, "generate exception: $msg", e)
            logMemory("after generate exception")
            msg
        }
    }

    fun release() {
        if (modelHandle != 0L) {
            nativeRelease()
            modelHandle = 0
            Log.i(TAG, "model released")
            logMemory("after release")
        }
    }

    private fun logMemory(stage: String) {
        runCatching {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memInfo)
            val nativeMB = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
            val runtime = Runtime.getRuntime()
            val javaUsedMB = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
            val javaMaxMB = runtime.maxMemory() / (1024 * 1024)
            Log.i(
                TAG,
                "mem[$stage] avail=${memInfo.availMem / (1024 * 1024)}MB " +
                    "low=${memInfo.lowMemory} threshold=${memInfo.threshold / (1024 * 1024)}MB " +
                    "native=${nativeMB}MB java=${javaUsedMB}/${javaMaxMB}MB"
            )
        }
    }

    private external fun nativeLoadModel(path: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeGenerate(prompt: String, maxTokens: Int, temperature: Float): String
    private external fun nativeGetLastError(): String
    private external fun nativeRelease()
}
