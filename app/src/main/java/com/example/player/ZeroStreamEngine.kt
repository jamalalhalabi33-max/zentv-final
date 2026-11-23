package com.example.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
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
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.example.settings.PlayerSettings
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class ZeroStreamEngine(
    private val context: Context,
    private val settings: PlayerSettings,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val isVodContent: Boolean = false,
    private val onVodFatalError: ((String) -> Unit)? = null
) {
    private val tag = "ZeroStreamEngine"
    private val handler = Handler(Looper.getMainLooper())

    var player: ExoPlayer? = null
        private set

    private lateinit var mediaSourceFactory: DefaultMediaSourceFactory
    private var currentMediaItem: MediaItem? = null
    private var currentStreamUri: Uri? = null
    private var detectedContainerMimeType: String? = null

    private var lastObservedPositionMs: Long = -1L
    private var positionStallCount = 0
    private var isWatchdogActive = false

    private var lastWatchdogRefreshTs = 0L
    private var consecutiveErrorCount = 0
    private var lastErrorTimestamp = 0L
    private var lastStaticResumePosMs: Long = 0L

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

        // Lightweight in-memory CookieJar for IPTV redirects & token sessions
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

        // High-speed OkHttpClient: FastDns (0ms cached lookup), 45s ConnectionPool keeps TCP+TLS warm
        // across 30s chunk reloads without holding dead stale sockets for 15 minutes
        val okHttpClient = OkHttpClient.Builder()
            .dns(FastDns)
            .cookieJar(sessionCookieJar)
            .connectTimeout(3000, TimeUnit.MILLISECONDS)
            .readTimeout(8000, TimeUnit.MILLISECONDS)
            .writeTimeout(3000, TimeUnit.MILLISECONDS)
            .connectionPool(ConnectionPool(8, 45, TimeUnit.SECONDS))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .build()

        val userAgent = cleanHeaders["User-Agent"]
            ?: cleanHeaders["user-agent"]
            ?: "ZeroStream/2.1 (Linux; Android; ExoPlayer/1.5.1)"

        val httpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent(userAgent)

        if (cleanHeaders.isNotEmpty()) {
            httpDataSourceFactory.setDefaultRequestProperties(cleanHeaders)
        }

        val upstreamDataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)

        // Optimized Extractors:
        // - Ignore faulty MP4/fMP4 edit lists that freeze static MP4s
        // - Allow non-IDR keyframes & access unit detection for fast TS lock
        // - Never force CBR seeking globally (prevents false seekability on live TS streams)
        val extractorsFactory = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setTsExtractorTimestampSearchBytes(600 * 188)
            .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
            .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)

        mediaSourceFactory = DefaultMediaSourceFactory(upstreamDataSourceFactory, extractorsFactory)

        // Memory & heap-aware LoadControl to avoid OOM on large MKV/MP4 files on standard Android heaps
        val isLowRam = isLowRamDevice()
        val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val constrainedHeap = isLowRam || maxHeapMb <= 256L
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ if (constrainedHeap) 6_000 else 10_000,
                /* maxBufferMs = */ if (constrainedHeap) 14_000 else 24_000,
                /* bufferForPlaybackMs = */ if (isVodContent) 250 else 60,
                /* bufferForPlaybackAfterRebufferMs = */ if (isVodContent) 500 else 250
            )
            .setTargetBufferBytes(if (constrainedHeap) 16 * 1024 * 1024 else 32 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setBackBuffer(if (constrainedHeap) 5_000 else 10_000, true)
            .build()

        // TrackSelector: disable tunneling (prevents AMLogic video freeze while audio plays)
        // and allow seamless adaptiveness across profile/resolution transitions
        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setTunnelingEnabled(false)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowVideoNonSeamlessAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedSampleRateAdaptiveness(true)
                .setAllowAudioMixedChannelCountAdaptiveness(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .build()
        }

        // RenderersFactory: safe joining time (5000ms prevents video drop freezes) + decoder fallback
        val renderersFactory = DefaultRenderersFactory(context).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            setAllowedVideoJoiningTimeMs(5000L)
            setEnableDecoderFallback(true)
            setMediaCodecSelector(buildCodecSelector())
        }

        // High initial bitrate estimate prevents adaptive streams starting at low quality
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(12_000_000L)
            .build()

        // Never handle audio focus (nothing should pause playback, even notifications)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setBandwidthMeter(bandwidthMeter)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setPauseAtEndOfMediaItems(false)
            .setUsePlatformDiagnostics(false)
            .setVideoChangeFrameRateStrategy(
                if (settings.autoFrameRate) {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                } else {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                }
            )
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()

        setupPlayerListeners(exo)
        player = exo
        return exo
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

    private fun buildCodecSelector(): MediaCodecSelector {
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val tunneling = if (settings.amlogicFix) false else requiresTunnelingDecoder
            val infos = try {
                MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, tunneling)
            } catch (_: Exception) {
                emptyList<MediaCodecInfo>()
            }

            val isVideo = MimeTypes.isVideo(mimeType)
            val isAudio = MimeTypes.isAudio(mimeType)

            val useSoftwareOnly = (isVideo && !settings.hardwareVideoDecoding) ||
                (isAudio && !settings.hardwareAudioDecoding)

            if (useSoftwareOnly) {
                val swOnly = infos.filter {
                    it.softwareOnly ||
                    it.name.startsWith("OMX.google.", ignoreCase = true) ||
                    it.name.startsWith("c2.android.", ignoreCase = true)
                }
                swOnly.ifEmpty { infos }
            } else if (settings.amlogicFix && isVideo) {
                // Keep non-tunneled hardware decoders first, avoiding broken secure/tunneled variants
                val nonTunneled = infos.filter { !it.tunneling }
                nonTunneled.ifEmpty { infos }
            } else {
                infos
            }
        }
    }

    fun buildMediaItem(uri: Uri): MediaItem {
        currentStreamUri = uri
        detectedContainerMimeType = null
        uri.host?.let { FastDns.prewarm(it) }

        val uriStr = uri.toString().lowercase()
        val builder = MediaItem.Builder().setUri(uri)

        // Set explicit MIME hints ONLY when unambiguous so static MP4/MKV/TS work natively
        // IMPORTANT: Do NOT set LiveConfiguration on progressive files (MP4/MKV/TS), as that
        // breaks static VOD playback and triggers timeline/offset freezes.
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
        val scheme = currentStreamUri?.scheme?.lowercase()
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
                            Log.d(tag, "Stream chunk reached STATE_ENDED -> Executing instant 0ms refresh")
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
                // Live TV enforces continuous unpausable playback; Movies/Shows allow user pause/play
                if (!isVodContent && !playWhenReady) {
                    Log.d(tag, "Pause intercepted (reason=$reason): Enforcing continuous playback")
                    exo.playWhenReady = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(tag, "Player error (${error.errorCodeName}): ${error.message}")

                // If network error happened, invalidate cached DNS in case CDN rotated IP
                if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                ) {
                    FastDns.invalidate(currentStreamUri?.host)
                }

                if (isVodContent || isStaticLongVod(exo)) {
                    consecutiveErrorCount++
                    val isTransientIo = error.errorCode in 2000..2999
                    val resumeAt = (exo.currentPosition.takeIf { it > 0 } ?: lastStaticResumePosMs).coerceAtLeast(0L)
                    val item = currentMediaItem
                    if (item != null && isTransientIo && consecutiveErrorCount <= 2) {
                        handler.postDelayed({
                            if (player == exo) {
                                try {
                                    exo.setMediaItem(item, resumeAt)
                                    exo.prepare()
                                    exo.playWhenReady = true
                                } catch (e: Throwable) {
                                    Log.e(tag, "VOD recovery failed: ${e.message}")
                                    onVodFatalError?.invoke(error.errorCodeName)
                                }
                            }
                        }, 600L)
                    } else {
                        onVodFatalError?.invoke(error.localizedMessage ?: error.errorCodeName)
                    }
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

    fun playStream(mediaItem: MediaItem) {
        currentMediaItem = mediaItem
        lastStaticResumePosMs = 0L
        consecutiveErrorCount = 0
        player?.let { exo ->
            exo.setMediaSource(mediaSourceFactory.createMediaSource(mediaItem), true)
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
            // Reuse detected container MIME type on refresh to skip extractor sniffing overhead
            val effectiveItem = if (item.localConfiguration?.mimeType == null && !detectedContainerMimeType.isNullOrBlank()) {
                item.buildUpon().setMimeType(detectedContainerMimeType).build()
            } else {
                item
            }

            // Create fresh MediaSource directly (triggers fresh HTTP GET immediately while
            // SurfaceView keeps the last decoded frame visible with 0 black screen)
            exo.setMediaSource(mediaSourceFactory.createMediaSource(effectiveItem), /* resetPosition = */ true)
            exo.prepare()
            exo.playWhenReady = true
            Log.d(tag, "0ms Refresh: Fresh MediaSource prepared and armed.")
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

        // Static long videos manage their own buffering smoothly; never interrupt them with live watchdog
        if (isStaticLongVod(exo)) {
            positionStallCount = 0
            return
        }

        // Active healthy playback -> never touch it
        if (exo.isPlaying) {
            positionStallCount = 0
            lastObservedPositionMs = exo.currentPosition
            return
        }

        val currentPos = exo.currentPosition

        // Only recover genuine dead freezes (not playing and position stuck for 4s)
        if (currentPos == lastObservedPositionMs && currentPos > 0) {
            positionStallCount++
            if (positionStallCount >= 4) {
                Log.d(tag, "Watchdog: Stream frozen for 4s at ${currentPos}ms. Refreshing...")
                positionStallCount = 0
                triggerZeroMsRefresh(forceImmediate = false)
            }
        } else {
            positionStallCount = 0
            lastObservedPositionMs = currentPos
        }
    }

    fun release() {
        stopWatchdog()
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        currentMediaItem = null
    }
}
