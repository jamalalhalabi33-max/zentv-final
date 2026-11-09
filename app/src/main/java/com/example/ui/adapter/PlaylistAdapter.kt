package com.example.ui.adapter

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.model.Playlist
import com.example.ui.util.FocusUtils

class PlaylistAdapter(
    private val onPlaylistClick: (Playlist) -> Unit,
    private val onPlaylistDelete: (Playlist) -> Unit,
    private val onPlaylistRename: (Playlist) -> Unit
) : RecyclerView.Adapter<PlaylistAdapter.PlaylistViewHolder>() {

    private val items = mutableListOf<Playlist>()

    fun submitList(newList: List<Playlist>) {
        items.clear()
        items.addAll(newList)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlaylistViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_playlist_card, parent, false)
        return PlaylistViewHolder(view)
    }

    override fun onBindViewHolder(holder: PlaylistViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class PlaylistViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tv_playlist_name)
        private val tvSub: TextView = itemView.findViewById(R.id.tv_playlist_sub)
        private val tvCount: TextView = itemView.findViewById(R.id.tv_playlist_count)
        private val btnDelete: ImageButton = itemView.findViewById(R.id.btn_delete_playlist)

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 4f)
            FocusUtils.applyPressFeedback(itemView)
            FocusUtils.applyFocusHighlight(btnDelete, scale = 1.0f, elevationDp = 2f)
            FocusUtils.applyPressFeedback(btnDelete)
        }

        fun bind(playlist: Playlist) {
            tvName.text = playlist.name
            tvSub.text = "${playlist.sourceType}: ${playlist.sourcePath}"
            tvCount.text = "${playlist.channelCount} CH"

            itemView.setOnClickListener {
                onPlaylistClick(playlist)
            }

            // Long click to rename playlist
            itemView.setOnLongClickListener {
                onPlaylistRename(playlist)
                true
            }

            // Remote D-Pad Center long press to rename
            itemView.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) event.startTracking()
                    } else if (event.action == KeyEvent.ACTION_UP && event.isLongPress) {
                        onPlaylistRename(playlist)
                        return@setOnKeyListener true
                    }
                }
                false
            }

            btnDelete.setOnClickListener {
                onPlaylistDelete(playlist)
            }
        }
    }
}
