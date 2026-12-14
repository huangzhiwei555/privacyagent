package com.privacy.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.privacy.agent.accessibility.PrivacyAgentAccessibilityService
import com.privacy.agent.agent.AgentLoop
import com.privacy.agent.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AgentForegroundService : Service() {

    companion object {
        private const val TAG = "AgentService"
        private const val CHANNEL_ID = "agent_running"
        private const val NOTIFICATION_ID = 1001
        private const val EXTRA_TASK = "task"
        private const val EXTRA_SERVER_URL = "server_url"
        private const val EXTRA_MODEL = "model"
        private const val EXTRA_HOME_OVERLAY_MODE = "home_overlay_mode"
        private const val EXTRA_SPLIT_TASK_MODE = "split_task_mode"
        private const val EXTRA_BASELINE_EXPERIMENT_MODE = "baseline_experiment_mode"
        private const val LOG_FILE = "agent_log.txt"

        var instance: AgentForegroundService? = null
            private set

        private val _status = MutableStateFlow(AgentLoop.Status.IDLE)
        val status: StateFlow<AgentLoop.Status> = _status

        private val _logs = MutableStateFlow("")
        val logs: StateFlow<String> = _logs

        fun startTask(
            context: Context,
            task: String,
            serverUrl: String,
            model: String,
            homeOverlayMode: Boolean = false,
            splitTaskMode: Boolean = true,
            baselineExperimentMode: Boolean = false
        ) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                putExtra(EXTRA_TASK, task)
                putExtra(EXTRA_SERVER_URL, serverUrl)
                putExtra(EXTRA_MODEL, model)
                putExtra(EXTRA_HOME_OVERLAY_MODE, homeOverlayMode)
                putExtra(EXTRA_SPLIT_TASK_MODE, splitTaskMode)
                putExtra(EXTRA_BASELINE_EXPERIMENT_MODE, baselineExperimentMode)
            }
            context.startForegroundService(intent)
        }

        fun stopTask(context: Context) {
            context.stopService(Intent(context, AgentForegroundService::class.java))
        }

        fun getLogFile(context: Context): File = File(context.filesDir, LOG_FILE)

        fun loadSavedLogs(context: Context): String {
            val file = getLogFile(context)
            return if (file.exists()) file.readText() else ""
        }
    }
    private var agentLoop: AgentLoop? = null
    private var serviceJob: Job? = null
    private var stopRequested = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("准备中..."))
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            Log.e(TAG, "Uncaught exception in service", e)
            appendToLogFile("[崩溃] ${e.javaClass.simpleName}: ${e.message}")
            appendToLogFile(e.stackTraceToString().lines().take(10).joinToString("\n"))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val task = intent?.getStringExtra(EXTRA_TASK) ?: return START_NOT_STICKY
        val serverUrl = intent.getStringExtra(EXTRA_SERVER_URL) ?: return START_NOT_STICKY
        val model = intent.getStringExtra(EXTRA_MODEL) ?: return START_NOT_STICKY
        val homeOverlayMode = intent.getBooleanExtra(EXTRA_HOME_OVERLAY_MODE, false)
        val splitTaskMode = intent.getBooleanExtra(EXTRA_SPLIT_TASK_MODE, true)
        val baselineExperimentMode = intent.getBooleanExtra(EXTRA_BASELINE_EXPERIMENT_MODE, false)

        stopRequested = false
        val previousJob = serviceJob
        previousJob?.cancel()
        agentLoop?.stop()
        agentLoop?.release()

        // 写入日志文件头
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val logFile = getLogFile(this)
        logFile.writeText(
            "=== 任务开始: $timestamp ===\n" +
                "[配置] $model @ $serverUrl\n" +
                "[任务] 已接收，具体内容将在 AgentLoop 中脱敏后记录\n"
        )

        _logs.value = ""
        _status.value = AgentLoop.Status.RUNNING

        val loop = AgentLoop(
            applicationContext,
            serverUrl,
            model,
            homeOverlayMode,
            splitTaskMode,
            baselineExperimentMode
        )
        agentLoop = loop

        serviceJob = serviceScope.launch {
            previousJob?.join()
            launch {
                loop.status.collect { s ->
                    _status.value = s
                    updateNotification(when (s) {
                        AgentLoop.Status.RUNNING -> "任务执行中..."
                        AgentLoop.Status.COMPLETED -> "任务完成"
                        AgentLoop.Status.ERROR -> "任务出错"
                        AgentLoop.Status.IDLE -> "空闲"
                    })
                    if (!stopRequested && (s == AgentLoop.Status.COMPLETED || s == AgentLoop.Status.ERROR)) {
                        delay(3000)
                        stopSelf()
                    }
                }
            }
            launch {
                loop.logs.collect { log ->
                    _logs.value = log
                    // 持久化到文件
                    try { getLogFile(applicationContext).writeText(log) } catch (_: Exception) {}
                }
            }
            loop.executeTask(task)
        }

        return START_NOT_STICKY
    }
    private fun appendToLogFile(text: String) {
        try { getLogFile(applicationContext).appendText("$text\n") } catch (_: Exception) {}
    }

    override fun onDestroy() {
        stopRequested = true
        agentLoop?.stop()
        agentLoop?.release()
        serviceJob?.cancel()
        serviceScope.cancel()
        com.privacy.agent.cloud.MaskImageHttpServer.shutdown()
        instance = null
        super.onDestroy()
    }

    fun stopAgent() {
        PrivacyAgentAccessibilityService.instance?.hideProgressOverlay()
        stopRequested = true
        agentLoop?.stop()
        serviceJob?.cancel(CancellationException("User stopped agent"))
        serviceJob = null
        _status.value = AgentLoop.Status.IDLE
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    fun togglePause(): Boolean {
        if (stopRequested) return false
        val paused = agentLoop?.togglePause() ?: false
        updateNotification(if (paused) "任务已暂停" else "任务执行中...")
        return paused
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "Agent运行状态",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("个人AI小助手")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }
}
