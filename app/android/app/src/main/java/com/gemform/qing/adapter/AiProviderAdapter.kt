package com.gemform.qing.adapter

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.gemform.qing.R
import com.gemform.qing.util.ai.AiProvider

/**
 * AI 提供商选择 BottomSheet 列表适配器。
 */
class AiProviderAdapter(
    private val providers: List<AiProvider>,
    private val currentProviderId: String,
    private val onSelected: (AiProvider) -> Unit,
    private val highlightColor: Int
) : RecyclerView.Adapter<AiProviderAdapter.ProviderViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProviderViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_ai_provider, parent, false)
        return ProviderViewHolder(view)
    }

    override fun getItemCount(): Int = providers.size

    override fun onBindViewHolder(holder: ProviderViewHolder, position: Int) {
        holder.bind(providers[position])
    }

    inner class ProviderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private val ivLogo: android.widget.ImageView = itemView.findViewById(R.id.ivLogo)
        private val tvName: TextView = itemView.findViewById(R.id.tvProviderName)
        private val ivCheck: android.widget.ImageView =
            itemView.findViewById(R.id.ivProviderCheck)

        fun bind(provider: AiProvider) {
            val selected = provider.providerId == currentProviderId
            if (provider.logoRes != 0) {
                ivLogo.setImageResource(provider.logoRes)
                ivLogo.contentDescription = provider.displayName
                ivLogo.visibility = View.VISIBLE
            } else {
                ivLogo.setImageDrawable(null)
                ivLogo.visibility = View.GONE
            }
            tvName.text = provider.displayName
            val textColor = if (selected) highlightColor
            else itemView.context.getColor(R.color.onSurface)
            tvName.setTextColor(textColor)
            ivCheck.imageTintList = ColorStateList.valueOf(highlightColor)
            ivCheck.visibility = if (selected) View.VISIBLE else View.GONE
            itemView.setOnClickListener { onSelected(provider) }
        }
    }
}
