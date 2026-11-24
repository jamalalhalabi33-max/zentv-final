package com.example.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.model.VideoPlayerApp
import com.example.ui.util.FocusUtils

sealed class PlayerListRow {
    data class PlayerOption(val app: VideoPlayerApp) : PlayerListRow()
    data class LiveM3u8Setting(val enabled: Boolean) : PlayerListRow()
    data class GeminiApiKeySetting(val configured: Boolean, val maskedKey: String) : PlayerListRow()
}

class PlayerAdapter(
    private val onPlayerSelected: (VideoPlayerApp) -> Unit,
    private val onLiveM3u8Toggled: (Boolean) -> Unit = {},
    private val onGeminiApiKeyClick: () -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = mutableListOf<PlayerListRow>()
    private var selectedPackage: String? = null
    private var liveM3u8Enabled: Boolean = false
    private var geminiApiKey: String = ""

    companion object {
        private const val VIEW_TYPE_PLAYER = 0
        private const val VIEW_TYPE_SETTING_M3U8 = 1
        private const val VIEW_TYPE_SETTING_GEMINI = 2

        fun maskApiKey(key: String): String {
            val clean = key.trim()
            if (clean.length <= 6) return "••••"
            return "••••${clean.takeLast(4)}"
        }
    }

    fun submitData(
        newList: List<VideoPlayerApp>,
        currentPrefPackage: String?,
        liveM3u8Enabled: Boolean = false,
        geminiApiKey: String = ""
    ) {
        items.clear()
        for (app in newList) {
            items.add(PlayerListRow.PlayerOption(app))
        }
        items.add(PlayerListRow.LiveM3u8Setting(liveM3u8Enabled))
        val cleanKey = geminiApiKey.trim()
        items.add(
            PlayerListRow.GeminiApiKeySetting(
                configured = cleanKey.isNotEmpty(),
                maskedKey = maskApiKey(cleanKey)
            )
        )
        selectedPackage = currentPrefPackage
        this.liveM3u8Enabled = liveM3u8Enabled
        this.geminiApiKey = cleanKey
        notifyDataSetChanged()
    }

    fun updateGeminiApiKey(newKey: String) {
        val clean = newKey.trim()
        this.geminiApiKey = clean
        val idx = items.indexOfFirst { it is PlayerListRow.GeminiApiKeySetting }
        if (idx >= 0) {
            items[idx] = PlayerListRow.GeminiApiKeySetting(
                configured = clean.isNotEmpty(),
                maskedKey = maskApiKey(clean)
            )
            notifyItemChanged(idx)
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is PlayerListRow.PlayerOption -> VIEW_TYPE_PLAYER
            is PlayerListRow.LiveM3u8Setting -> VIEW_TYPE_SETTING_M3U8
            is PlayerListRow.GeminiApiKeySetting -> VIEW_TYPE_SETTING_GEMINI
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_player_row, parent, false)
        return when (viewType) {
            VIEW_TYPE_SETTING_M3U8 -> SettingToggleViewHolder(view)
            VIEW_TYPE_SETTING_GEMINI -> GeminiKeyViewHolder(view)
            else -> PlayerViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = items[position]) {
            is PlayerListRow.PlayerOption -> (holder as PlayerViewHolder).bind(row.app)
            is PlayerListRow.LiveM3u8Setting -> (holder as SettingToggleViewHolder).bind(liveM3u8Enabled)
            is PlayerListRow.GeminiApiKeySetting -> (holder as GeminiKeyViewHolder).bind(row)
        }
    }

    override fun getItemCount(): Int = items.size

    inner class PlayerViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_player_icon)
        private val tvName: TextView = itemView.findViewById(R.id.tv_player_name)
        private val tvPkg: TextView = itemView.findViewById(R.id.tv_player_pkg)
        private val tvSelected: TextView = itemView.findViewById(R.id.tv_player_selected)

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
        }

        fun bind(player: VideoPlayerApp) {
            tvName.text = player.label
            tvPkg.text = when {
                player.isBuiltIn -> itemView.context.getString(R.string.player_built_in_desc)
                player.isSystemDefault -> "System Intent Chooser"
                else -> player.packageName
            }

            if (player.icon != null) {
                ivIcon.setImageDrawable(player.icon)
            } else {
                ivIcon.setImageResource(R.drawable.ic_play)
            }

            val isSelected = if (player.isSystemDefault) {
                selectedPackage.isNullOrEmpty()
            } else {
                player.packageName == selectedPackage
            }

            tvSelected.text = "ACTIVE"
            tvSelected.setBackgroundResource(R.drawable.bg_badge)
            tvSelected.setTextColor(ContextCompat.getColor(itemView.context, R.color.zen_gold))
            tvSelected.visibility = if (isSelected) View.VISIBLE else View.GONE

            itemView.setOnClickListener {
                selectedPackage = if (player.isSystemDefault) null else player.packageName
                notifyDataSetChanged()
                onPlayerSelected(player)
            }
        }
    }

    inner class SettingToggleViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_player_icon)
        private val tvName: TextView = itemView.findViewById(R.id.tv_player_name)
        private val tvPkg: TextView = itemView.findViewById(R.id.tv_player_pkg)
        private val tvBadge: TextView = itemView.findViewById(R.id.tv_player_selected)

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
        }

        fun bind(enabled: Boolean) {
            val ctx = itemView.context
            ivIcon.setImageResource(R.drawable.ic_stalker_live)
            tvName.text = ctx.getString(R.string.setting_live_m3u8_title)
            tvPkg.text = ctx.getString(R.string.setting_live_m3u8_desc)
            tvBadge.visibility = View.VISIBLE
            if (enabled) {
                tvBadge.text = "ON"
                tvBadge.setBackgroundResource(R.drawable.bg_badge_gold)
                tvBadge.setTextColor(0xFF121212.toInt())
            } else {
                tvBadge.text = "OFF"
                tvBadge.setBackgroundResource(R.drawable.bg_badge)
                tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.zen_text_secondary))
            }

            itemView.setOnClickListener {
                val newState = !liveM3u8Enabled
                liveM3u8Enabled = newState
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    items[pos] = PlayerListRow.LiveM3u8Setting(newState)
                    notifyItemChanged(pos)
                } else {
                    notifyDataSetChanged()
                }
                onLiveM3u8Toggled(newState)
            }
        }
    }

    inner class GeminiKeyViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_player_icon)
        private val tvName: TextView = itemView.findViewById(R.id.tv_player_name)
        private val tvPkg: TextView = itemView.findViewById(R.id.tv_player_pkg)
        private val tvBadge: TextView = itemView.findViewById(R.id.tv_player_selected)

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
        }

        fun bind(row: PlayerListRow.GeminiApiKeySetting) {
            val ctx = itemView.context
            ivIcon.setImageResource(R.drawable.ic_ai_translate)
            tvName.text = ctx.getString(R.string.setting_gemini_title)
            tvPkg.text = if (row.configured) {
                ctx.getString(R.string.setting_gemini_desc_set, row.maskedKey)
            } else {
                ctx.getString(R.string.setting_gemini_desc_unset)
            }
            tvBadge.visibility = View.VISIBLE
            if (row.configured) {
                tvBadge.text = "CONFIGURED"
                tvBadge.setBackgroundResource(R.drawable.bg_badge_gold)
                tvBadge.setTextColor(0xFF121212.toInt())
            } else {
                tvBadge.text = "SET KEY"
                tvBadge.setBackgroundResource(R.drawable.bg_badge)
                tvBadge.setTextColor(ContextCompat.getColor(ctx, R.color.zen_gold))
            }

            itemView.setOnClickListener {
                onGeminiApiKeyClick()
            }
        }
    }
}
