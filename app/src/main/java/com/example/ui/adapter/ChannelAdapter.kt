package com.example.ui.adapter

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.image.TvImageLoader
import com.example.data.model.Channel
import com.example.ui.util.FocusUtils

class ChannelAdapter(
    private val onChannelClick: (Channel) -> Unit,
    private val onChannelToggleFavorite: (Channel, Int) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.ChannelViewHolder>() {

    private val items = mutableListOf<Channel>()

    fun submitList(newList: List<Channel>) {
        items.clear()
        items.addAll(newList)
        notifyDataSetChanged()
    }

    fun updateFavorite(position: Int, isFav: Boolean) {
        if (position in 0 until items.size) {
            items[position].isFavorite = isFav
            notifyItemChanged(position)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false)
        return ChannelViewHolder(view)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardRoot: View = itemView.findViewById(R.id.channel_card_root)
        private val tvNumber: TextView = itemView.findViewById(R.id.tv_channel_number)
        private val ivLogo: ImageView = itemView.findViewById(R.id.iv_channel_logo)
        private val tvName: TextView = itemView.findViewById(R.id.tv_channel_name)
        private val tvSub: TextView = itemView.findViewById(R.id.tv_channel_sub)
        private val ivFavStar: ImageView = itemView.findViewById(R.id.iv_fav_star)
        private val llInfoFooter: View = itemView.findViewById(R.id.ll_info_footer)

        init {
            FocusUtils.applyFocusHighlight(cardRoot, scale = 1.04f, elevationDp = 10f)
            FocusUtils.applyPressFeedback(cardRoot)
            cardRoot.isFocusable = true
            cardRoot.isClickable = true
            cardRoot.isLongClickable = true
        }

        fun bind(channel: Channel) {
            tvNumber.text = channel.channelNumber.toString()
            tvName.text = channel.name
            val subText = if (channel.groupTitle.isNotEmpty()) {
                channel.groupTitle
            } else {
                channel.playlistName
            }
            tvSub.text = subText

            // Favorite visual state with gold glow and tactile star
            if (channel.isFavorite) {
                cardRoot.setBackgroundResource(R.drawable.bg_card_channel_fav)
                ivFavStar.setImageResource(R.drawable.ic_star_filled)
                ivFavStar.visibility = View.VISIBLE
                llInfoFooter.setBackgroundColor(0xFF262215.toInt())
            } else {
                cardRoot.setBackgroundResource(R.drawable.bg_card_channel)
                ivFavStar.setImageResource(R.drawable.ic_star_outline)
                ivFavStar.visibility = View.GONE
                llInfoFooter.setBackgroundColor(0xFF1E1E1E.toInt())
            }

            // Asynchronously load logo
            TvImageLoader.get(itemView.context).load(ivLogo, channel.logoUrl)

            // Short click -> tactile squish + launch playback
            cardRoot.setOnClickListener {
                cardRoot.animate()
                    .scaleX(0.97f)
                    .scaleY(0.97f)
                    .setDuration(70L)
                    .withEndAction {
                        val scale = if (cardRoot.isFocused) 1.04f else 1.0f
                        cardRoot.animate().scaleX(scale).scaleY(scale).setDuration(100L).start()
                        onChannelClick(channel)
                    }
                    .start()
            }

            // Direct star tap (with joyful spring burst animation!)
            ivFavStar.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    FocusUtils.animateFavoriteStar(ivFavStar)
                    onChannelToggleFavorite(channel, pos)
                }
            }

            // Touch / Mouse Long Press
            cardRoot.setOnLongClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    FocusUtils.animateFavoriteStar(ivFavStar)
                    onChannelToggleFavorite(channel, pos)
                }
                true
            }

            // TV Remote D-Pad Center / Enter Key Long Press
            cardRoot.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) {
                            event.startTracking()
                        }
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        val pos = bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) {
                            FocusUtils.animateFavoriteStar(ivFavStar)
                            onChannelToggleFavorite(channel, pos)
                        }
                        return@setOnKeyListener true
                    }
                }
                false
            }
        }
    }
}
