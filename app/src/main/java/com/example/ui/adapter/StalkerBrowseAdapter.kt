package com.example.ui.adapter

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.image.TvImageLoader
import com.example.data.stalker.StalkerCategory
import com.example.data.stalker.StalkerItemKind
import com.example.data.stalker.StalkerMediaItem
import com.example.data.stalker.StalkerMediaType
import com.example.data.stalker.StalkerPortal
import com.example.ui.util.FocusUtils

sealed class StalkerListItem {
    abstract val stableId: String

    data class PortalRow(val portal: StalkerPortal) : StalkerListItem() {
        override val stableId: String = "portal_${portal.id}"
    }

    data class SectionRow(
        val mediaType: StalkerMediaType,
        val subtitle: String
    ) : StalkerListItem() {
        override val stableId: String = "section_${mediaType.name}"
    }

    data class CategoryRow(val category: StalkerCategory) : StalkerListItem() {
        override val stableId: String = "cat_${category.mediaType.name}_${category.id}"
    }

    data class MediaRow(val item: StalkerMediaItem) : StalkerListItem() {
        override val stableId: String =
            "media_${item.mediaType.name}_${item.kind.name}_${item.id}_${item.seriesNumber}"
    }
}

class StalkerBrowseAdapter(
    private val onPortalClick: (StalkerPortal) -> Unit,
    private val onPortalDelete: (StalkerPortal) -> Unit,
    private val onPortalRename: (StalkerPortal) -> Unit,
    private val onSectionClick: (StalkerMediaType) -> Unit,
    private val onCategoryClick: (StalkerCategory) -> Unit,
    private val onCategoryLongClick: (StalkerCategory, Int) -> Unit,
    private val onMediaClick: (StalkerMediaItem, Int) -> Unit,
    private val onMediaLongClick: (StalkerMediaItem, Int) -> Unit
) : ListAdapter<StalkerListItem, RecyclerView.ViewHolder>(DIFF) {

    private var imageHeaders: Map<String, String> = emptyMap()

    companion object {
        const val VIEW_TYPE_PORTAL = 0
        const val VIEW_TYPE_SECTION = 1
        const val VIEW_TYPE_CATEGORY = 2
        const val VIEW_TYPE_CHANNEL = 3
        const val VIEW_TYPE_MEDIA_POSTER = 4

        private const val PAYLOAD_FAV = "payload_stalker_fav"

        private val DIFF = object : DiffUtil.ItemCallback<StalkerListItem>() {
            override fun areItemsTheSame(oldItem: StalkerListItem, newItem: StalkerListItem): Boolean =
                oldItem.stableId == newItem.stableId

            override fun areContentsTheSame(oldItem: StalkerListItem, newItem: StalkerListItem): Boolean =
                oldItem == newItem

            override fun getChangePayload(oldItem: StalkerListItem, newItem: StalkerListItem): Any? {
                if (oldItem is StalkerListItem.CategoryRow &&
                    newItem is StalkerListItem.CategoryRow &&
                    oldItem.category.copy(isFavorite = newItem.category.isFavorite) == newItem.category
                ) {
                    return PAYLOAD_FAV
                }
                if (oldItem is StalkerListItem.MediaRow &&
                    newItem is StalkerListItem.MediaRow &&
                    oldItem.item.copy(isFavorite = newItem.item.isFavorite) == newItem.item
                ) {
                    return PAYLOAD_FAV
                }
                return super.getChangePayload(oldItem, newItem)
            }
        }
    }

    fun setImageHeaders(headers: Map<String, String>) {
        imageHeaders = headers
    }

    fun findPositionByItemId(id: String): Int {
        for (i in 0 until itemCount) {
            when (val row = getItem(i)) {
                is StalkerListItem.MediaRow -> if (row.item.id == id) return i
                is StalkerListItem.PortalRow -> if (row.portal.id == id) return i
                is StalkerListItem.CategoryRow -> if (row.category.id == id) return i
                else -> {}
            }
        }
        return RecyclerView.NO_POSITION
    }

    fun updateCategoryFavorite(position: Int, isFavorite: Boolean) {
        if (position !in 0 until itemCount) return
        val row = getItem(position) as? StalkerListItem.CategoryRow ?: return
        val updated = currentList.toMutableList()
        updated[position] = StalkerListItem.CategoryRow(row.category.copy(isFavorite = isFavorite))
        submitList(updated)
    }

    fun updateMediaFavorite(position: Int, itemId: String, isFavorite: Boolean) {
        if (position in 0 until itemCount) {
            val row = getItem(position) as? StalkerListItem.MediaRow
            if (row != null && row.item.id == itemId) {
                val updated = currentList.toMutableList()
                updated[position] = StalkerListItem.MediaRow(row.item.copy(isFavorite = isFavorite))
                submitList(updated)
                return
            }
        }
        for (i in 0 until itemCount) {
            val row = getItem(i) as? StalkerListItem.MediaRow ?: continue
            if (row.item.id == itemId) {
                val updated = currentList.toMutableList()
                updated[i] = StalkerListItem.MediaRow(row.item.copy(isFavorite = isFavorite))
                submitList(updated)
                return
            }
        }
    }

    override fun getItemViewType(position: Int): Int {
        if (position !in 0 until itemCount) return VIEW_TYPE_CHANNEL
        return when (val row = getItem(position)) {
            is StalkerListItem.PortalRow -> VIEW_TYPE_PORTAL
            is StalkerListItem.SectionRow -> VIEW_TYPE_SECTION
            is StalkerListItem.CategoryRow -> VIEW_TYPE_CATEGORY
            is StalkerListItem.MediaRow -> {
                if (row.item.mediaType == StalkerMediaType.ITV && row.item.kind == StalkerItemKind.CHANNEL) {
                    VIEW_TYPE_CHANNEL
                } else {
                    VIEW_TYPE_MEDIA_POSTER
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_PORTAL -> PortalViewHolder(
                inflater.inflate(R.layout.item_stalker_portal_card, parent, false)
            )
            VIEW_TYPE_SECTION -> SectionViewHolder(
                inflater.inflate(R.layout.item_stalker_section_card, parent, false)
            )
            VIEW_TYPE_CATEGORY -> CategoryViewHolder(
                inflater.inflate(R.layout.item_category_card, parent, false)
            )
            VIEW_TYPE_CHANNEL -> LiveChannelViewHolder(
                inflater.inflate(R.layout.item_channel_row, parent, false)
            )
            else -> MediaPosterViewHolder(
                inflater.inflate(R.layout.item_stalker_media_card, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is StalkerListItem.PortalRow -> (holder as PortalViewHolder).bind(row.portal)
            is StalkerListItem.SectionRow -> (holder as SectionViewHolder).bind(row)
            is StalkerListItem.CategoryRow -> (holder as CategoryViewHolder).bind(row.category)
            is StalkerListItem.MediaRow -> {
                if (holder is LiveChannelViewHolder) {
                    holder.bind(row.item)
                } else if (holder is MediaPosterViewHolder) {
                    holder.bind(row.item)
                    val maxLookahead = minOf(itemCount - 1, position + 6)
                    if (position + 1 <= maxLookahead) {
                        val loader = TvImageLoader.get(holder.itemView.context)
                        for (idx in (position + 1)..maxLookahead) {
                            val nextRow = getItem(idx)
                            if (nextRow is StalkerListItem.MediaRow &&
                                nextRow.item.kind != StalkerItemKind.CHANNEL
                            ) {
                                loader.preloadPoster(
                                    holder.itemView.context,
                                    nextRow.item.logoUrl,
                                    imageHeaders
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_FAV)) {
            when (val row = getItem(position)) {
                is StalkerListItem.CategoryRow -> (holder as? CategoryViewHolder)?.bindFavorite(row.category, animate = row.category.isFavorite)
                is StalkerListItem.MediaRow -> {
                    when (holder) {
                        is LiveChannelViewHolder -> holder.bindFavorite(row.item, animate = row.item.isFavorite)
                        is MediaPosterViewHolder -> holder.bindFavorite(row.item, animate = row.item.isFavorite)
                    }
                }
                else -> super.onBindViewHolder(holder, position, payloads)
            }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is MediaPosterViewHolder) {
            holder.recycle()
        }
    }

    inner class PortalViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tv_portal_name)
        private val tvMac: TextView = itemView.findViewById(R.id.tv_portal_mac)
        private val tvUrl: TextView = itemView.findViewById(R.id.tv_portal_url)
        private val btnDelete: ImageButton = itemView.findViewById(R.id.btn_delete_portal)
        private var boundPortal: StalkerPortal? = null

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
            FocusUtils.applyFocusHighlight(btnDelete, scale = 1.0f, elevationDp = 0f)
            itemView.isLongClickable = true

            itemView.setOnClickListener { boundPortal?.let(onPortalClick) }
            btnDelete.setOnClickListener { boundPortal?.let(onPortalDelete) }
            itemView.setOnLongClickListener {
                boundPortal?.let(onPortalRename)
                true
            }
            itemView.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        boundPortal?.let(onPortalRename)
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        fun bind(portal: StalkerPortal) {
            boundPortal = portal
            tvName.text = portal.name
            tvMac.text = portal.macAddress
            tvUrl.text = portal.portalUrl
        }
    }

    inner class SectionViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_section_icon)
        private val tvTitle: TextView = itemView.findViewById(R.id.tv_section_title)
        private val tvSub: TextView = itemView.findViewById(R.id.tv_section_sub)
        private var boundType: StalkerMediaType? = null

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
            itemView.setOnClickListener { boundType?.let(onSectionClick) }
        }

        fun bind(row: StalkerListItem.SectionRow) {
            boundType = row.mediaType
            tvTitle.text = row.mediaType.label
            tvSub.text = row.subtitle
            ivIcon.setImageResource(
                when (row.mediaType) {
                    StalkerMediaType.ITV -> R.drawable.ic_stalker_live
                    StalkerMediaType.VOD -> R.drawable.ic_stalker_movies
                    StalkerMediaType.SERIES -> R.drawable.ic_stalker_shows
                }
            )
        }
    }

    inner class CategoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_category_icon)
        private val tvName: TextView = itemView.findViewById(R.id.tv_category_name)
        private val tvSubtitle: TextView = itemView.findViewById(R.id.tv_category_playlist)
        private val ivFavStar: ImageView = itemView.findViewById(R.id.iv_category_fav_star)
        private val tvCount: TextView = itemView.findViewById(R.id.tv_category_count)
        private var boundCategory: StalkerCategory? = null

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
            itemView.isLongClickable = true

            itemView.setOnClickListener { boundCategory?.let(onCategoryClick) }
            itemView.setOnLongClickListener {
                triggerLongClick()
                true
            }
            itemView.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        triggerLongClick()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        private fun triggerLongClick() {
            val cat = boundCategory ?: return
            val pos = bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onCategoryLongClick(cat, pos)
            }
        }

        fun bind(cat: StalkerCategory) {
            boundCategory = cat
            tvName.text = cat.title
            tvSubtitle.visibility = View.GONE
            if (cat.isAllCategory) {
                ivIcon.setImageResource(R.drawable.ic_star_filled)
                tvCount.text = "ALL"
                tvCount.setBackgroundResource(R.drawable.bg_badge_gold)
                tvCount.setTextColor(0xFF121212.toInt())
            } else {
                ivIcon.setImageResource(
                    when (cat.mediaType) {
                        StalkerMediaType.ITV -> R.drawable.ic_stalker_live
                        StalkerMediaType.VOD -> R.drawable.ic_stalker_movies
                        StalkerMediaType.SERIES -> R.drawable.ic_stalker_shows
                    }
                )
                tvCount.text = cat.mediaType.label.uppercase()
                tvCount.setBackgroundResource(R.drawable.bg_badge)
                tvCount.setTextColor(ContextCompat.getColor(itemView.context, R.color.zen_gold))
            }
            bindFavorite(cat, animate = false)
        }

        fun bindFavorite(cat: StalkerCategory, animate: Boolean) {
            boundCategory = cat
            itemView.setBackgroundResource(
                when {
                    cat.isAllCategory -> R.drawable.bg_card_category_all
                    cat.isFavorite -> R.drawable.bg_card_channel_fav
                    else -> R.drawable.bg_card_channel
                }
            )
            if (cat.isFavorite) {
                ivFavStar.visibility = View.VISIBLE
                if (animate) FocusUtils.animateFavoriteStar(ivFavStar)
            } else {
                ivFavStar.visibility = View.GONE
            }
        }
    }

    inner class LiveChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardRoot: View = itemView.findViewById(R.id.channel_card_root)
        private val tvName: TextView = itemView.findViewById(R.id.tv_channel_name)
        private val ivFavStar: ImageView = itemView.findViewById(R.id.iv_fav_star)
        private var boundItem: StalkerMediaItem? = null

        init {
            FocusUtils.applyFocusHighlight(cardRoot, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(cardRoot)
            cardRoot.isFocusable = true
            cardRoot.isClickable = true
            cardRoot.isLongClickable = true

            cardRoot.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onMediaClick(item, pos)
            }
            ivFavStar.setOnClickListener { toggleFav() }
            cardRoot.setOnLongClickListener {
                toggleFav()
                true
            }
            cardRoot.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        toggleFav()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        private fun toggleFav() {
            val item = boundItem ?: return
            val pos = bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onMediaLongClick(item, pos)
            }
        }

        fun bind(item: StalkerMediaItem) {
            boundItem = item
            tvName.text = item.name
            bindFavorite(item, animate = false)
        }

        fun bindFavorite(item: StalkerMediaItem, animate: Boolean) {
            boundItem = item
            if (item.isFavorite) {
                cardRoot.setBackgroundResource(R.drawable.bg_card_channel_fav)
                ivFavStar.visibility = View.VISIBLE
                if (animate) FocusUtils.animateFavoriteStar(ivFavStar)
            } else {
                cardRoot.setBackgroundResource(R.drawable.bg_card_channel)
                ivFavStar.visibility = View.GONE
            }
        }
    }

    inner class MediaPosterViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardRoot: View = itemView.findViewById(R.id.stalker_media_card_root)
        private val ivPoster: ImageView = itemView.findViewById(R.id.iv_media_poster)
        private val tvBadge: TextView = itemView.findViewById(R.id.tv_media_badge)
        private val tvTitle: TextView = itemView.findViewById(R.id.tv_media_title)
        private val ivFavStar: ImageView = itemView.findViewById(R.id.iv_media_fav_star)
        private var boundItem: StalkerMediaItem? = null

        init {
            FocusUtils.applyFocusHighlight(cardRoot, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(cardRoot)
            cardRoot.isFocusable = true
            cardRoot.isClickable = true
            cardRoot.isLongClickable = true

            cardRoot.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onMediaClick(item, pos)
            }
            ivFavStar.setOnClickListener { toggleFav() }
            cardRoot.setOnLongClickListener {
                toggleFav()
                true
            }
            cardRoot.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        toggleFav()
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }

        private fun toggleFav() {
            val item = boundItem ?: return
            val pos = bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onMediaLongClick(item, pos)
            }
        }

        fun bind(item: StalkerMediaItem) {
            boundItem = item
            tvTitle.text = item.name

            val badgeText = buildString {
                when (item.kind) {
                    StalkerItemKind.FOLDER -> append("FOLDER")
                    StalkerItemKind.SHOW -> append("SHOW")
                    StalkerItemKind.EPISODE -> append("EP ${item.seriesNumber.coerceAtLeast(1)}")
                    else -> {
                        if (item.year.isNotBlank()) append(item.year)
                        if (item.rating.isNotBlank()) {
                            if (isNotEmpty()) append(" • ")
                            append("★ ${item.rating}")
                        }
                    }
                }
            }
            if (badgeText.isNotBlank()) {
                tvBadge.text = badgeText
                tvBadge.visibility = View.VISIBLE
            } else {
                tvBadge.visibility = View.GONE
            }

            TvImageLoader.get(itemView.context).loadPoster(ivPoster, item.logoUrl, imageHeaders)
            bindFavorite(item, animate = false)
        }

        fun bindFavorite(item: StalkerMediaItem, animate: Boolean) {
            boundItem = item
            if (item.isFavorite) {
                cardRoot.setBackgroundResource(R.drawable.bg_card_channel_fav)
                ivFavStar.setImageResource(R.drawable.ic_star_filled)
                ivFavStar.visibility = View.VISIBLE
                if (animate) FocusUtils.animateFavoriteStar(ivFavStar)
            } else {
                cardRoot.setBackgroundResource(R.drawable.bg_card_channel)
                ivFavStar.setImageResource(R.drawable.ic_star_outline)
                ivFavStar.visibility = View.GONE
            }
        }

        fun recycle() {
            boundItem = null
            TvImageLoader.get(itemView.context).clear(ivPoster)
        }
    }
}
