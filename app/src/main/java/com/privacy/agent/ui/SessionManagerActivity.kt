package com.privacy.agent.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.privacy.agent.R
import com.privacy.agent.databinding.ActivitySessionManagerBinding
import com.privacy.agent.util.StepDataStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SessionManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySessionManagerBinding
    private lateinit var adapter: SessionAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySessionManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarSessions.setNavigationOnClickListener { finish() }
        binding.btnCreateSession.setOnClickListener { showCreateDialog() }

        adapter = SessionAdapter(
            onOpen = { session ->
                if (StepDataStore.loadSession(this, session.sessionId)) {
                    startActivity(Intent(this, StepHistoryActivity::class.java))
                } else {
                    Toast.makeText(this, "无法打开该归档", Toast.LENGTH_SHORT).show()
                }
            },
            onDetails = { session -> showDetailsDialog(session) },
            onEdit = { session -> showEditDialog(session) },
            onDelete = { session -> showDeleteDialog(session) }
        )
        binding.rvSessions.layoutManager = LinearLayoutManager(this)
        binding.rvSessions.adapter = adapter

        refreshList()
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun refreshList() {
        val sessions = StepDataStore.getSessions(this)
        adapter.submitList(sessions)
        binding.tvSessionCount.text = "${sessions.size} 个会话归档"
        binding.rvSessions.visibility = if (sessions.isEmpty()) View.GONE else View.VISIBLE
        binding.tvEmptySessions.visibility = if (sessions.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showCreateDialog() {
        val input = EditText(this).apply {
            hint = "归档名称或任务描述"
            setSingleLine(false)
            minLines = 2
        }
        AlertDialog.Builder(this)
            .setTitle("新增会话归档")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                StepDataStore.createEmptySession(this, input.text?.toString().orEmpty())
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditDialog(session: StepDataStore.SessionSummary) {
        val input = EditText(this).apply {
            setText(session.taskDescription)
            setSelection(text.length)
            setSingleLine(false)
            minLines = 2
        }
        AlertDialog.Builder(this)
            .setTitle("编辑会话归档")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                StepDataStore.updateSessionTask(this, session.sessionId, input.text?.toString().orEmpty())
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDeleteDialog(session: StepDataStore.SessionSummary) {
        AlertDialog.Builder(this)
            .setTitle("删除会话归档")
            .setMessage("确定删除“${session.displayTitle()}”？该会话的步骤、截图、掩码图和导出记录都会删除。")
            .setPositiveButton("删除") { _, _ ->
                StepDataStore.deleteSession(this, session.sessionId)
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDetailsDialog(session: StepDataStore.SessionSummary) {
        val text = buildString {
            appendLine("会话ID: ${session.sessionId}")
            appendLine("状态: ${session.status}")
            appendLine("任务: ${session.taskDescription.ifBlank { "未命名" }}")
            appendLine("脱敏任务: ${session.redactedTaskDescription.ifBlank { "无" }}")
            appendLine("模型: ${session.providerLabel.ifBlank { "未知" }} / ${session.modelName.ifBlank { "未知" }}")
            appendLine("步骤数: ${session.stepCount}")
            appendLine("隐私值: ${session.privacyValueCount}")
            appendLine("占位符替换: ${session.placeholderReplacementCount}")
            appendLine("动作记录: ${session.actionCount}")
            appendLine("更新时间: ${formatTime(session.updatedAt)}")
            appendLine("存储目录: ${session.storageDirPath}")
            session.evaluationDirPath?.let { appendLine("导出目录: $it") }
            session.privacyValuesJsonPath?.let { appendLine("隐私值文件: $it") }
            session.actionsJsonPath?.let { appendLine("动作文件: $it") }
        }
        AlertDialog.Builder(this)
            .setTitle("归档详情")
            .setMessage(text)
            .setPositiveButton("查看步骤") { _, _ ->
                if (StepDataStore.loadSession(this, session.sessionId)) {
                    startActivity(Intent(this, StepHistoryActivity::class.java))
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    class SessionAdapter(
        private val onOpen: (StepDataStore.SessionSummary) -> Unit,
        private val onDetails: (StepDataStore.SessionSummary) -> Unit,
        private val onEdit: (StepDataStore.SessionSummary) -> Unit,
        private val onDelete: (StepDataStore.SessionSummary) -> Unit
    ) : RecyclerView.Adapter<SessionAdapter.VH>() {

        private var items = listOf<StepDataStore.SessionSummary>()

        fun submitList(list: List<StepDataStore.SessionSummary>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_session, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val session = items[position]
            holder.tvTitle.text = session.displayTitle()
            holder.tvMeta.text =
                "${session.status} | ${session.stepCount}步 | 隐私${session.privacyValueCount} | 动作${session.actionCount} | ${formatTime(session.updatedAt)}"
            holder.tvPath.text = session.storageDirPath
            holder.itemView.setOnClickListener { onDetails(session) }
            holder.btnOpen.setOnClickListener { onOpen(session) }
            holder.btnEdit.setOnClickListener { onEdit(session) }
            holder.btnDelete.setOnClickListener { onDelete(session) }
        }

        override fun getItemCount(): Int = items.size

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvSessionTitle)
            val tvMeta: TextView = view.findViewById(R.id.tvSessionMeta)
            val tvPath: TextView = view.findViewById(R.id.tvSessionPath)
            val btnOpen: MaterialButton = view.findViewById(R.id.btnOpenSession)
            val btnEdit: MaterialButton = view.findViewById(R.id.btnEditSession)
            val btnDelete: MaterialButton = view.findViewById(R.id.btnDeleteSession)
        }
    }

}

private val sessionDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

private fun StepDataStore.SessionSummary.displayTitle(): String {
    return taskDescription.ifBlank { redactedTaskDescription }.ifBlank { sessionId.take(8) }
}

private fun formatTime(timestamp: Long): String {
    return sessionDateFormat.format(Date(timestamp))
}
