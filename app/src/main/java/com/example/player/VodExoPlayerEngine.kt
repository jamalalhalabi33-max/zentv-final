package com.example.player

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.example.ai.LiveCueCaptureBuffer
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Raw, unmodified ExoPlayer engine dedicated exclusively to Movies & Shows (VOD).
 * Keeps all ExoPlayer default buffering, extraction, track selection, and MediaCodec
 * behavior intact, adding only universal 8-bit SDR color format compatibility and safe
 * non-crashing error callbacks. Live TV continues using ZeroStreamEngine untouched.
 */
@OptIn(UnstableApi::class)
class VodExoPlayerEngine(
    private val context: Context,
    extraHeaders: Map<String, String> = emptyMap(),
    val liveCueBuffer: LiveCueCaptureBuffer = LiveCueCaptureBuffer(),
    private val onPlaybackError: ((String) -> Unit)? = null
) {
    private val tag = "VodExoPlayerEngine"
    private val handler = Handler(Looper.getMainLooper())

    var player: ExoPlayer? = null
        private set

    val sanitizedHeaders: Map<String, String> = sanitizeHeaders(extraHeaders)

    val subtitleHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun initPlayer(): ExoPlayer {
        val cleanHeaders = sanitizedHeaders
        val userAgent = cleanHeaders["User-Agent"]
            ?: cleanHeaders["user-agent"]
            ?: "ZenTV/1.0 (Linux; Android)"

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)

        if (cleanHeaders.isNotEmpty()) {
            httpDataSourceFactory.setDefaultRequestProperties(cleanHeaders)
        }

        val dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val trackSelector = DefaultTrackSelector(context)
        val renderersFactory = Universal8BitRenderersFactory(context).apply {
            setEnableDecoderFallback(true)
        }

        val exo = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                val p = player ?: return
                val posMs = p.currentPosition.coerceAtLeast(0L)
                if (cueGroup.cues.isEmpty()) return
                val text = cueGroup.cues
                    .mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                    .trim()
                if (text.isNotEmpty()) {
                    liveCueBuffer.onSimpleCue(posMs * 1000L, text)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(tag, "VOD PlaybackException (${error.errorCodeName}): ${error.message}", error)
                val friendly = buildFriendlyErrorMessage(error)
                handler.post {
                    onPlaybackError?.invoke(friendly)
                }
            }
        })

        player = exo
        return exo
    }

    fun buildMediaItem(uri: Uri): MediaItem {
        val uriStr = uri.toString().lowercase(Locale.US)
        val builder = MediaItem.Builder().setUri(uri)
        when {
            uriStr.endsWith(".m3u8") ||
                uriStr.contains(".m3u8?") ||
                uriStr.contains("/hls/") ||
                uriStr.contains("extension=m3u8") ||
                uriStr.contains("output=m3u8") ||
                uriStr.contains("type=m3u8") -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            uriStr.endsWith(".mpd") ||
                uriStr.contains(".mpd?") ||
                uriStr.contains("/dash/") ||
                uriStr.contains("extension=mpd") ||
                uriStr.contains("output=mpd") -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            uriStr.startsWith("rtsp://") -> builder.setMimeType(MimeTypes.APPLICATION_RTSP)
        }
        return builder.build()
    }

    fun playStream(mediaItem: MediaItem, startPositionMs: Long = 0L) {
        val exo = player ?: return
        try {
            if (startPositionMs > 0L) {
                exo.setMediaItem(mediaItem, startPositionMs)
            } else {
                exo.setMediaItem(mediaItem)
            }
            exo.prepare()
            exo.playWhenReady = true
        } catch (t: Throwable) {
            Log.e(tag, "VOD playStream caught safely: ${t.message}", t)
            onPlaybackError?.invoke(t.localizedMessage ?: "Unable to start playback.")
        }
    }

    fun canSafelySeek(): Boolean {
        val exo = player ?: return false
        return runCatching {
            exo.isCurrentMediaItemSeekable && !exo.isCurrentMediaItemLive
        }.getOrDefault(false)
    }

    fun seekSafely(deltaMs: Long) {
        val exo = player ?: return
        runCatching {
            if (!exo.isCurrentMediaItemSeekable || exo.isCurrentMediaItemLive) return
            val duration = exo.duration
            val current = exo.currentPosition.coerceAtLeast(0L)
            val maxTarget = if (duration > 1000L) duration - 1000L else duration.coerceAtLeast(0L)
            val target = (current + deltaMs).coerceIn(0L, maxTarget)
            exo.seekTo(target)
        }
    }

    fun getAudioTracks(): List<VodAudioTrack> {
        val exo = player ?: return emptyList()
        val result = ArrayList<VodAudioTrack>()
        var trackCounter = 0
        runCatching {
            exo.currentTracks.groups.forEachIndexed { groupIdx, group ->
                if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    trackCounter++
                    val langName = resolveLanguageName(fmt.language)
                    val label = fmt.label?.trim().orEmpty()
                    val title = when {
                        langName != null && label.isNotBlank() && !label.equals(langName, ignoreCase = true) ->
                            "$langName — $label"
                        langName != null -> langName
                        label.isNotBlank() -> label
                        else -> "Audio Track $trackCounter"
                    }
                    val codecTag = formatCodecShortName(fmt.sampleMimeType, fmt.codecs)
                    val channelTag = formatChannels(fmt.channelCount)
                    val bitrateTag = if (fmt.bitrate > 0) "${fmt.bitrate / 1000} kbps" else ""
                    val subtitle = listOf(codecTag, channelTag, bitrateTag)
                        .filter { it.isNotBlank() }
                        .joinToString(" • ")

                    result.add(
                        VodAudioTrack(
                            groupIndex = groupIdx,
                            trackIndex = i,
                            group = group,
                            format = fmt,
                            displayTitle = title,
                            subtitle = subtitle,
                            isSelected = group.isTrackSelected(i),
                            isSupported = group.isTrackSupported(i)
                        )
                    )
                }
            }
        }
        return result
    }

    fun selectAudioTrack(track: VodAudioTrack) {
        val exo = player ?: return
        runCatching {
            val params = exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .addOverride(TrackSelectionOverride(track.group.mediaTrackGroup, track.trackIndex))
                .build()
            exo.trackSelectionParameters = params
        }
    }

    fun getSubtitleTracks(): List<VodSubtitleTrack> {
        val exo = player ?: return emptyList()
        val result = ArrayList<VodSubtitleTrack>()
        var counter = 0
        runCatching {
            exo.currentTracks.groups.forEachIndexed { groupIdx, group ->
                if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    counter++
                    val langName = resolveLanguageName(fmt.language)
                    val label = fmt.label?.trim().orEmpty()
                    val title = when {
                        langName != null && label.isNotBlank() && !label.equals(langName, ignoreCase = true) ->
                            "$langName ($label)"
                        langName != null -> langName
                        label.isNotBlank() -> label
                        else -> "Subtitle $counter"
                    }
                    val mime = fmt.sampleMimeType
                    val isBitmap = mime == MimeTypes.APPLICATION_PGS ||
                        mime == MimeTypes.APPLICATION_VOBSUB ||
                        mime == MimeTypes.APPLICATION_DVBSUBS
                    result.add(
                        VodSubtitleTrack(
                            groupIndex = groupIdx,
                            trackIndex = i,
                            group = group,
                            format = fmt,
                            displayTitle = title,
                            languageCode = fmt.language,
                            isSelected = group.isTrackSelected(i),
                            isBitmapBased = isBitmap
                        )
                    )
                }
            }
        }
        return result
    }

    fun selectSubtitleTrack(track: VodSubtitleTrack?) {
        val exo = player ?: return
        runCatching {
            val builder = exo.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            if (track == null) {
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                builder.addOverride(TrackSelectionOverride(track.group.mediaTrackGroup, track.trackIndex))
            }
            exo.trackSelectionParameters = builder.build()
        }
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.release() }
        player = null
    }

    /**
     * Stock DefaultRenderersFactory with ONLY universal 8-bit SDR color format hints applied safely.
     */
    private class Universal8BitRenderersFactory(
        context: Context
    ) : DefaultRenderersFactory(context) {
        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>
        ) {
            val renderer = object : MediaCodecVideoRenderer(
                context,
                codecAdapterFactory,
                mediaCodecSelector,
                allowedVideoJoiningTimeMs,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
            ) {
                override fun getMediaFormat(
                    format: Format,
                    codecMimeType: String,
                    codecMaxValues: CodecMaxValues,
                    codecOperatingRate: Float,
                    deviceNeedsNoPostProcessWorkaround: Boolean,
                    tunnelingAudioSessionId: Int
                ): MediaFormat {
                    val mf = super.getMediaFormat(
                        format,
                        codecMimeType,
                        codecMaxValues,
                        codecOperatingRate,
                        deviceNeedsNoPostProcessWorkaround,
                        tunnelingAudioSessionId
                    )
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            mf.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                            mf.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            if (mf.containsKey(MediaFormat.KEY_HDR_STATIC_INFO)) {
                                mf.removeKey(MediaFormat.KEY_HDR_STATIC_INFO)
                            }
                            if (mf.containsKey("hdr10-plus-info")) {
                                mf.removeKey("hdr10-plus-info")
                            }
                        }
                    }
                    return mf
                }
            }
            out.add(renderer)
        }
    }

    companion object {
        fun buildFriendlyErrorMessage(error: PlaybackException): String {
            val causeMsg = error.cause?.message?.trim().orEmpty()
            val topMsg = error.message?.trim().orEmpty()
            return when {
                causeMsg.isNotEmpty() -> causeMsg
                topMsg.isNotEmpty() -> topMsg
                else -> error.errorCodeName
            }
        }

        private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> {
            val result = LinkedHashMap<String, String>(headers.size)
            for ((k, v) in headers) {
                val key = k.trim()
                val value = v.trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    val keyValid = key.all { it.code in 33..126 && it != ':' }
                    val valValid = value.all { it.code in 32..126 }
                    if (keyValid && valValid) {
                        result[key] = value
                    }
                }
            }
            return result
        }

        private fun resolveLanguageName(langCode: String?): String? {
            val clean = langCode?.trim()?.lowercase(Locale.US)
            if (clean.isNullOrEmpty() || clean == "und" || clean == "unknown") return null
            val display = Locale.forLanguageTag(clean).getDisplayLanguage(Locale.ENGLISH)
            return display.takeIf { it.isNotBlank() && !it.equals(clean, ignoreCase = true) }
                ?.replaceFirstChar { it.uppercase() }
                ?: clean.uppercase(Locale.US)
        }

        private fun formatCodecShortName(mime: String?, codecs: String?): String {
            return when (mime?.lowercase(Locale.US)) {
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_AC3 -> "Dolby AC3"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby E-AC3"
                MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_OPUS -> "Opus"
                MimeTypes.AUDIO_VORBIS -> "Vorbis"
                MimeTypes.AUDIO_MPEG -> "MP3"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                MimeTypes.AUDIO_RAW -> "PCM"
                else -> codecs?.uppercase(Locale.US) ?: mime?.substringAfter('/')?.uppercase(Locale.US).orEmpty()
            }
        }

        private fun formatChannels(channelCount: Int): String {
            return when (channelCount) {
                1 -> "Mono"
                2 -> "Stereo"
                6 -> "5.1"
                8 -> "7.1"
                in 3..16 -> "${channelCount}ch"
                else -> ""
            }
        }
    }
}
