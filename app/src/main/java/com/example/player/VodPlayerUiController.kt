package com.example.player

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.TimeBar
import com.example.R
import com.example.ai.AiSubtitleLanguage
import com.example.ai.ExtractionSource
import com.example.ai.GeminiSubtitleTranslator
import com.example.ai.SubtitleExtractor
import com.example.ai.TimedSubtitleCue
import com.example.data.settings.SettingsManager
import com.example.ui.util.MobileScreenHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.Formatter
import java.util.Locale

@OptIn(UnstableApi::class)
class VodPlayerUiController(
    private val activity: PlayerActivity,
    private val lifecycleScope: LifecycleCoroutineScope,
    private var playerView: PlayerView,
    private val controllerRoot: View,
    private val aiSubtitleView: SubtitleView,
    private val streamTitle: String,
    private val streamUri: Uri,
    private val headers: Map<String, String>,
    private val externalSubtitleUrl: String?,
    private val onClosePlayer: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val formatBuilder = StringBuilder()
    private val formatter = Formatter(formatBuilder, Locale.US)

    private val hudGroup: View = controllerRoot.findViewById(R.id.vod_hud_group)
    private val btnBack: View = controllerRoot.findViewById(R.id.btn_vod_back)
    private val tvTitle: TextView = controllerRoot.findViewById(R.id.tv_vod_title)
    private val btnDecoder: TextView = controllerRoot.findViewById(R.id.btn_vod_decoder)
    private val btnRew: ImageButton = controllerRoot.findViewById(R.id.btn_vod_rew)
    private val btnPlayPause: ImageButton = controllerRoot.findViewById(R.id.btn_vod_play_pause)
    private val btnFfwd: ImageButton = controllerRoot.findViewById(R.id.btn_vod_ffwd)
    private val tvPosition: TextView = controllerRoot.findViewById(R.id.tv_vod_position)
    private val tvDuration: TextView = controllerRoot.findViewById(R.id.tv_vod_duration)
    private val timeBar: DefaultTimeBar = controllerRoot.findViewById(R.id.vod_time_bar)
    private val btnSoundtrack: View = controllerRoot.findViewById(R.id.btn_vod_soundtrack)
    private val tvSoundtrackLabel: TextView = controllerRoot.findViewById(R.id.tv_vod_soundtrack_label)
    private val btnSubtitles: View = controllerRoot.findViewById(R.id.btn_vod_subtitles)
    private val tvSubtitlesLabel: TextView = controllerRoot.findViewById(R.id.tv_vod_subtitles_label)
    private val btnAiTranslate: View = controllerRoot.findViewById(R.id.btn_vod_ai_translate)
    private val tvAiTranslateLabel: TextView = controllerRoot.findViewById(R.id.tv_vod_ai_translate_label)
    private val pbAiTranslate: ProgressBar = controllerRoot.findViewById(R.id.pb_vod_ai_translate)
    private val legacyErrorOverlay: View = controllerRoot.findViewById(R.id.vod_error_overlay)

    private var engine: VodExoPlayerEngine? = null
    private var attachedPlayer: Player? = null
    private var activeErrorDialog: AlertDialog? = null
    private var isScrubbing = false
    private var isDialogOpen = false
    private var isHudVisible = true

    private var activeAiLanguage: AiSubtitleLanguage? = null
    private var activeAiCues: List<TimedSubtitleCue> = emptyList()
    private var lastLiveCueTranslatedCount = 0
    private var isTranslating = false
    private var aiJob: Job? = null
    private var liveIncrementalJob: Job? = null

    private val hideHudRunnable = Runnable {
        if (!isDialogOpen && !isScrubbing && attachedPlayer?.isPlaying == true) {
            hideController()
        }
    }

    private val progressUpdateRunnable = object : Runnable {
        override fun run() {
            updateProgressAndTime()
            updateAiSubtitleCueForCurrentPos()
            handler.postDelayed(this, 200L)
        }
    }

    init {
        legacyErrorOverlay.visibility = View.GONE
        btnDecoder.visibility = View.GONE
        tvTitle.text = streamTitle.ifBlank { activity.getString(R.string.app_name) }
        configureSubtitleViewAppearance(aiSubtitleView)
        configureSubtitleViewAppearance(playerView.subtitleView)

        btnBack.setOnClickListener { onClosePlayer() }
        btnRew.setOnClickListener {
            resetHideTimer()
            engine?.seekSafely(-10_000L)
            updateProgressAndTime()
        }
        btnFfwd.setOnClickListener {
            resetHideTimer()
            engine?.seekSafely(10_000L)
            updateProgressAndTime()
        }
        btnPlayPause.setOnClickListener {
            resetHideTimer()
            val p = attachedPlayer ?: return@setOnClickListener
            runCatching {
                if (p.isPlaying) {
                    p.pause()
                } else {
                    if (p.playbackState == Player.STATE_ENDED) {
                        p.seekTo(0L)
                    }
                    p.play()
                }
            }
            updatePlayPauseIcon()
        }

        timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                isScrubbing = true
                handler.removeCallbacks(hideHudRunnable)
                tvPosition.text = formatTimeMs(position)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                tvPosition.text = formatTimeMs(position)
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                isScrubbing = false
                if (!canceled) {
                    runCatching { attachedPlayer?.seekTo(position) }
                }
                resetHideTimer()
            }
        })

        btnSoundtrack.setOnClickListener {
            resetHideTimer()
            showSoundtrackDialog()
        }
        btnSubtitles.setOnClickListener {
            resetHideTimer()
            showSubtitlesDialog()
        }
        btnAiTranslate.setOnClickListener {
            resetHideTimer()
            showAiLanguageDialog()
        }

        playerView.setOnClickListener {
            if (isHudVisible) hideController() else showController(focusPlayPause = false)
        }
        controllerRoot.setOnClickListener {
            if (isHudVisible) hideController() else showController(focusPlayPause = false)
        }

        handler.post(progressUpdateRunnable)
        showController(focusPlayPause = true)
    }

    private fun configureSubtitleViewAppearance(subView: SubtitleView?) {
        if (subView == null) return
        subView.setStyle(
            CaptionStyleCompat(
                Color.WHITE,
                Color.argb(170, 12, 12, 12),
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                Color.BLACK,
                Typeface.DEFAULT_BOLD
            )
        )
        subView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.08f)
        subView.setApplyEmbeddedStyles(false)
    }

    fun updatePlayerView(newPlayerView: PlayerView) {
        this.playerView = newPlayerView
        configureSubtitleViewAppearance(newPlayerView.subtitleView)
        if (activeAiLanguage != null) {
            newPlayerView.subtitleView?.visibility = View.GONE
            aiSubtitleView.visibility = View.VISIBLE
        }
        newPlayerView.setOnClickListener {
            if (isHudVisible) hideController() else showController(focusPlayPause = false)
        }
    }

    fun attachEngine(newEngine: VodExoPlayerEngine) {
        this.engine = newEngine
        val p = newEngine.player
        this.attachedPlayer = p

        p?.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon()
                if (isPlaying) resetHideTimer() else showController(focusPlayPause = false)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updatePlayPauseIcon()
                updateProgressAndTime()
            }

            override fun onTracksChanged(tracks: Tracks) {
                refreshTrackLabels()
            }
        })

        updatePlayPauseIcon()
        refreshTrackLabels()
        updateProgressAndTime()
    }

    fun isControllerVisible(): Boolean = isHudVisible && hudGroup.visibility == View.VISIBLE

    fun showController(focusPlayPause: Boolean = true) {
        isHudVisible = true
        hudGroup.visibility = View.VISIBLE
        if (focusPlayPause && (!MobileScreenHelper.isPortrait(activity) || MobileScreenHelper.isTelevisionDevice(activity))) {
            btnPlayPause.requestFocus()
        }
        resetHideTimer()
    }

    fun hideController() {
        if (isDialogOpen || isScrubbing) return
        isHudVisible = false
        hudGroup.visibility = View.GONE
        handler.removeCallbacks(hideHudRunnable)
    }

    private fun resetHideTimer() {
        handler.removeCallbacks(hideHudRunnable)
        if (isHudVisible && !isDialogOpen && !isScrubbing && attachedPlayer?.isPlaying == true) {
            handler.postDelayed(hideHudRunnable, HUD_TIMEOUT_MS)
        }
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (isControllerVisible()) {
                    hideController()
                } else {
                    onClosePlayer()
                }
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_SPACE -> {
                    btnPlayPause.performClick()
                    showController(focusPlayPause = true)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    runCatching { attachedPlayer?.play() }
                    showController(focusPlayPause = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    runCatching { attachedPlayer?.pause() }
                    showController(focusPlayPause = true)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    engine?.seekSafely(-10_000L)
                    showController(focusPlayPause = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    engine?.seekSafely(10_000L)
                    showController(focusPlayPause = false)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!isControllerVisible()) {
                        engine?.seekSafely(-10_000L)
                        showController(focusPlayPause = false)
                        return true
                    }
                    resetHideTimer()
                    return false
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!isControllerVisible()) {
                        engine?.seekSafely(10_000L)
                        showController(focusPlayPause = false)
                        return true
                    }
                    resetHideTimer()
                    return false
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MENU -> {
                    if (!isControllerVisible()) {
                        showController(focusPlayPause = true)
                        return true
                    }
                    resetHideTimer()
                    return false
                }
            }
        }
        return false
    }

    /**
     * Shows a clean native Obsidian Gold error dialog with a single Dismiss button
     * without ever crashing or closing PlayerActivity.
     */
    fun showErrorDialog(message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        handler.removeCallbacks(hideHudRunnable)
        isDialogOpen = true
        runCatching { activeErrorDialog?.dismiss() }

        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setTitle(activity.getString(R.string.vod_error_playback))
            .setMessage(message.ifBlank { activity.getString(R.string.vod_error_playback) })
            .setPositiveButton(activity.getString(R.string.vod_dismiss)) { d, _ ->
                d.dismiss()
            }
            .setOnDismissListener {
                isDialogOpen = false
                activeErrorDialog = null
                MobileScreenHelper.applyImmersiveFullscreen(activity.window, activity)
                resetHideTimer()
            }
            .create()

        activeErrorDialog = dialog
        dialog.show()
        dialog.window?.let { win ->
            win.setBackgroundDrawableResource(R.drawable.bg_dialog)
            MobileScreenHelper.applyImmersiveFullscreen(win, activity)
            val dm = activity.resources.displayMetrics
            val targetW = minOf((440 * dm.density).toInt(), (dm.widthPixels * 0.88f).toInt())
            win.setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(
            androidx.core.content.ContextCompat.getColor(activity, R.color.zen_gold)
        )
    }

    fun getCurrentErrorDialog(): AlertDialog? = activeErrorDialog

    private fun updatePlayPauseIcon() {
        val playing = attachedPlayer?.isPlaying == true
        btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun updateProgressAndTime() {
        val p = attachedPlayer ?: return
        val duration = runCatching { p.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L }.getOrDefault(0L)
        val pos = runCatching { p.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val buffered = runCatching { p.bufferedPosition.coerceAtLeast(0L) }.getOrDefault(0L)

        if (!isScrubbing) {
            tvPosition.text = formatTimeMs(pos)
            timeBar.setPosition(pos)
        }
        tvDuration.text = formatTimeMs(duration)
        timeBar.setDuration(duration)
        timeBar.setBufferedPosition(buffered)
    }

    private fun refreshTrackLabels() {
        val currentEngine = engine ?: return
        val audioTracks = currentEngine.getAudioTracks()
        val selectedAudio = audioTracks.firstOrNull { it.isSelected } ?: audioTracks.firstOrNull()
        tvSoundtrackLabel.text = if (selectedAudio != null) {
            val suffix = if (audioTracks.size > 1) " (${audioTracks.size})" else ""
            "${activity.getString(R.string.vod_soundtrack)}: ${selectedAudio.displayTitle}$suffix"
        } else {
            activity.getString(R.string.vod_soundtrack)
        }

        val subTracks = currentEngine.getSubtitleTracks()
        val selectedSub = subTracks.firstOrNull { it.isSelected }
        tvSubtitlesLabel.text = if (selectedSub != null) {
            "${activity.getString(R.string.vod_subtitles)}: ${selectedSub.displayTitle}"
        } else {
            activity.getString(R.string.vod_subtitles)
        }

        updateAiButtonUi()
    }

    private fun showSoundtrackDialog() {
        val currentEngine = engine ?: return
        val tracks = currentEngine.getAudioTracks()
        if (tracks.isEmpty()) {
            Toast.makeText(activity, "No audio tracks detected yet", Toast.LENGTH_SHORT).show()
            return
        }

        val items = tracks.mapIndexed { idx, track ->
            val details = track.subtitle.ifBlank { "Track ${idx + 1}" }
            val compatTag = if (!track.isSupported) " [Unsupported]" else ""
            "${track.displayTitle} ($details$compatTag)"
        }.toTypedArray()

        val selectedIdx = tracks.indexOfFirst { it.isSelected }.coerceAtLeast(0)
        showThemedSelectionDialog(
            title = "Select Soundtrack (${tracks.size})",
            items = items,
            checkedIndex = selectedIdx
        ) { which ->
            val picked = tracks[which]
            currentEngine.selectAudioTrack(picked)
            refreshTrackLabels()
            Toast.makeText(activity, "Audio: ${picked.displayTitle}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSubtitlesDialog() {
        val currentEngine = engine ?: return
        val tracks = currentEngine.getSubtitleTracks()
        val labels = ArrayList<String>(tracks.size + 1)
        labels.add("Off")
        for (t in tracks) {
            labels.add(t.displayTitle + if (t.isBitmapBased) " (Image)" else "")
        }

        val checked = if (activeAiLanguage == null) {
            val selIdx = tracks.indexOfFirst { it.isSelected }
            if (selIdx >= 0) selIdx + 1 else 0
        } else {
            0
        }

        showThemedSelectionDialog(
            title = "Select Subtitles",
            items = labels.toTypedArray(),
            checkedIndex = checked
        ) { which ->
            disableAiSubtitles()
            if (which == 0) {
                currentEngine.selectSubtitleTrack(null)
            } else {
                val track = tracks[which - 1]
                currentEngine.selectSubtitleTrack(track)
            }
            refreshTrackLabels()
        }
    }

    private fun showAiLanguageDialog() {
        val languages = AiSubtitleLanguage.entries
        val options = ArrayList<String>(languages.size + 1)
        languages.forEach { lang ->
            options.add("${lang.displayName} (${lang.shortBadge})")
        }
        if (activeAiLanguage != null) {
            options.add(activity.getString(R.string.vod_ai_turn_off))
        }

        val checkedIdx = activeAiLanguage?.let { languages.indexOf(it) } ?: -1
        showThemedSelectionDialog(
            title = "${activity.getString(R.string.vod_ai_pick_language)}\n${streamTitle.take(48)}",
            items = options.toTypedArray(),
            checkedIndex = checkedIdx
        ) { which ->
            if (which >= languages.size) {
                disableAiSubtitles()
                Toast.makeText(activity, "AI Subtitles turned off", Toast.LENGTH_SHORT).show()
            } else {
                startAiTranslation(languages[which])
            }
        }
    }

    private fun startAiTranslation(language: AiSubtitleLanguage) {
        val currentEngine = engine ?: return
        val apiKey = SettingsManager(activity).getGeminiApiKey()
        if (apiKey.isEmpty()) {
            showErrorDialog(activity.getString(R.string.gemini_missing_key_toast))
            return
        }

        val cached = GeminiSubtitleTranslator.getCachedTranslation(streamUri.toString(), language)
        if (cached != null && cached.isNotEmpty()) {
            applyTranslatedCues(apiKey, language, cached, isLiveStreamFallback = false)
            Toast.makeText(activity, "AI Subtitles: ${language.displayName}", Toast.LENGTH_SHORT).show()
            return
        }

        val subTracks = currentEngine.getSubtitleTracks()
        val bestTextTrack = SubtitleExtractor.selectBestSourceSubtitleTrack(subTracks)

        if (bestTextTrack == null && externalSubtitleUrl.isNullOrBlank() && currentEngine.liveCueBuffer.count() == 0) {
            val onlyBitmap = subTracks.any { it.isBitmapBased }
            val msg = if (onlyBitmap) {
                "Only image-based (PGS/VobSub) subtitles found; text subtitles needed for AI translation"
            } else {
                "No embedded or external text subtitles found on this video"
            }
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
            return
        }

        // Do NOT call selectSubtitleTrack before container/HLS extraction so we never interrupt ExoPlayer buffering!
        aiJob?.cancel()
        liveIncrementalJob?.cancel()
        isTranslating = true
        updateAiButtonUi()

        val okHttp = currentEngine.subtitleHttpClient
        val streamMeta = currentEngine.latestStreamMetadata
        aiJob = lifecycleScope.launch {
            try {
                val result = SubtitleExtractor.extractAllSubtitlesDetailed(
                    context = activity,
                    streamUri = streamUri,
                    headers = currentEngine.sanitizedHeaders.ifEmpty { headers },
                    preferredLanguage = bestTextTrack?.languageCode,
                    externalSubtitleUrl = externalSubtitleUrl,
                    liveBuffer = currentEngine.liveCueBuffer,
                    httpClient = okHttp,
                    streamMetadata = streamMeta
                )

                var rawCues = result.cues
                var usedLive = result.source == ExtractionSource.LIVE_BUFFER

                if (rawCues.isEmpty()) {
                    usedLive = true
                    if (bestTextTrack != null && !bestTextTrack.isSelected) {
                        currentEngine.selectSubtitleTrack(bestTextTrack)
                    }
                    delay(1400L)
                    rawCues = currentEngine.liveCueBuffer.snapshotAll()
                }

                if (rawCues.isEmpty()) {
                    isTranslating = false
                    updateAiButtonUi()
                    Toast.makeText(
                        activity,
                        "No dialogue cues extracted yet. Try again once subtitles appear.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }

                val translated = GeminiSubtitleTranslator.translateAllInOneRequest(
                    apiKey = apiKey,
                    streamKey = streamUri.toString(),
                    movieOrShowTitle = streamTitle,
                    targetLanguage = language,
                    cues = rawCues
                )

                isTranslating = false
                lastLiveCueTranslatedCount = if (usedLive) rawCues.size else 0
                applyTranslatedCues(apiKey, language, translated, isLiveStreamFallback = usedLive)
                Toast.makeText(
                    activity,
                    "AI ${language.displayName} subtitles ready (${translated.size} lines)",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                isTranslating = false
                updateAiButtonUi()
                Toast.makeText(
                    activity,
                    "AI translation failed: ${e.message ?: "Error"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun applyTranslatedCues(
        apiKey: String,
        language: AiSubtitleLanguage,
        translated: List<TimedSubtitleCue>,
        isLiveStreamFallback: Boolean
    ) {
        activeAiLanguage = language
        activeAiCues = translated.sortedBy { it.startUs }
        playerView.subtitleView?.visibility = View.GONE
        aiSubtitleView.visibility = View.VISIBLE
        updateAiButtonUi()
        updateAiSubtitleCueForCurrentPos()

        if (isLiveStreamFallback) {
            startLiveIncrementalTranslationLoop(apiKey, language)
        }
    }

    private fun startLiveIncrementalTranslationLoop(apiKey: String, language: AiSubtitleLanguage) {
        liveIncrementalJob?.cancel()
        val currentEngine = engine ?: return
        liveIncrementalJob = lifecycleScope.launch {
            while (isActive && activeAiLanguage == language) {
                delay(4000L)
                val latestSnapshot = currentEngine.liveCueBuffer.snapshotAll()
                if (latestSnapshot.size > lastLiveCueTranslatedCount + 3) {
                    val newSlice = latestSnapshot.drop(lastLiveCueTranslatedCount)
                    val reindexedSlice = SubtitleExtractor.reindexCues(newSlice)
                    val translatedSlice = runCatching {
                        GeminiSubtitleTranslator.translateAllInOneRequest(
                            apiKey = apiKey,
                            streamKey = "${streamUri}_chunk_${lastLiveCueTranslatedCount}",
                            movieOrShowTitle = streamTitle,
                            targetLanguage = language,
                            cues = reindexedSlice
                        )
                    }.getOrNull()
                    if (translatedSlice != null && activeAiLanguage == language) {
                        lastLiveCueTranslatedCount = latestSnapshot.size
                        activeAiCues = (activeAiCues + translatedSlice).sortedBy { it.startUs }
                    }
                }
            }
        }
    }

    private fun disableAiSubtitles() {
        aiJob?.cancel()
        liveIncrementalJob?.cancel()
        isTranslating = false
        activeAiLanguage = null
        activeAiCues = emptyList()
        aiSubtitleView.setCues(emptyList())
        aiSubtitleView.visibility = View.GONE
        playerView.subtitleView?.visibility = View.VISIBLE
        updateAiButtonUi()
    }

    private fun updateAiSubtitleCueForCurrentPos() {
        val lang = activeAiLanguage
        val cues = activeAiCues
        val p = attachedPlayer
        if (lang == null || cues.isEmpty() || p == null) return

        val posUs = runCatching { p.currentPosition.coerceAtLeast(0L) * 1000L }.getOrDefault(0L)
        val activeTexts = findCuesAtTime(cues, posUs)
        if (activeTexts.isEmpty()) {
            aiSubtitleView.setCues(emptyList())
        } else {
            aiSubtitleView.setCues(
                activeTexts.map { text -> Cue.Builder().setText(text).build() }
            )
        }
    }

    private fun findCuesAtTime(cues: List<TimedSubtitleCue>, posUs: Long): List<String> {
        var lo = 0
        var hi = cues.lastIndex
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startUs <= posUs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate < 0) return emptyList()

        val matched = ArrayList<String>(2)
        var idx = candidate
        while (idx >= 0 && candidate - idx <= 6) {
            val c = cues[idx]
            if (posUs in c.startUs..c.endUs) {
                matched.add(0, c.text)
            }
            idx--
        }
        return matched
    }

    private fun updateAiButtonUi() {
        val lang = activeAiLanguage
        pbAiTranslate.visibility = if (isTranslating) View.VISIBLE else View.GONE
        btnAiTranslate.isSelected = lang != null
        tvAiTranslateLabel.text = when {
            isTranslating -> activity.getString(R.string.vod_ai_translating)
            lang != null -> "AI: ${lang.displayName}"
            else -> activity.getString(R.string.vod_ai_translate)
        }
    }

    private fun showThemedSelectionDialog(
        title: String,
        items: Array<String>,
        checkedIndex: Int,
        onSelected: (Int) -> Unit
    ) {
        isDialogOpen = true
        handler.removeCallbacks(hideHudRunnable)

        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setTitle(title)
            .setSingleChoiceItems(items, checkedIndex) { d, which ->
                d.dismiss()
                onSelected(which)
            }
            .setNegativeButton("Close") { d, _ -> d.dismiss() }
            .setOnDismissListener {
                isDialogOpen = false
                MobileScreenHelper.applyImmersiveFullscreen(activity.window, activity)
                resetHideTimer()
            }
            .create()

        dialog.show()
        dialog.window?.let { win ->
            win.setBackgroundDrawableResource(R.drawable.bg_dialog)
            MobileScreenHelper.applyImmersiveFullscreen(win, activity)
            val dm = activity.resources.displayMetrics
            val targetW = minOf((440 * dm.density).toInt(), (dm.widthPixels * 0.88f).toInt())
            win.setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(
            androidx.core.content.ContextCompat.getColor(activity, R.color.zen_text_secondary)
        )
    }

    private fun formatTimeMs(timeMs: Long): String {
        val totalSeconds = (timeMs.coerceAtLeast(0L) + 500L) / 1000L
        val seconds = totalSeconds % 60
        val minutes = (totalSeconds / 60) % 60
        val hours = totalSeconds / 3600
        formatBuilder.setLength(0)
        return if (hours > 0) {
            formatter.format("%d:%02d:%02d", hours, minutes, seconds).toString()
        } else {
            formatter.format("%02d:%02d", minutes, seconds).toString()
        }
    }

    fun release() {
        aiJob?.cancel()
        liveIncrementalJob?.cancel()
        runCatching { activeErrorDialog?.dismiss() }
        activeErrorDialog = null
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        private const val HUD_TIMEOUT_MS = 4500L
    }
}
