package com.example.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.model.CategorySummary
import com.example.ui.util.FocusUtils

class CategoryAdapter(
    private val allChannelsLabel: String,
    private val onCategoryClick: (CategorySummary) -> Unit
) : ListAdapter<CategorySummary, CategoryAdapter.CategoryViewHolder>(CATEGORY_DIFF) {

    companion object {
        private val CATEGORY_DIFF = object : DiffUtil.ItemCallback<CategorySummary>() {
            override fun areItemsTheSame(oldItem: CategorySummary, newItem: CategorySummary): Boolean =
                oldItem.name == newItem.name

            override fun areContentsTheSame(oldItem: CategorySummary, newItem: CategorySummary): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CategoryViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_category_card, parent, false)
        return CategoryViewHolder(view)
    }

    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class CategoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_category_icon)
        private val tvName: TextView = itemView.findViewById(R.id.tv_category_name)
        private val tvCount: TextView = itemView.findViewById(R.id.tv_category_count)
        private var boundCategory: CategorySummary? = null

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 4f)
            FocusUtils.applyPressFeedback(itemView)
            itemView.setOnClickListener {
                boundCategory?.let(onCategoryClick)
            }
        }

        fun bind(category: CategorySummary) {
            boundCategory = category
            tvName.text = category.name
            tvCount.text = "${category.count} CH"

            val isAllChannels = category.name == allChannelsLabel
            if (isAllChannels) {
                itemView.setBackgroundResource(R.drawable.bg_card_category_all)
                ivIcon.setImageResource(R.drawable.ic_star_filled)
                tvCount.setBackgroundResource(R.drawable.bg_badge_gold)
                tvCount.setTextColor(0xFF121212.toInt())
            } else {
                itemView.setBackgroundResource(R.drawable.bg_card_channel)
                ivIcon.setImageResource(R.drawable.ic_nav_playlists)
                tvCount.setBackgroundResource(R.drawable.bg_badge)
                tvCount.setTextColor(ContextCompat.getColor(itemView.context, R.color.zen_gold))
            }
        }
    }
}
