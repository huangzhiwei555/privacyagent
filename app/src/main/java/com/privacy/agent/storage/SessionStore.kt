package com.privacy.agent.storage

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.privacy.agent.eval.MetricsCollector
import com.privacy.agent.eval.PrivacyDetectionEvaluator
import com.privacy.agent.util.StepDataStore
import java.io.File

object SessionStore {
    private const val SESSIONS_DIR = "eval_sessions"
    private const val LATEST_INDEX = "latest_session.json"
    private const val PREFS_NAME = "privacy_agent"
    private const val KEY_SAVE_ORIGINAL_SCREENSHOTS = "save_original_screenshots"

    private val gson: Gson = GsonBuilder()
        .disableHtmlEscaping()
        .setPrettyPrinting()
        .create()

    data class StoredSession(
        val sessionId: String,
        val dirPath: String,
        val summaryPath: String,
        val csvPath: String,
        val markdownPath: String,
        val stepsPath: String? = null,
        val actionsPath: String? = null,
        val privacyValuesPath: String? = null,
        val placeholderReplacementsPath: String? = null,
        val annotationTemplatePath: String? = null,
        val logsPath: String? = null,
        val manifestPath: String? = null
    )

    fun save(
        context: Context,
        summary: MetricsCollector.Summary,
        csv: String,
        markdown: String,
        steps: List<StepDataStore.StepData> = emptyList(),
        logs: String = ""
    ): StoredSession {
        val root = File(context.filesDir, SESSIONS_DIR).apply { mkdirs() }
        val dir = File(root, summary.sessionId).apply { mkdirs() }
        val summaryFile = File(dir, "summary.json")
        val csvFile = File(dir, "steps.csv")
        val markdownFile = File(dir, "report.md")
        val stepsFile = File(dir, "steps.json")
        val actionsFile = File(dir, "actions.json")
        val privacyValuesFile = File(dir, "privacy_values.json")
        val placeholderReplacementsFile = File(dir, "placeholder_replacements.json")
        val annotationTemplateFile = File(dir, "privacy_annotations_template.json")
        val logsFile = File(dir, "logs.txt")
        val manifestFile = File(dir, "manifest.json")

        summaryFile.writeText(gson.toJson(summary))
        csvFile.writeText(csv)
        markdownFile.writeText(markdown)
        stepsFile.writeText(gson.toJson(steps))
        actionsFile.writeText(gson.toJson(steps.map { it.toActionArchive() }))
        privacyValuesFile.writeText(gson.toJson(collectPrivacyValues(steps)))
        placeholderReplacementsFile.writeText(gson.toJson(collectPlaceholderReplacements(steps)))
        annotationTemplateFile.writeText(PrivacyDetectionEvaluator.buildAnnotationTemplateJson(steps))
        logsFile.writeText(logs)

        val manifest = mapOf(
            "session_id" to summary.sessionId,
            "task_name" to summary.taskName,
            "model_name" to summary.modelName,
            "provider_label" to summary.providerLabel,
            "recording_mode" to if (context
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(KEY_SAVE_ORIGINAL_SCREENSHOTS, false)
            ) {
                "EXPERIMENT"
            } else {
                "SAFE"
            },
            "task_success" to summary.taskSuccess,
            "started_at" to summary.startedAt,
            "ended_at" to summary.endedAt,
            "step_count" to steps.size,
            "summary_path" to summaryFile.absolutePath,
            "csv_path" to csvFile.absolutePath,
            "markdown_path" to markdownFile.absolutePath,
            "steps_path" to stepsFile.absolutePath,
            "actions_path" to actionsFile.absolutePath,
            "privacy_values_path" to privacyValuesFile.absolutePath,
            "placeholder_replacements_path" to placeholderReplacementsFile.absolutePath,
            "annotation_template_path" to annotationTemplateFile.absolutePath,
            "logs_path" to logsFile.absolutePath
        )
        manifestFile.writeText(gson.toJson(manifest))

        val stored = StoredSession(
            sessionId = summary.sessionId,
            dirPath = dir.absolutePath,
            summaryPath = summaryFile.absolutePath,
            csvPath = csvFile.absolutePath,
            markdownPath = markdownFile.absolutePath,
            stepsPath = stepsFile.absolutePath,
            actionsPath = actionsFile.absolutePath,
            privacyValuesPath = privacyValuesFile.absolutePath,
            placeholderReplacementsPath = placeholderReplacementsFile.absolutePath,
            annotationTemplatePath = annotationTemplateFile.absolutePath,
            logsPath = logsFile.absolutePath,
            manifestPath = manifestFile.absolutePath
        )
        File(root, LATEST_INDEX).writeText(gson.toJson(stored))
        return stored
    }

    fun latest(context: Context): StoredSession? {
        val file = File(File(context.filesDir, SESSIONS_DIR), LATEST_INDEX)
        if (!file.exists()) return null
        return runCatching { gson.fromJson(file.readText(), StoredSession::class.java) }.getOrNull()
    }

    private data class ActionArchive(
        val sessionId: String?,
        val stepIndex: Int,
        val taskGoal: String?,
        val subTaskIndex: Int?,
        val totalSubTasks: Int?,
        val subTaskStep: Int?,
        val action: String,
        val x: Int?,
        val y: Int?,
        val direction: String?,
        val inputText: String?,
        val guardedInputText: String?,
        val restoredInputText: String?,
        val executionResult: String?,
        val gatekeeperEvents: List<StepDataStore.GatekeeperEvent>,
        val blockedReason: String?,
        val parsedResponse: String?,
        val reasoning: String?,
        val durationMs: Long,
        val timestamp: Long
    )

    private fun StepDataStore.StepData.toActionArchive(): ActionArchive {
        return ActionArchive(
            sessionId = sessionId,
            stepIndex = stepIndex,
            taskGoal = taskGoal,
            subTaskIndex = subTaskIndex,
            totalSubTasks = totalSubTasks,
            subTaskStep = subTaskStep,
            action = action,
            x = actionX,
            y = actionY,
            direction = actionDirection,
            inputText = actionInputText,
            guardedInputText = guardedInputText,
            restoredInputText = restoredInputText,
            executionResult = actionExecutionResult,
            gatekeeperEvents = gatekeeperEvents,
            blockedReason = blockedReason,
            parsedResponse = parsedResponse,
            reasoning = reasoning,
            durationMs = durationMs,
            timestamp = timestamp
        )
    }

    private fun collectPrivacyValues(
        steps: List<StepDataStore.StepData>
    ): List<StepDataStore.PrivacyValueRecord> {
        return steps
            .flatMap { it.privacyValues }
            .distinctBy { "${it.placeholder}\u0000${it.safeValue}\u0000${it.category}" }
    }

    private fun collectPlaceholderReplacements(
        steps: List<StepDataStore.StepData>
    ): List<StepDataStore.PlaceholderReplacementRecord> {
        return steps
            .flatMap { it.placeholderReplacements }
            .distinctBy { "${it.placeholder}\u0000${it.replacementValue}\u0000${it.source}" }
    }
}
