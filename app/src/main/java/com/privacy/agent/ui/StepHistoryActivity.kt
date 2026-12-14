package com.privacy.agent.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.privacy.agent.R
import com.privacy.agent.databinding.ActivityStepHistoryBinding
import com.privacy.agent.util.StepDataStore
import com.privacy.agent.util.StepImageLoader
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 执行记录页 —— 查看/删除每步的截图和掩码图
 */
class StepHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStepHistoryBinding
    private lateinit var adapter: StepAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStepHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarHistory.setNavigationOnClickListener { finish() }

        // 加载持久化的步骤数据
        StepDataStore.load(this)

        adapter = StepAdapter(
            scope = lifecycleScope,
            onItemClick = { index ->
                val intent = Intent(this, StepDetailActivity::class.java)
                intent.putExtra("step_index", index)
                startActivity(intent)
            },
            onDeleteClick = { index ->
                val step = StepDataStore.getStep(index) ?: return@StepAdapter
                AlertDialog.Builder(this)
                    .setMessage(getString(R.string.confirm_delete_step, step.stepIndex))
                    .setPositiveButton("删除") { _, _ ->
                        StepDataStore.removeStep(this@StepHistoryActivity, index)
                        refreshList()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        )

        binding.rvSteps.layoutManager = LinearLayoutManager(this)
        binding.rvSteps.adapter = adapter

        binding.btnClearAll.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.confirm_clear_all))
                .setPositiveButton("清空") { _, _ ->
                    StepDataStore.clear(this)
                    refreshList()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        refreshList()
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun refreshList() {
        val steps = StepDataStore.getSteps()
        adapter.submitList(steps)

        val isEmpty = steps.isEmpty()
        binding.rvSteps.visibility = if (isEmpty) View.GONE else View.VISIBLE
        binding.tvEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE

        val sizeMB = StepDataStore.getStorageSizeMB(this)
        binding.tvFileCount.text = "${steps.size} 条记录，%.1f MB".format(sizeMB)
    }

    class StepAdapter(
        private val scope: kotlinx.coroutines.CoroutineScope,
        private val onItemClick: (Int) -> Unit,
        private val onDeleteClick: (Int) -> Unit
    ) : RecyclerView.Adapter<StepAdapter.VH>() {

        private var items = listOf<StepDataStore.StepData>()

        fun submitList(list: List<StepDataStore.StepData>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_step, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val step = items[position]
            holder.loadJob?.cancel()
            holder.ivThumb.setImageDrawable(null)
            holder.ivMaskThumb.setImageDrawable(null)

            holder.loadJob = scope.launch {
                val screenshot = withContext(Dispatchers.IO) {
                    step.screenshotPath?.let { StepImageLoader.decodeThumbnail(it) }
                }
                val mask = withContext(Dispatchers.IO) {
                    step.maskPath?.let { StepImageLoader.decodeThumbnail(it) }
                }
                if (holder.adapterPosition == position) {
                    holder.ivThumb.setImageBitmap(screenshot)
                    holder.ivMaskThumb.setImageBitmap(mask)
                }
            }

            holder.tvTitle.text = "第 ${step.stepIndex} 步"
            holder.tvInfo.text = "OCR:${step.ocrCount} 脱敏:${step.redactedCount} 图像:${step.imageDetections} | ${step.durationMs}ms"
            holder.tvAction.text = "动作: ${StepDataStore.formatAction(step)}"

            holder.itemView.setOnClickListener { onItemClick(position) }
            holder.btnDelete.setOnClickListener { onDeleteClick(position) }
        }

        override fun onViewRecycled(holder: VH) {
            holder.loadJob?.cancel()
            holder.ivThumb.setImageDrawable(null)
            holder.ivMaskThumb.setImageDrawable(null)
            super.onViewRecycled(holder)
        }

        override fun getItemCount() = items.size

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            var loadJob: Job? = null
            val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
            val ivMaskThumb: ImageView = view.findViewById(R.id.ivMaskThumb)
            val tvTitle: TextView = view.findViewById(R.id.tvStepTitle)
            val tvInfo: TextView = view.findViewById(R.id.tvStepInfo)
            val tvAction: TextView = view.findViewById(R.id.tvStepAction)
            val btnDelete: ImageButton = view.findViewById(R.id.btnDelete)
        }
    }
}
