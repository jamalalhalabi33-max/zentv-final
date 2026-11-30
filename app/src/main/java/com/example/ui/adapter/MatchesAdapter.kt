package com.example.ui.adapter

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.util.TypedValue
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
import com.example.data.matches.MatchStatus
import com.example.data.matches.SportMatch
import com.example.ui.util.FocusUtils

/**
 * Lightweight 2-column grid adapter for Today's Matches:
 * - Displays vertically centered team crest logos with zero team names.
 * - Live matches: subtle crimson red tint + bold "VS" (clickable).
 * - Ended matches: muted dark gray tint + big final score (not clickable).
 * - Upcoming matches: subtle warm yellow-gold tint + kickoff time (not clickable).
 */
class MatchesAdapter(
    private val onMatchClick: (SportMatch, Int) -> Unit
) : ListAdapter<SportMatch, MatchesAdapter.MatchViewHolder>(MatchDiffCallback) {

    private var lastLiveStates: Map<String, Boolean> = emptyMap()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        return getItem(position).id.hashCode().toLong()
    }

    /**
     * Submits a fresh list of matches and ensures any item whose wall-clock `isLiveNow` state
     * changed since the previous bind is rebound immediately even if raw model fields match.
     */
    fun submitMatches(list: List<SportMatch>, onCommitted: (() -> Unit)? = null) {
        val nowMs = System.currentTimeMillis()
        val prevStates = lastLiveStates
        val nextStates = HashMap<String, Boolean>(list.size)
        for (item in list) {
            nextStates[item.id] = item.isLiveNow(nowMs)
        }
        lastLiveStates = nextStates

        submitList(list) {
            for (i in list.indices) {
                val item = list[i]
                val wasLive = prevStates[item.id]
                val isLive = nextStates[item.id] ?: false
                if (wasLive != null && wasLive != isLive) {
                    notifyItemChanged(i)
                }
            }
            onCommitted?.invoke()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MatchViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_match_card, parent, false)
        return MatchViewHolder(view)
    }

    override fun onBindViewHolder(holder: MatchViewHolder, position: Int) {
        val match = getItem(position)
        holder.bind(match, System.currentTimeMillis())
    }

    inner class MatchViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivHomeLogo: ImageView = itemView.findViewById(R.id.iv_match_home_logo)
        private val ivAwayLogo: ImageView = itemView.findViewById(R.id.iv_match_away_logo)
        private val tvCenterMain: TextView = itemView.findViewById(R.id.tv_match_vs)
        private val tvCenterSub: TextView = itemView.findViewById(R.id.tv_match_status)

        private val colorPrimary = ContextCompat.getColor(itemView.context, R.color.zen_text_primary)
        private val colorMuted = ContextCompat.getColor(itemView.context, R.color.zen_text_muted)
        private val colorGold = ContextCompat.getColor(itemView.context, R.color.zen_gold)
        private val colorEndedScore = ContextCompat.getColor(itemView.context, R.color.zen_match_ended_score)

        private var boundMatch: SportMatch? = null

        private val liveClickListener = View.OnClickListener {
            val pos = bindingAdapterPosition
            val m = boundMatch
            if (pos != RecyclerView.NO_POSITION && m != null && m.isLiveNow(System.currentTimeMillis())) {
                onMatchClick(m, pos)
            }
        }

        init {
            FocusUtils.applyFocusHighlight(itemView, scale = 1.0f, elevationDp = 0f)
            FocusUtils.applyPressFeedback(itemView)
        }

        fun bind(match: SportMatch, nowMs: Long) {
            boundMatch = match
            val ctx = itemView.context

            ivHomeLogo.contentDescription = match.homeName.ifBlank { "Home team" }
            ivAwayLogo.contentDescription = match.awayName.ifBlank { "Away team" }

            val imageLoader = TvImageLoader.get(ctx)
            imageLoader.loadMatchTeamLogo(ivHomeLogo, match.homeLogo)
            imageLoader.loadMatchTeamLogo(ivAwayLogo, match.awayLogo)

            val liveNow = match.isLiveNow(nowMs)
            when {
                liveNow -> {
                    itemView.setBackgroundResource(R.drawable.bg_match_card_live)
                    itemView.setOnClickListener(liveClickListener)
                    itemView.isClickable = true
                    ivHomeLogo.clearColorFilter()
                    ivAwayLogo.clearColorFilter()
                    ivHomeLogo.alpha = 1.0f
                    ivAwayLogo.alpha = 1.0f

                    tvCenterMain.text = ctx.getString(R.string.match_vs)
                    tvCenterMain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                    tvCenterMain.setTextColor(colorPrimary)
                    tvCenterMain.alpha = 1.0f
                    tvCenterSub.alpha = 1.0f
                    tvCenterSub.visibility = View.GONE
                }
                match.status == MatchStatus.FINISHED -> {
                    itemView.setBackgroundResource(R.drawable.bg_match_card_ended)
                    itemView.setOnClickListener(null)
                    itemView.isClickable = false
                    ivHomeLogo.colorFilter = ENDED_LOGO_FILTER
                    ivAwayLogo.colorFilter = ENDED_LOGO_FILTER
                    ivHomeLogo.alpha = 0.45f
                    ivAwayLogo.alpha = 0.45f

                    val finalScore = match.getFinalScoreText()
                    if (finalScore.isNotEmpty()) {
                        tvCenterMain.text = finalScore
                        tvCenterMain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                        tvCenterMain.setTextColor(colorEndedScore)
                        tvCenterMain.alpha = 0.88f
                        tvCenterSub.text = ctx.getString(R.string.match_ft)
                        tvCenterSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        tvCenterSub.setTextColor(colorMuted)
                        tvCenterSub.alpha = 0.58f
                        tvCenterSub.visibility = View.VISIBLE
                    } else {
                        tvCenterMain.text = ctx.getString(R.string.match_ft)
                        tvCenterMain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                        tvCenterMain.setTextColor(colorMuted)
                        tvCenterMain.alpha = 0.68f
                        tvCenterSub.alpha = 0.58f
                        tvCenterSub.visibility = View.GONE
                    }
                }
                else -> {
                    itemView.setBackgroundResource(R.drawable.bg_match_card_upcoming)
                    itemView.setOnClickListener(null)
                    itemView.isClickable = false
                    ivHomeLogo.clearColorFilter()
                    ivAwayLogo.clearColorFilter()
                    ivHomeLogo.alpha = 1.0f
                    ivAwayLogo.alpha = 1.0f

                    tvCenterMain.text = ctx.getString(R.string.match_vs)
                    tvCenterMain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    tvCenterMain.setTextColor(colorGold)
                    tvCenterMain.alpha = 1.0f
                    tvCenterSub.text = match.localTimeText.ifBlank { match.rawTimeText.ifBlank { "TBD" } }
                    tvCenterSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                    tvCenterSub.setTextColor(colorPrimary)
                    tvCenterSub.alpha = 1.0f
                    tvCenterSub.visibility = View.VISIBLE
                }
            }
        }
    }

    private companion object {
        private val ENDED_LOGO_FILTER: ColorMatrixColorFilter by lazy {
            val saturation = ColorMatrix().apply { setSaturation(0.45f) }
            val darken = ColorMatrix(
                floatArrayOf(
                    0.75f, 0f, 0f, 0f, 0f,
                    0f, 0.75f, 0f, 0f, 0f,
                    0f, 0f, 0.75f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            saturation.postConcat(darken)
            ColorMatrixColorFilter(saturation)
        }
    }

    private object MatchDiffCallback : DiffUtil.ItemCallback<SportMatch>() {
        override fun areItemsTheSame(oldItem: SportMatch, newItem: SportMatch): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: SportMatch, newItem: SportMatch): Boolean =
            oldItem == newItem
    }
}
