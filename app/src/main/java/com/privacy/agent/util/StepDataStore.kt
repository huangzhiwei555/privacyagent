package com.privacy.agent.util

import android.content.Context
import android.graphics.Bitmap
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

object StepDataStore {

    private const val STEPS_DIR = "step_data"
    private const val LEGACY_INDEX_FILE = "steps_index.json"
    private const val SESSIONS_DIR = "sessions"
    private const val SESSIONS_INDEX_FILE = "sessions_index.json"
    private const val CURRENT_SESSION_FILE = "current_session.json"
    private const val SESSION_STEPS_FILE = "steps_index.json"
    private const val SESSION_META_FILE = "session.json"
    private const val ASSETS_DIR = "assets"
    private const val PREFS_NAME = "privacy_agent"
    private const val KEY_SAVE_ORIGINAL_SCREENSHOTS = "save_original_screenshots"
    private const val KEY_SAVE_DEBUG_OVERLAYS = "save_debug_overlays"
    private const val KEY_BASELINE_EXPERIMENT_MODE = "baseline_experiment_mode"
    private const val KEY_SAVE_EXPERIMENT_ASSETS = "save_experiment_assets"
    private const val EVAL_SESSIONS_DIR = "eval_sessions"

    private val gson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .setPrettyPrinting()
        .create()
    private val steps = mutableListOf<StepData>()
    private val sessions = mutableListOf<SessionSummary>()
    private var activeSessionId: String? = null
    private val storeLock = Any()

    data class PrivacyValueRecord(
        val uuid: String,
        val placeholder: String,
        val originalValue: String = "",
        val safeValue: String = placeholder,
        val category: String,
        val box: List<Int>? = null,
        val source: String = "primitive"
    )

    data class PlaceholderReplacementRecord(
        val placeholder: String,
        val replacementValue: String,
        val category: String = "text",
        val source: String = "text_block",
        val box: List<Int>? = null
    )

    data class VisualMaskRecord(
        val placeholder: String,
        val assignedText: String = "",
        val box: List<Int>? = null,
        val category: String = "visual_mask"
    )

    data class GatekeeperEvent(
        val stage: String,
        val event: String,
        val blocked: Boolean = false,
        val reason: String? = null,
        val exposureCount: Int = 0,
        val safeInputText: String? = null,
        val restoredInputText: String? = null,
        val x: Int? = null,
        val y: Int? = null
    )

    data class StepData(
        val stepIndex: Int,
        val screenshotPath: String?,
        val maskPath: String?,
        val debugPath: String? = null,
        val ocrCount: Int,
        val redactedCount: Int,
        val imageDetections: Int,
        val action: String,
        val actionX: Int? = null,
        val actionY: Int? = null,
        val actionDirection: String? = null,
        val reasoning: String?,
        val durationMs: Long,
        val readableLog: String? = null,
        val modelInput: String? = null,
        val modelOutput: String? = null,
        val parsedResponse: String? = null,
        val redactionReport: String? = null,
        val ocrReport: String? = null,
        val timestamp: Long = System.currentTimeMillis(),
        val sessionId: String? = null,
        val taskGoal: String? = null,
        val originalTaskGoal: String? = null,
        val subTaskIndex: Int? = null,
        val totalSubTasks: Int? = null,
        val subTaskStep: Int? = null,
        val privacyValues: List<PrivacyValueRecord> = emptyList(),
        val placeholderReplacements: List<PlaceholderReplacementRecord> = emptyList(),
        val visualMaskVariables: List<VisualMaskRecord> = emptyList(),
        val actionInputText: String? = null,
        val guardedInputText: String? = null,
        val restoredInputText: String? = null,
        val actionExecutionResult: String? = null,
        val gatekeeperEvents: List<GatekeeperEvent> = emptyList(),
        val blockedReason: String? = null,
        val cloudRawPrivacyExposureCount: Int = 0,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0
    )

    data class SessionSummary(
        val sessionId: String,
        val taskDescription: String,
        val redactedTaskDescription: String = "",
        val modelName: String = "",
        val providerLabel: String = "",
        val status: String = "RUNNING",
        val createdAt: Long = System.currentTimeMillis(),
        val updatedAt: Long = System.currentTimeMillis(),
        val stepCount: Int = 0,
        val privacyValueCount: Int = 0,
        val placeholderReplacementCount: Int = 0,
        val actionCount: Int = 0,
        val storageDirPath: String = "",
        val evaluationDirPath: String? = null,
        val summaryPath: String? = null,
        val csvPath: String? = null,
        val markdownPath: String? = null,
        val stepsJsonPath: String? = null,
        val actionsJsonPath: String? = null,
        val privacyValuesJsonPath: String? = null,
        val logsPath: String? = null
    )

    fun load(context: Context) = synchronized(storeLock) {
        loadSessionIndex(context)
        val current = readCurrentSessionId(context)
            ?: sessions.maxByOrNull { it.updatedAt }?.sessionId

        if (current != null && loadSession(context, current)) {
            return@synchronized
        }

        loadLegacySteps(context)
    }

    fun startSession(
        context: Context,
        sessionId: String,
        taskDescription: String,
        redactedTaskDescription: String = "",
        modelName: String = "",
        providerLabel: String = ""
    ) = synchronized(storeLock) {
        loadSessionIndex(context)
        activeSessionId = sessionId
        steps.clear()

        val dir = getSessionDir(context, sessionId)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        getSessionAssetsDir(context, sessionId).mkdirs()

        val summary = SessionSummary(
            sessionId = sessionId,
            taskDescription = taskDescription,
            redactedTaskDescription = redactedTaskDescription,
            modelName = modelName,
            providerLabel = providerLabel,
            storageDirPath = dir.absolutePath
        )
        upsertSession(context, summary)
        saveCurrentSessionId(context, sessionId)
        saveAll(context)
    }

    fun finishSession(
        context: Context,
        status: String,
        evaluationDirPath: String? = null,
        summaryPath: String? = null,
        csvPath: String? = null,
        markdownPath: String? = null,
        stepsJsonPath: String? = null,
        actionsJsonPath: String? = null,
        privacyValuesJsonPath: String? = null,
        logsPath: String? = null
    ) = synchronized(storeLock) {
        val sessionId = activeSessionId ?: return@synchronized
        val current = sessions.firstOrNull { it.sessionId == sessionId }
            ?: SessionSummary(sessionId = sessionId, taskDescription = "", storageDirPath = getSessionDir(context, sessionId).absolutePath)
        val finished = current.copy(
                status = status,
                updatedAt = System.currentTimeMillis(),
                stepCount = steps.size,
                privacyValueCount = collectPrivacyValues().size,
                placeholderReplacementCount = collectPlaceholderReplacements().size,
                actionCount = steps.count { it.action.isNotBlank() },
                evaluationDirPath = evaluationDirPath,
                summaryPath = summaryPath,
                csvPath = csvPath,
                markdownPath = markdownPath,
                stepsJsonPath = stepsJsonPath,
                actionsJsonPath = actionsJsonPath,
                privacyValuesJsonPath = privacyValuesJsonPath,
                logsPath = logsPath
            )
        upsertSession(context, finished)
        File(getSessionDir(context, sessionId), SESSION_META_FILE).writeText(gson.toJson(finished))
    }

    fun loadSession(context: Context, sessionId: String): Boolean {
        val indexFile = File(getSessionDir(context, sessionId), SESSION_STEPS_FILE)
        if (!indexFile.exists()) return false
        return try {
            val type = object : TypeToken<List<StepData>>() {}.type
            val loaded: List<StepData> = gson.fromJson(indexFile.readText(), type) ?: emptyList()
            activeSessionId = sessionId
            steps.clear()
            steps.addAll(loaded)
            saveCurrentSessionId(context, sessionId)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun currentSessionId(): String? = activeSessionId

    fun getSessions(context: Context): List<SessionSummary> {
        loadSessionIndex(context)
        return sessions.sortedByDescending { it.updatedAt }
    }

    fun createEmptySession(context: Context, taskDescription: String): SessionSummary {
        val sessionId = UUID.randomUUID().toString()
        val summary = SessionSummary(
            sessionId = sessionId,
            taskDescription = taskDescription.ifBlank { "未命名归档" },
            status = "MANUAL",
            storageDirPath = getSessionDir(context, sessionId).absolutePath
        )
        loadSessionIndex(context)
        upsertSession(context, summary)
        activeSessionId = sessionId
        steps.clear()
        saveCurrentSessionId(context, sessionId)
        saveAll(context)
        return summary
    }

    fun updateSessionTask(context: Context, sessionId: String, taskDescription: String): Boolean {
        loadSessionIndex(context)
        val index = sessions.indexOfFirst { it.sessionId == sessionId }
        if (index < 0) return false
        val updated = sessions[index].copy(
            taskDescription = taskDescription.ifBlank { sessions[index].taskDescription },
            updatedAt = System.currentTimeMillis()
        )
        sessions[index] = updated
        saveSessionIndex(context)
        File(getSessionDir(context, sessionId), SESSION_META_FILE).writeText(gson.toJson(updated))
        return true
    }

    fun deleteSession(context: Context, sessionId: String): Boolean {
        loadSessionIndex(context)
        val target = sessions.firstOrNull { it.sessionId == sessionId }
        val removed = sessions.removeAll { it.sessionId == sessionId }
        if (!removed) return false
        deleteEvaluationArtifacts(context, target)
        getSessionDir(context, sessionId).deleteRecursively()
        if (activeSessionId == sessionId) {
            val next = sessions.maxByOrNull { it.updatedAt }?.sessionId
            activeSessionId = null
            steps.clear()
            if (next != null) {
                loadSession(context, next)
            } else {
                clearCurrentSessionId(context)
            }
        }
        saveSessionIndex(context)
        return true
    }

    fun clear(context: Context) = synchronized(storeLock) {
        val sessionId = activeSessionId
        steps.clear()
        if (sessionId != null) {
            getSessionDir(context, sessionId).deleteRecursively()
            getSessionAssetsDir(context, sessionId).mkdirs()
            val current = sessions.firstOrNull { it.sessionId == sessionId }
            if (current != null) {
                upsertSession(
                    context,
                    current.copy(
                        updatedAt = System.currentTimeMillis(),
                        stepCount = 0,
                        privacyValueCount = 0,
                        placeholderReplacementCount = 0,
                        actionCount = 0
                    )
                )
            }
        } else {
            getRootDir(context).deleteRecursively()
            getRootDir(context).mkdirs()
        }
        saveAll(context)
    }

    fun saveScreenshot(context: Context, stepIndex: Int, bitmap: Bitmap): String? = synchronized(storeLock) {
        if (!shouldSaveOriginalScreenshots(context)) return null
        return saveBitmap(context, stepIndex, bitmap, "screenshot")
    }

    fun saveDebugOverlay(context: Context, stepIndex: Int, bitmap: Bitmap): String? = synchronized(storeLock) {
        if (!shouldSaveDebugOverlays(context)) return null
        return saveBitmap(context, stepIndex, bitmap, "debug")
    }

    fun shouldSaveOriginalScreenshots(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_SAVE_ORIGINAL_SCREENSHOTS, false) ||
            prefs.getBoolean(KEY_SAVE_EXPERIMENT_ASSETS, false) ||
            prefs.getBoolean(KEY_BASELINE_EXPERIMENT_MODE, false)
    }

    fun shouldSaveDebugOverlays(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BASELINE_EXPERIMENT_MODE, false)) {
            return false
        }
        return prefs.getBoolean(KEY_SAVE_DEBUG_OVERLAYS, false) ||
            prefs.getBoolean(KEY_SAVE_EXPERIMENT_ASSETS, false)
    }

    fun shouldSaveExperimentAssets(context: Context): Boolean {
        return shouldSaveOriginalScreenshots(context) || shouldSaveDebugOverlays(context)
    }

    fun setExperimentAssetSaving(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SAVE_EXPERIMENT_ASSETS, enabled)
            .putBoolean(KEY_SAVE_ORIGINAL_SCREENSHOTS, enabled)
            .putBoolean(KEY_SAVE_DEBUG_OVERLAYS, enabled)
            .apply()
    }

    fun saveMask(context: Context, stepIndex: Int, bitmap: Bitmap): String = synchronized(storeLock) {
        return saveBitmap(context, stepIndex, bitmap, "mask")
    }

    fun addStep(context: Context, data: StepData) = synchronized(storeLock) {
        val sessionData = if (data.sessionId == null) {
            data.copy(sessionId = activeSessionId)
        } else {
            data
        }
        steps.add(sessionData)
        saveAll(context)
    }

    fun updateLastStep(context: Context, transform: (StepData) -> StepData) = synchronized(storeLock) {
        if (steps.isEmpty()) return@synchronized
        val index = steps.lastIndex
        steps[index] = transform(steps[index])
        saveAll(context)
    }

    fun getSteps(): List<StepData> = synchronized(storeLock) { steps.toList() }

    fun getStep(index: Int): StepData? = synchronized(storeLock) { steps.getOrNull(index) }

    fun stepCount(): Int = synchronized(storeLock) { steps.size }

    fun removeStep(context: Context, index: Int) = synchronized(storeLock) {
        if (index in steps.indices) {
            val step = steps.removeAt(index)
            step.screenshotPath?.let { File(it).delete() }
            step.maskPath?.let { File(it).delete() }
            step.debugPath?.let { File(it).delete() }
            saveAll(context)
        }
    }

    fun getStorageSizeMB(context: Context): Float = synchronized(storeLock) {
        val dir = activeSessionId?.let { getSessionDir(context, it) } ?: getRootDir(context)
        if (!dir.exists()) return@synchronized 0f
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024f * 1024f)
    }

    fun collectPrivacyValues(): List<PrivacyValueRecord> {
        return steps
            .flatMap { listOrEmpty(it.privacyValues) }
            .distinctBy { "${it.placeholder}\u0000${it.safeValue}\u0000${it.category}" }
    }

    fun collectPlaceholderReplacements(): List<PlaceholderReplacementRecord> {
        return steps
            .flatMap { listOrEmpty(it.placeholderReplacements) }
            .distinctBy { "${it.placeholder}\u0000${it.replacementValue}\u0000${it.source}" }
    }

    fun formatAction(step: StepData): String {
        val action = step.action.orEmpty()
        return when (action.lowercase()) {
            "tap" -> if (step.actionX != null && step.actionY != null) "Tap (${step.actionX}, ${step.actionY})" else "Tap"
            "swipe" -> {
                val direction = step.actionDirection ?: "up"
                if (step.actionX != null && step.actionY != null) {
                    "Swipe $direction (${step.actionX}, ${step.actionY})"
                } else {
                    "Swipe $direction"
                }
            }
            "input" -> "Input"
            "finish" -> "Finish"
            "wait" -> "Wait"
            "back" -> "Back"
            "home" -> "Home"
            "cloud_error" -> "Cloud request failed"
            else -> action
        }
    }

    private fun <T> listOrEmpty(value: List<T>?): List<T> {
        return value ?: emptyList()
    }

    private fun saveBitmap(context: Context, stepIndex: Int, bitmap: Bitmap, suffix: String): String {
        val ts = System.currentTimeMillis()
        val sessionId = activeSessionId
        val dir = if (sessionId != null) getSessionAssetsDir(context, sessionId) else getRootDir(context)
        val file = File(dir, "step_${stepIndex}_${ts}_$suffix.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        return file.absolutePath
    }

    private fun saveAll(context: Context) {
        val sessionId = activeSessionId
        updateActiveSessionCounts(context)
        if (sessionId != null) {
            val dir = getSessionDir(context, sessionId).apply { mkdirs() }
            File(dir, SESSION_STEPS_FILE).writeText(gson.toJson(steps))
            File(dir, SESSION_META_FILE).writeText(
                gson.toJson(sessions.firstOrNull { it.sessionId == sessionId })
            )
        }

        File(getRootDir(context), LEGACY_INDEX_FILE).writeText(gson.toJson(steps))
    }

    private fun updateActiveSessionCounts(context: Context) {
        val sessionId = activeSessionId ?: return
        val current = sessions.firstOrNull { it.sessionId == sessionId } ?: return
        val updated = current.copy(
            updatedAt = System.currentTimeMillis(),
            stepCount = steps.size,
            privacyValueCount = collectPrivacyValues().size,
            placeholderReplacementCount = collectPlaceholderReplacements().size,
            actionCount = steps.count { it.action.isNotBlank() }
        )
        upsertSession(context, updated)
    }

    private fun upsertSession(context: Context, summary: SessionSummary) {
        val index = sessions.indexOfFirst { it.sessionId == summary.sessionId }
        if (index >= 0) {
            sessions[index] = summary
        } else {
            sessions.add(summary)
        }
        saveSessionIndex(context)
    }

    private fun loadLegacySteps(context: Context) {
        val indexFile = File(getRootDir(context), LEGACY_INDEX_FILE)
        if (indexFile.exists()) {
            try {
                val type = object : TypeToken<List<StepData>>() {}.type
                val loaded: List<StepData> = gson.fromJson(indexFile.readText(), type) ?: emptyList()
                activeSessionId = null
                steps.clear()
                steps.addAll(loaded)
            } catch (_: Exception) {
                steps.clear()
            }
        }
    }

    private fun loadSessionIndex(context: Context) {
        val file = File(getRootDir(context), SESSIONS_INDEX_FILE)
        if (!file.exists()) return
        runCatching {
            val type = object : TypeToken<List<SessionSummary>>() {}.type
            val loaded: List<SessionSummary> = gson.fromJson(file.readText(), type) ?: emptyList()
            sessions.clear()
            sessions.addAll(loaded)
        }
    }

    private fun saveSessionIndex(context: Context) {
        File(getRootDir(context), SESSIONS_INDEX_FILE).writeText(gson.toJson(sessions))
    }

    private fun readCurrentSessionId(context: Context): String? {
        val file = File(getRootDir(context), CURRENT_SESSION_FILE)
        if (!file.exists()) return null
        return runCatching {
            gson.fromJson(file.readText(), CurrentSession::class.java)?.sessionId
        }.getOrNull()
    }

    private fun saveCurrentSessionId(context: Context, sessionId: String) {
        File(getRootDir(context), CURRENT_SESSION_FILE).writeText(gson.toJson(CurrentSession(sessionId)))
    }

    private fun clearCurrentSessionId(context: Context) {
        File(getRootDir(context), CURRENT_SESSION_FILE).delete()
    }

    private fun getRootDir(context: Context): File {
        val dir = File(context.filesDir, STEPS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getSessionRootDir(context: Context): File {
        val dir = File(getRootDir(context), SESSIONS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getSessionDir(context: Context, sessionId: String): File {
        val dir = File(getSessionRootDir(context), sessionId)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getSessionAssetsDir(context: Context, sessionId: String): File {
        val dir = File(getSessionDir(context, sessionId), ASSETS_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun deleteEvaluationArtifacts(context: Context, session: SessionSummary?) {
        session?.evaluationDirPath
            ?.takeIf { it.isNotBlank() }
            ?.let { path -> File(path).deleteRecursively() }
        val sessionId = session?.sessionId ?: return
        File(context.filesDir, "$EVAL_SESSIONS_DIR/$sessionId").deleteRecursively()
    }

    private data class CurrentSession(val sessionId: String)
}
