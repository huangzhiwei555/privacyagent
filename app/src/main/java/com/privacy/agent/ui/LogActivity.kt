package com.privacy.agent.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.privacy.agent.databinding.ActivityLogBinding
import com.privacy.agent.service.AgentForegroundService
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLogBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnRefresh.setOnClickListener { loadLogs() }
        binding.btnExport.setOnClickListener { exportLogs() }
        binding.btnClear.setOnClickListener { clearLogs() }

        loadLogs()
    }

    private fun loadLogs() {
        binding.tvLogContent.text = "Reading logcat..."
        lifecycleScope.launch {
            val logs = withContext(Dispatchers.IO) { readLogcat() }
            binding.tvLogContent.text = logs.ifEmpty { "No logcat lines found" }
            scrollToBottom()
        }
    }

    private fun readLogcat(): String {
        var process: Process? = null
        return try {
            val logcat = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "1200")
                .redirectErrorStream(true)
                .start()
            process = logcat

            val selected = mutableListOf<String>()
            var keepFollowing = 0
            logcat.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (selected.size >= MAX_BUFFERED_LINES) break
                    if (isImportantLogcatLine(line)) {
                        selected += line
                        keepFollowing = STACK_CONTEXT_LINES
                    } else if (keepFollowing > 0 && line.isNotBlank()) {
                        selected += line
                        keepFollowing--
                    }
                }
            }

            if (!logcat.waitFor(LOGCAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                logcat.destroy()
                selected += "[LogActivity] logcat read timed out"
            }

            selected.takeLast(MAX_VISIBLE_LINES).joinToString("\n")
        } catch (e: Exception) {
            Log.e(TAG, "read logcat failed", e)
            "Read logcat failed: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            runCatching { process?.destroy() }
        }
    }

    private fun isImportantLogcatLine(line: String): Boolean {
        if (line.isBlank()) return false
        val keywords = listOf(
            packageName,
            "AgentLoop",
            "AgentService",
            "OCRProcessor",
            "HaSYolo",
            "HaSText",
            "LlamaInference",
            "LlamaJNI",
            "AndroidRuntime",
            "FATAL EXCEPTION",
            "Fatal signal",
            "OutOfMemory",
            "SIGSEGV",
            "SIGABRT"
        )
        return keywords.any { keyword -> line.contains(keyword, ignoreCase = true) }
    }

    private fun clearLogs() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { ProcessBuilder("logcat", "-c").start().waitFor() }
                runCatching { AgentForegroundService.getLogFile(this@LogActivity).delete() }
            }
            binding.tvLogContent.text = ""
            Toast.makeText(this@LogActivity, "logcat cleared", Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportLogs() {
        val text = binding.tvLogContent.text?.toString().orEmpty()
        if (text.isBlank() || text == "No logcat lines found" || text == "Reading logcat...") {
            Toast.makeText(this, "No logcat to export", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val exportFile = File(getExternalFilesDir(null), "logcat_export.txt")
            exportFile.writeText(text)

            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                exportFile
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Export logcat"))
        } catch (e: Exception) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(intent, "Export logcat"))
        }
    }

    private fun scrollToBottom() {
        binding.scrollLog.post {
            binding.scrollLog.fullScroll(View.FOCUS_DOWN)
        }
    }

    private companion object {
        const val TAG = "LogActivity"
        const val MAX_VISIBLE_LINES = 800
        const val MAX_BUFFERED_LINES = 1000
        const val STACK_CONTEXT_LINES = 30
        const val LOGCAT_TIMEOUT_MS = 3000L
    }
}
