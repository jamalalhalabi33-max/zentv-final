package com.example.ui.adapter

import android.view.KeyEvent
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
import com.example.data.image.TvImageLoader
import com.example.data.model.Channel
import com.example.data.model.FavoriteCategory
import com.example.ui.util.FocusUtils

sealed class FavoriteListItem {
    abstract val stableId: String

    data class Header(val title: String, val count: Int) : FavoriteListItem() {
        override val stableId: String = "header_$title"
    }

    data class CategoryItem(
        val category: FavoriteCategory,
        val displayTitle: String
    ) : FavoriteListItem() {
        override val stableId: String = "cat_${category.id}"
    }

    data class ChannelItem(val channel: Channel) : FavoriteListItem() {
        override val stableId: String = "ch_${channel.id}"
    }
}

class FavoritesAdapter(
    private val onCategoryClick: (FavoriteCategory) -> Unit,
    private val onCategoryLongClick: (FavoriteCategory) -> Unit,
    private val onChannelClick: (Channel, Int) -> Unit,
    private val onChannelToggleFavorite: (Channel, Int) -> Unit
) : ListAdapter<FavoriteListItem, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_CATEGORY = 1
        const val VIEW_TYPE_CHANNEL = 2

        private val DIFF = object : DiffUtil.ItemCallback<FavoriteListItem>() {
            override fun areItemsTheSame(oldItem: FavoriteListItem, newItem: FavoriteListItem): Boolean =
                oldItem.stableId == newItem.stableId

            override fun areContentsTheSame(oldItem: FavoriteListItem, newItem: FavoriteListItem): Boolean =
                oldItem == newItem
        }
    }

    fun findPositionByChannelId(channelId: String): Int {
        for (i in 0 until itemCount) {
            val item = getItem(i)
            if (item is FavoriteListItem.ChannelItem && item.channel.id == channelId) {
                return i
            }
        }
        return RecyclerView.NO_POSITION
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is FavoriteListItem.Header -> VIEW_TYPE_HEADER
            is FavoriteListItem.CategoryItem -> VIEW_TYPE_CATEGORY
            is FavoriteListItem.ChannelItem -> VIEW_TYPE_CHANNEL
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderViewHolder(
                inflater.inflate(R.layout.item_favorites_header, parent, false)
            )
            VIEW_TYPE_CATEGORY -> FavCategoryViewHolder(
                inflater.inflate(R.layout.item_category_card, parent, false)
            )
            else -> FavChannelViewHolder(
                inflater.inflate(R.layout.item_favorite_channel_card, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is FavoriteListItem.Header -> (holder as HeaderViewHolder).bind(item)
            is FavoriteListItem.CategoryItem -> (holder as FavCategoryViewHolder).bind(item)
            is FavoriteListItem.ChannelItem -> {
                (holder as FavChannelViewHolder).bind(item.channel)
                val maxLookahead = minOf(itemCount - 1, position + 6)
                if (position + 1 <= maxLookahead) {
                    val loader = TvImageLoader.get(holder.itemView.context)
                    for (idx in (position + 1)..maxLookahead) {
                        val next = getItem(idx)
                        if (next is FavoriteListItem.ChannelItem) {
                            loader.cacheFavoriteLogo(holder.itemView.context, next.channel.logoUrl)
                        }
                    }
                }
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is FavChannelViewHolder) {
            holder.recycle()
        }
    }

    class HeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvTitle: TextView = itemView.findViewById(R.id.tv_favorites_section_title)
        private val tvCount: TextView = itemView.findViewById(R.id.tv_favorites_section_count)

        fun bind(item: FavoriteListItem.Header) {
            tvTitle.text = item.title
            tvCount.text = item.count.toString()
        }
    }

    inner class FavCategoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_category_icon)
        private val tvName: TextView = itemView.findViewById(R.id.tv_category_name)
        private val tvPlaylist: TextView = itemView.findViewById(R.id.tv_category_playlist)
        private val ivFavStar: ImageView = itemView.findViewById(R.id.iv_category_fav_star)
        private val tvCount: TextView = itemView.findViewById(R.id.tv_category_count)
        private var boundCategory: FavoriteCategory? = null

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
            itemView.isLongClickable = true

            itemView.setOnClickListener {
                boundCategory?.let(onCategoryClick)
            }

            itemView.setOnLongClickListener {
                boundCategory?.let(onCategoryLongClick)
                true
            }

            itemView.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        boundCategory?.let(onCategoryLongClick)
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        fun bind(item: FavoriteListItem.CategoryItem) {
            val cat = item.category
            boundCategory = cat
            tvName.text = item.displayTitle
            tvPlaylist.text = cat.playlistName
            tvPlaylist.visibility = View.VISIBLE
            tvCount.text = "${cat.channelCount} CH"
            ivFavStar.visibility = View.VISIBLE

            if (cat.isAllChannels) {
                itemView.setBackgroundResource(R.drawable.bg_card_category_all)
                ivIcon.setImageResource(R.drawable.ic_star_filled)
                tvCount.setBackgroundResource(R.drawable.bg_badge_gold)
                tvCount.setTextColor(0xFF121212.toInt())
            } else {
                itemView.setBackgroundResource(R.drawable.bg_card_channel_fav)
                ivIcon.setImageResource(R.drawable.ic_nav_playlists)
                tvCount.setBackgroundResource(R.drawable.bg_badge)
                tvCount.setTextColor(ContextCompat.getColor(itemView.context, R.color.zen_gold))
            }
        }
    }

    inner class FavChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardRoot: View = itemView.findViewById(R.id.channel_card_root)
        private val ivLogo: ImageView = itemView.findViewById(R.id.iv_channel_logo)
        private val tvName: TextView = itemView.findViewById(R.id.tv_channel_name)
        private val ivFavStar: ImageView = itemView.findViewById(R.id.iv_fav_star)

        private var boundChannel: Channel? = null
        private var lastBoundFavorite: Boolean? = null

        init {
            FocusUtils.applyFocusHighlight(cardRoot, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(cardRoot)
            cardRoot.isFocusable = true
            cardRoot.isClickable = true
            cardRoot.isLongClickable = true

            cardRoot.setOnClickListener {
                val ch = boundChannel ?: return@setOnClickListener
                onChannelClick(ch, bindingAdapterPosition)
            }

            ivFavStar.setOnClickListener {
                val ch = boundChannel ?: return@setOnClickListener
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    FocusUtils.animateFavoriteStar(ivFavStar)
                    onChannelToggleFavorite(ch, pos)
                }
            }

            cardRoot.setOnLongClickListener {
                val ch = boundChannel ?: return@setOnLongClickListener true
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    FocusUtils.animateFavoriteStar(ivFavStar)
                    onChannelToggleFavorite(ch, pos)
                }
                true
            }

            cardRoot.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        val ch = boundChannel ?: return@setOnKeyListener true
                        val pos = bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) {
                            FocusUtils.animateFavoriteStar(ivFavStar)
                            onChannelToggleFavorite(ch, pos)
                        }
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        fun bind(channel: Channel) {
            boundChannel = channel
            tvName.text = channel.name

            if (lastBoundFavorite != channel.isFavorite) {
                lastBoundFavorite = channel.isFavorite
                if (channel.isFavorite) {
                    cardRoot.setBackgroundResource(R.drawable.bg_card_channel_fav)
                    ivFavStar.setImageResource(R.drawable.ic_star_filled)
                    ivFavStar.visibility = View.VISIBLE
                } else {
                    cardRoot.setBackgroundResource(R.drawable.bg_card_channel)
                    ivFavStar.setImageResource(R.drawable.ic_star_outline)
                    ivFavStar.visibility = View.GONE
                }
            }

            TvImageLoader.get(itemView.context).load(ivLogo, channel.logoUrl)
        }

        fun recycle() {
            boundChannel = null
            TvImageLoader.get(itemView.context).clear(ivLogo)
        }
    }
}
