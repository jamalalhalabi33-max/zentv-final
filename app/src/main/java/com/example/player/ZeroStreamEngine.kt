package com.example.player

import android.app.ActivityManager
import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.example.ai.LiveCueCaptureBuffer
import com.example.settings.PlayerSettings
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
data class VodAudioTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val group: Tracks.Group,
    val format: Format,
    val displayTitle: String,
    val subtitle: String,
    val isSelected: Boolean,
    val isSupported: Boolean
)

@OptIn(UnstableApi::class)
data class VodSubtitleTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val group: Tracks.Group,
    val format: Format,
    val displayTitle: String,
    val languageCode: String?,
    val isSelected: Boolean,
    val isBitmapBased: Boolean
)

data class DecoderRecoveryRequest(
    val resumePosMs: Long,
    val forceSoftwareVideo: Boolean,
    val forceSoftwareAudio: Boolean,
    val forceStereoPcm: Boolean,
    val useTextureView: Boolean,
    val preferUniversal8Bit: Boolean,
    val reason: String
)

@OptIn(UnstableApi::class)
class ZeroStreamEngine(
    private val context: Context,
    private val settings: PlayerSettings,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val isVodContent: Boolean = false,
    val forceSoftwareVideo: Boolean = false,
    val forceSoftwareAudio: Boolean = false,
    val forceStereoPcm: Boolean = false,
    val preferUniversal8Bit: Boolean = false,
    private val recoveryTier: Int = 0,
    val liveCueBuffer: LiveCueCaptureBuffer = LiveCueCaptureBuffer(),
    private val onEngineRecoveryNeeded: ((DecoderRecoveryRequest) -> Unit)? = null,
    private val onVodFatalError: ((String) -> Unit)? = null
) {
    private val tag = "ZeroStreamEngine"
    private val handler = Handler(Looper.getMainLooper())

    var player: ExoPlayer? = null
        private set

    var httpClient: OkHttpClient? = null
        private set

    var sanitizedHeaders: Map<String, String> = emptyMap()
        private set

    private lateinit var mediaSourceFactory: DefaultMediaSourceFactory
    private var currentMediaItem: MediaItem? = null
    private var currentStreamUri: Uri? = null
    private var detectedContainerMimeType: String? = null

    private var activeVideoDecoderName: String? = null
    private var activeAudioDecoderName: String? = null

    private var lastObservedPositionMs: Long = -1L
    private var positionStallCount = 0
    private var isWatchdogActive = false

    private var lastWatchdogRefreshTs = 0L
    private var consecutiveErrorCount = 0
    private var lastErrorTimestamp = 0L
    private var lastStaticResumePosMs: Long = 0L
    private var recoveryTriggered = false
    private val silentAudioProcessor = SilentAudioDetectorProcessor()
    private var silentAudioWatchdog: SilentAudioWatchdog? = null

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            checkStreamHealth()
            if (isWatchdogActive) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    fun initPlayer(): ExoPlayer {
        val cleanHeaders = sanitizeHeaders(extraHeaders)
        sanitizedHeaders = cleanHeaders

        val sessionCookieJar = object : CookieJar {
            private val cookieStore = ConcurrentHashMap<String, List<Cookie>>()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                if (cookies.isNotEmpty()) {
                    cookieStore[url.host] = cookies
                }
            }
            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                return cookieStore[url.host] ?: emptyList()
            }
        }

        val okHttp = OkHttpClient.Builder()
            .dns(FastDns)
            .cookieJar(sessionCookieJar)
            .connectTimeout(4000, TimeUnit.MILLISECONDS)
            .readTimeout(12000, TimeUnit.MILLISECONDS)
            .writeTimeout(4000, TimeUnit.MILLISECONDS)
            .connectionPool(ConnectionPool(8, 45, TimeUnit.SECONDS))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .build()
        httpClient = okHttp

        val userAgent = cleanHeaders["User-Agent"]
            ?: cleanHeaders["user-agent"]
            ?: "ZeroStream/2.2 (Linux; Android; ExoPlayer/1.5.1)"

        val httpDataSourceFactory = OkHttpDataSource.Factory(okHttp)
            .setUserAgent(userAgent)

        if (cleanHeaders.isNotEmpty()) {
            httpDataSourceFactory.setDefaultRequestProperties(cleanHeaders)
        }

        val upstreamDataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)

        val extractorsFactory = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setTsExtractorTimestampSearchBytes(600 * 188)
            .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
            .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)

        val capturingSubFactory = CapturingSubtitleParserFactory(
            delegate = DefaultSubtitleParserFactory(),
            buffer = liveCueBuffer
        )

        mediaSourceFactory = DefaultMediaSourceFactory(upstreamDataSourceFactory, extractorsFactory)
            .setSubtitleParserFactory(capturingSubFactory)

        val isLowRam = isLowRamDevice()
        val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val constrainedHeap = isLowRam || maxHeapMb <= 256L
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (constrainedHeap) 6_000 else 10_000,
                if (constrainedHeap) 14_000 else 24_000,
                if (isVodContent) 250 else 60,
                if (isVodContent) 500 else 250
            )
            .setTargetBufferBytes(if (constrainedHeap) 16 * 1024 * 1024 else 32 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(if (constrainedHeap) 5_000 else 10_000, true)
            .build()

        val trackSelector = DefaultTrackSelector(context).apply {
            val builder = buildUponParameters()
                .setTunnelingEnabled(false)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowVideoNonSeamlessAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedSampleRateAdaptiveness(true)
                .setAllowAudioMixedChannelCountAdaptiveness(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setExceedVideoConstraintsIfNecessary(true)
                .setExceedAudioConstraintsIfNecessary(true)
            if (forceStereoPcm) {
                builder.setMaxAudioChannelCount(2)
            }
            parameters = builder.build()
        }

        val renderersFactory = UniversalRenderersFactory(
            context = context,
            preferUniversal8Bit = preferUniversal8Bit || forceSoftwareVideo,
            silentAudioProcessor = silentAudioProcessor
        ).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            setAllowedVideoJoiningTimeMs(5000L)
            setEnableDecoderFallback(true)
            setMediaCodecSelector(buildCodecSelector())
        }

        val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(12_000_000L)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setBandwidthMeter(bandwidthMeter)
            .setAudioAttributes(audioAttributes, false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setPauseAtEndOfMediaItems(false)
            .setUsePlatformDiagnostics(false)
            .setVideoChangeFrameRateStrategy(
                if (settings.autoFrameRate && !preferUniversal8Bit) {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                } else {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                }
            )
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()

        silentAudioWatchdog = SilentAudioWatchdog(
            player = exo,
            handler = handler,
            processor = silentAudioProcessor,
            forceSoftwareAudio = forceSoftwareAudio || !settings.hardwareAudioDecoding,
            isSoftwareCodec = { isSoftwareCodecName(it) },
            activeAudioCodecProvider = { activeAudioDecoderName },
            onFallbackRequired = { reason ->
                triggerAudioSoftwareFallback(exo, reason)
            }
        ).also { it.start() }

        setupPlayerListeners(exo)
        player = exo
        return exo
    }

    private fun triggerAudioSoftwareFallback(exo: ExoPlayer, reason: String) {
        if (recoveryTriggered || forceSoftwareAudio || recoveryTier >= MAX_RECOVERY_TIERS) return
        val callback = onEngineRecoveryNeeded ?: return
        recoveryTriggered = true
        activeAudioDecoderName?.takeIf { it.isNotBlank() }?.let {
            sessionBlacklistedCodecs.add(it)
            Log.w(tag, "Blacklisted silent/failing audio codec: $it")
        }
        val resumeAt = if (isVodContent || isStaticLongVod(exo)) {
            runCatching { exo.currentPosition.takeIf { it > 0L } ?: lastStaticResumePosMs }
                .getOrDefault(lastStaticResumePosMs)
                .coerceAtLeast(0L)
        } else {
            0L
        }
        Log.w(tag, "Triggering software audio fallback ($reason)")
        callback.invoke(
            DecoderRecoveryRequest(
                resumePosMs = resumeAt,
                forceSoftwareVideo = forceSoftwareVideo,
                forceSoftwareAudio = true,
                forceStereoPcm = true,
                useTextureView = false,
                preferUniversal8Bit = preferUniversal8Bit,
                reason = reason
            )
        )
    }

    private fun isLowRamDevice(): Boolean {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            am.isLowRamDevice || (memInfo.totalMem / (1024 * 1024)) <= 1500
        } catch (_: Exception) {
            false
        }
    }

    fun buildCodecSelector(): MediaCodecSelector {
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            selectDecodersForMime(
                mimeType = mimeType,
                requiresSecureDecoder = requiresSecureDecoder,
                requiresTunnelingDecoder = requiresTunnelingDecoder
            )
        }
    }

    internal fun selectDecodersForMime(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
        provider: ((String, Boolean, Boolean) -> List<MediaCodecInfo>)? = null
    ): List<MediaCodecInfo> {
        val tunneling = if (settings.amlogicFix || isVodContent) false else requiresTunnelingDecoder
        val rawInfos = try {
            provider?.invoke(mimeType, requiresSecureDecoder, tunneling)
                ?: MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, tunneling)
        } catch (_: Exception) {
            emptyList()
        }

        return rankDecoderInfos(
            rawInfos = rawInfos,
            mimeType = mimeType,
            useSoftwareVideoFirst = forceSoftwareVideo || !settings.hardwareVideoDecoding,
            useSoftwareAudioFirst = forceSoftwareAudio || !settings.hardwareAudioDecoding,
            amlogicFix = settings.amlogicFix,
            blacklistedCodecs = sessionBlacklistedCodecs
        )
    }

    fun buildMediaItem(uri: Uri): MediaItem {
        currentStreamUri = uri
        detectedContainerMimeType = null
        uri.host?.let { FastDns.prewarm(it) }

        val uriStr = uri.toString().lowercase(Locale.US)
        val builder = MediaItem.Builder().setUri(uri)

        when {
            uriStr.endsWith(".m3u8") ||
                uriStr.contains(".m3u8?") ||
                uriStr.contains("/hls/") ||
                uriStr.contains("extension=m3u8") ||
                uriStr.contains("output=m3u8") ||
                uriStr.contains("type=m3u8") -> {
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            uriStr.endsWith(".mpd") ||
                uriStr.contains(".mpd?") ||
                uriStr.contains("/dash/") ||
                uriStr.contains("extension=mpd") ||
                uriStr.contains("output=mpd") -> {
                builder.setMimeType(MimeTypes.APPLICATION_MPD)
            }
            uriStr.startsWith("rtsp://") -> {
                builder.setMimeType(MimeTypes.APPLICATION_RTSP)
            }
        }

        return builder.build()
    }

    private fun isLocalUri(): Boolean {
        val scheme = currentStreamUri?.scheme?.lowercase(Locale.US)
        return scheme == "file" || scheme == "content"
    }

    private fun isStaticLongVod(exo: ExoPlayer): Boolean {
        if (isVodContent || isLocalUri()) return true
        val duration = exo.duration
        return duration != C.TIME_UNSET && duration > 180_000L && !exo.isCurrentMediaItemLive
    }

    fun canSafelySeek(): Boolean {
        val exo = player ?: return false
        return exo.isCurrentMediaItemSeekable &&
            !exo.isCurrentMediaItemLive &&
            isStaticLongVod(exo)
    }

    fun seekSafely(deltaMs: Long) {
        val exo = player ?: return
        if (!canSafelySeek()) return

        val duration = exo.duration
        val current = exo.currentPosition.coerceAtLeast(0L)
        val maxTarget = if (duration > 1000L) duration - 1000L else duration.coerceAtLeast(0L)
        val target = (current + deltaMs).coerceIn(0L, maxTarget)
        exo.seekTo(target)
    }

    fun getAudioTracks(): List<VodAudioTrack> {
        val exo = player ?: return emptyList()
        val result = ArrayList<VodAudioTrack>()
        var trackCounter = 0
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
        return result
    }

    fun selectAudioTrack(track: VodAudioTrack) {
        val exo = player ?: return
        val params = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(track.group.mediaTrackGroup, track.trackIndex))
            .build()
        exo.trackSelectionParameters = params
    }

    fun getSubtitleTracks(): List<VodSubtitleTrack> {
        val exo = player ?: return emptyList()
        val result = ArrayList<VodSubtitleTrack>()
        var counter = 0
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
        return result
    }

    fun selectSubtitleTrack(track: VodSubtitleTrack?) {
        val exo = player ?: return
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

    private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> {
        val result = mutableMapOf<String, String>()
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

    private fun setupPlayerListeners(exo: ExoPlayer) {
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                activeVideoDecoderName = decoderName
                Log.d(tag, "Video decoder initialized: $decoderName")
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                activeAudioDecoderName = decoderName
                Log.d(tag, "Audio decoder initialized: $decoderName")
            }

            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                silentAudioWatchdog?.onVideoFrameRendered()
            }

            override fun onAudioSinkError(
                eventTime: AnalyticsListener.EventTime,
                audioSinkError: Exception
            ) {
                Log.w(tag, "AudioSink error observed: ${audioSinkError.message}", audioSinkError)
                silentAudioWatchdog?.onAudioSinkError()
            }

            override fun onAudioCodecError(
                eventTime: AnalyticsListener.EventTime,
                audioCodecError: Exception
            ) {
                Log.w(tag, "AudioCodec error observed: ${audioCodecError.message}", audioCodecError)
                silentAudioWatchdog?.onAudioSinkError()
            }
        })

        exo.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (detectedContainerMimeType == null) {
                    for (group in tracks.groups) {
                        for (i in 0 until group.length) {
                            val fmt: Format = group.getTrackFormat(i)
                            if (!fmt.containerMimeType.isNullOrBlank()) {
                                detectedContainerMimeType = fmt.containerMimeType
                                break
                            }
                        }
                        if (detectedContainerMimeType != null) break
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_ENDED -> {
                        if (isStaticLongVod(exo)) {
                            Log.d(tag, "VOD reached natural end.")
                        } else if (settings.zeroRefreshEngine) {
                            consecutiveErrorCount = 0
                            triggerZeroMsRefresh(forceImmediate = true)
                        }
                    }
                    Player.STATE_READY -> {
                        lastObservedPositionMs = exo.currentPosition
                        positionStallCount = 0
                        consecutiveErrorCount = 0
                        if (!isVodContent && !exo.playWhenReady) {
                            exo.playWhenReady = true
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        if (isStaticLongVod(exo) && exo.currentPosition > 0) {
                            lastStaticResumePosMs = exo.currentPosition
                        }
                    }
                    Player.STATE_IDLE -> {}
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!isVodContent && !playWhenReady) {
                    exo.playWhenReady = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(tag, "Player error (${error.errorCodeName}): ${error.message}", error)

                if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                ) {
                    FastDns.invalidate(currentStreamUri?.host)
                }

                if (isVodContent || isStaticLongVod(exo)) {
                    handleVodPlaybackError(exo, error)
                    return
                }

                val isLiveAudioFailure = error.errorCode in 5000..5999 ||
                    (error.cause?.message?.contains("audio", ignoreCase = true) == true)
                if (isLiveAudioFailure && !forceSoftwareAudio && !recoveryTriggered &&
                    recoveryTier < MAX_RECOVERY_TIERS && onEngineRecoveryNeeded != null
                ) {
                    triggerAudioSoftwareFallback(exo, "Live audio error ${error.errorCodeName}")
                    return
                }

                if (settings.zeroRefreshEngine) {
                    val now = System.currentTimeMillis()
                    if (now - lastErrorTimestamp < 1500L) {
                        consecutiveErrorCount++
                    } else {
                        consecutiveErrorCount = 1
                    }
                    lastErrorTimestamp = now

                    val delayMs = if (consecutiveErrorCount > 5) 450L else 60L
                    handler.postDelayed({
                        if (player == exo) {
                            triggerZeroMsRefresh(forceImmediate = true)
                        }
                    }, delayMs)
                }
            }
        })
    }

    private fun handleVodPlaybackError(exo: ExoPlayer, error: PlaybackException) {
        val resumeAt = (exo.currentPosition.takeIf { it > 0 } ?: lastStaticResumePosMs).coerceAtLeast(0L)

        // Extract and blacklist failing codec (e.g. c2.mtk.hevc.decoder on 10-bit HEVC MKVs)
        extractFailedCodecName(error, activeVideoDecoderName, activeAudioDecoderName)?.let { codec ->
            sessionBlacklistedCodecs.add(codec)
            Log.w(tag, "Blacklisted failing codec for universal compatibility: $codec")
        }

        val isDecoderOrAudioFailure = isCodecOrRenderFailure(error)
        if (isDecoderOrAudioFailure && !recoveryTriggered && recoveryTier < MAX_RECOVERY_TIERS) {
            val isAudioError = error.errorCode in 5000..5999 ||
                (error.cause?.message?.contains("audio", ignoreCase = true) == true)

            val nextSoftwareVideo = forceSoftwareVideo || !isAudioError || recoveryTier >= 1
            val nextSoftwareAudio = forceSoftwareAudio || isAudioError || recoveryTier >= 1
            val nextStereoPcm = forceStereoPcm || isAudioError || recoveryTier >= 1
            val nextTextureView = recoveryTier >= 1
            val nextRequest = DecoderRecoveryRequest(
                resumePosMs = resumeAt,
                forceSoftwareVideo = nextSoftwareVideo,
                forceSoftwareAudio = nextSoftwareAudio,
                forceStereoPcm = nextStereoPcm,
                useTextureView = nextTextureView,
                preferUniversal8Bit = true,
                reason = error.errorCodeName
            )

            if (onEngineRecoveryNeeded != null) {
                recoveryTriggered = true
                handler.post {
                    onEngineRecoveryNeeded.invoke(nextRequest)
                }
                return
            }
        }

        consecutiveErrorCount++
        val isTransientIo = error.errorCode in 2000..2999
        val item = currentMediaItem
        if (item != null && isTransientIo && consecutiveErrorCount <= 2) {
            handler.postDelayed({
                if (player == exo) {
                    try {
                        exo.setMediaItem(item, resumeAt)
                        exo.prepare()
                        exo.playWhenReady = true
                    } catch (e: Throwable) {
                        Log.e(tag, "VOD IO recovery failed: ${e.message}")
                        onVodFatalError?.invoke(error.errorCodeName)
                    }
                }
            }, 600L)
        } else {
            onVodFatalError?.invoke(error.localizedMessage ?: error.errorCodeName)
        }
    }

    fun playStream(mediaItem: MediaItem, startPositionMs: Long = 0L) {
        currentMediaItem = mediaItem
        lastStaticResumePosMs = startPositionMs.coerceAtLeast(0L)
        consecutiveErrorCount = 0
        recoveryTriggered = false
        player?.let { exo ->
            val mediaSource = mediaSourceFactory.createMediaSource(mediaItem)
            if (startPositionMs > 0L) {
                exo.setMediaSource(mediaSource, startPositionMs)
            } else {
                exo.setMediaSource(mediaSource, true)
            }
            exo.prepare()
            exo.playWhenReady = true
            if (!isVodContent) {
                startWatchdog()
            }
        }
    }

    fun triggerZeroMsRefresh(forceImmediate: Boolean = false) {
        val exo = player ?: return
        val item = currentMediaItem ?: return

        if (!forceImmediate) {
            val now = System.currentTimeMillis()
            if (now - lastWatchdogRefreshTs < 2000L) {
                return
            }
            lastWatchdogRefreshTs = now
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            executeSeamlessRefresh(exo, item)
        } else {
            handler.post { executeSeamlessRefresh(exo, item) }
        }
    }

    private fun executeSeamlessRefresh(exo: ExoPlayer, item: MediaItem) {
        try {
            if (player == null || player != exo) return
            val effectiveItem = if (item.localConfiguration?.mimeType == null && !detectedContainerMimeType.isNullOrBlank()) {
                item.buildUpon().setMimeType(detectedContainerMimeType).build()
            } else {
                item
            }

            exo.setMediaSource(mediaSourceFactory.createMediaSource(effectiveItem), true)
            exo.prepare()
            exo.playWhenReady = true
        } catch (e: Exception) {
            Log.e(tag, "Error during 0ms refresh: ${e.message}")
        }
    }

    private fun startWatchdog() {
        if (!settings.zeroRefreshEngine) return
        isWatchdogActive = true
        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, 1000L)
    }

    private fun stopWatchdog() {
        isWatchdogActive = false
        handler.removeCallbacks(watchdogRunnable)
    }

    private fun checkStreamHealth() {
        val exo = player ?: return
        if (!exo.playWhenReady) {
            exo.playWhenReady = true
            return
        }

        if (isStaticLongVod(exo)) {
            positionStallCount = 0
            return
        }

        if (exo.isPlaying) {
            positionStallCount = 0
            lastObservedPositionMs = exo.currentPosition
            return
        }

        val currentPos = exo.currentPosition
        if (currentPos == lastObservedPositionMs && currentPos > 0) {
            positionStallCount++
            if (positionStallCount >= 4) {
                positionStallCount = 0
                triggerZeroMsRefresh(forceImmediate = false)
            }
        } else {
            positionStallCount = 0
            lastObservedPositionMs = currentPos
        }
    }

    fun release() {
        silentAudioWatchdog?.stop()
        silentAudioWatchdog = null
        stopWatchdog()
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.release() }
        player = null
        currentMediaItem = null
    }

    private class CapturingSubtitleParserFactory(
        private val delegate: DefaultSubtitleParserFactory,
        private val buffer: LiveCueCaptureBuffer
    ) : SubtitleParser.Factory {
        override fun supportsFormat(format: Format): Boolean = delegate.supportsFormat(format)

        override fun getCueReplacementBehavior(format: Format): Int =
            delegate.getCueReplacementBehavior(format)

        override fun create(format: Format): SubtitleParser {
            val inner = delegate.create(format)
            return object : SubtitleParser {
                override fun parse(
                    data: ByteArray,
                    offset: Int,
                    length: Int,
                    outputOptions: SubtitleParser.OutputOptions,
                    output: Consumer<CuesWithTiming>
                ) {
                    inner.parse(data, offset, length, outputOptions) { cuesWithTiming ->
                        buffer.onCuesParsed(cuesWithTiming)
                        output.accept(cuesWithTiming)
                    }
                }

                override fun getCueReplacementBehavior(): Int = inner.cueReplacementBehavior

                override fun reset() {
                    inner.reset()
                }
            }
        }
    }

    private class UniversalRenderersFactory(
        context: Context,
        private val preferUniversal8Bit: Boolean,
        private val silentAudioProcessor: SilentAudioDetectorProcessor
    ) : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean
        ): AudioSink {
            return DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(silentAudioProcessor))
                .build()
        }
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
            val compatRenderer = object : MediaCodecVideoRenderer(
                context,
                MediaCodecAdapter.Factory.getDefault(context),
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
                    if (preferUniversal8Bit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        // Force universal 8-bit SDR hints when recovering from 10-bit/HDR decoder failures
                        if (mf.containsKey(MediaFormat.KEY_HDR_STATIC_INFO)) {
                            runCatching { mf.removeFeature(MediaFormat.KEY_HDR_STATIC_INFO) }
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mf.containsKey("hdr10-plus-info")) {
                            runCatching { mf.removeKey("hdr10-plus-info") }
                        }
                        mf.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                        mf.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    }
                    return mf
                }
            }
            out.add(compatRenderer)
        }
    }

    companion object {
        private const val MAX_RECOVERY_TIERS = 2
        private val CODEC_NAME_REGEX = Regex("""Decoder(?:\s+init)?\s+failed:\s*([^\s,]+)""", RegexOption.IGNORE_CASE)

        val sessionBlacklistedCodecs: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun clearBlacklistedCodecs() {
            sessionBlacklistedCodecs.clear()
        }

        fun isSoftwareCodecName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            return name.startsWith("OMX.google.", ignoreCase = true) ||
                name.startsWith("c2.android.", ignoreCase = true) ||
                name.startsWith("OMX.ffmpeg.", ignoreCase = true) ||
                name.contains(".sw.", ignoreCase = true)
        }

        fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
            return info.softwareOnly || isSoftwareCodecName(info.name)
        }

        fun rankDecoderInfos(
            rawInfos: List<MediaCodecInfo>,
            mimeType: String,
            useSoftwareVideoFirst: Boolean,
            useSoftwareAudioFirst: Boolean,
            amlogicFix: Boolean,
            blacklistedCodecs: Set<String>
        ): List<MediaCodecInfo> {
            val isVideo = MimeTypes.isVideo(mimeType)
            val isAudio = MimeTypes.isAudio(mimeType)

            val eligible = rawInfos.filterNot { blacklistedCodecs.contains(it.name) }
                .ifEmpty { rawInfos }

            val swFirst = (isVideo && useSoftwareVideoFirst) || (isAudio && useSoftwareAudioFirst)
            return if (swFirst) {
                val sw = eligible.filter { isSoftwareCodec(it) }
                val hw = eligible.filterNot { isSoftwareCodec(it) }
                sw + hw
            } else if (amlogicFix && isVideo) {
                val nonTunneledHw = eligible.filter { !it.tunneling && !isSoftwareCodec(it) }
                val sw = eligible.filter { isSoftwareCodec(it) }
                val tunneled = eligible.filter { it.tunneling }
                (nonTunneledHw + sw + tunneled).distinctBy { it.name }
            } else {
                val hw = eligible.filterNot { isSoftwareCodec(it) }
                val sw = eligible.filter { isSoftwareCodec(it) }
                hw + sw
            }
        }

        fun isCodecOrRenderFailure(error: PlaybackException): Boolean {
            if (error.errorCode in 4001..4006 ||
                error.errorCode in 5001..5004 ||
                error.errorCode in 7000..7002
            ) {
                return true
            }
            var cause: Throwable? = error.cause
            var depth = 0
            while (cause != null && depth < 6) {
                val cls = cause.javaClass.name
                val msg = cause.message.orEmpty()
                if (cause is MediaCodecRenderer.DecoderInitializationException ||
                    cause is MediaCodecUtil.DecoderQueryException ||
                    cls.contains("CodecException") ||
                    cls.contains("DecoderException") ||
                    msg.contains("Decoder init failed", ignoreCase = true) ||
                    msg.contains("Decoder failed", ignoreCase = true)
                ) {
                    return true
                }
                cause = cause.cause
                depth++
            }
            return false
        }

        fun extractFailedCodecName(
            error: PlaybackException,
            activeVideoCodec: String?,
            activeAudioCodec: String?
        ): String? {
            var cause: Throwable? = error.cause
            var depth = 0
            while (cause != null && depth < 6) {
                if (cause is MediaCodecRenderer.DecoderInitializationException && cause.codecInfo != null) {
                    return cause.codecInfo?.name
                }
                val msg = cause.message
                if (!msg.isNullOrBlank()) {
                    val m = CODEC_NAME_REGEX.find(msg)
                    if (m != null) return m.groupValues[1].trim()
                }
                cause = cause.cause
                depth++
            }
            val topMsg = error.message
            if (!topMsg.isNullOrBlank()) {
                val m = CODEC_NAME_REGEX.find(topMsg)
                if (m != null) return m.groupValues[1].trim()
            }
            return if (error.errorCode in 5000..5999) activeAudioCodec else activeVideoCodec
        }
    }
}
