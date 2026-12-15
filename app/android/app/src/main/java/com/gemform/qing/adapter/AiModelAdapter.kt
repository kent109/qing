package com.gemform.qing.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import android.content.res.ColorStateList
import com.gemform.qing.R
import com.gemform.qing.databinding.ItemAiModelBinding
import com.gemform.qing.model.AiModelEntity

/**
 * AI 模型列表适配器：单选，选中项右侧显示对钩。
 */
class AiModelAdapter(
    private val onItemClick: (AiModelEntity) -> Unit,
    private val onItemLongClick: (AiModelEntity) -> Unit,
    private val highlightColor: Int
) : ListAdapter<AiModelEntity, AiModelAdapter.ModelViewHolder>(DiffCallback()) {

    /** 当前选中的 modelId */
    var selectedModelId: String? = null
        private set

    fun updateSelectedModelId(modelId: String?) {
        val old = selectedModelId
        if (old == modelId) return
        selectedModelId = modelId
        notifyCheckChanged(old)
        notifyCheckChanged(modelId)
    }

    private fun notifyCheckChanged(modelId: String?) {
        if (modelId == null) return
        val pos = currentList.indexOfFirst { it.modelId == modelId }
        if (pos >= 0) notifyItemChanged(pos, PAYLOAD_CHECK)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ModelViewHolder {
        val binding = ItemAiModelBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ModelViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ModelViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onBindViewHolder(
        holder: ModelViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_CHECK)) {
            holder.bindCheck(getItem(position))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class ModelViewHolder(
        private val binding: ItemAiModelBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AiModelEntity) {
            binding.tvModelName.text = item.displayName
            bindCheck(item)
            binding.root.setOnClickListener { onItemClick(item) }
            binding.root.setOnLongClickListener {
                onItemLongClick(item)
                true
            }
        }

        fun bindCheck(item: AiModelEntity) {
            val selected = item.modelId == selectedModelId
            binding.ivCheck.visibility =
                if (selected) android.view.View.VISIBLE else android.view.View.GONE
            val textColor = if (selected) highlightColor
            else binding.root.context.getColor(R.color.onSurface)
            binding.tvModelName.setTextColor(textColor)
            binding.ivCheck.imageTintList = ColorStateList.valueOf(highlightColor)
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<AiModelEntity>() {
        override fun areItemsTheSame(oldItem: AiModelEntity, newItem: AiModelEntity): Boolean {
            return oldItem.providerId == newItem.providerId && oldItem.modelId == newItem.modelId
        }

        override fun areContentsTheSame(oldItem: AiModelEntity, newItem: AiModelEntity): Boolean {
            return oldItem == newItem
        }
    }

    companion object {
        private const val PAYLOAD_CHECK = "check_changed"
    }
}
