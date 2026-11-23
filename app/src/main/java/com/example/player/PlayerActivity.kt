package com.example.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Rational
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.settings.PlayerSettings
import com.example.settings.SettingsManager
import org.json.JSONObject

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val tag = "PlayerActivity"

    private lateinit var settingsManager: SettingsManager
    private lateinit var settings: PlayerSettings
    private var streamEngine: ZeroStreamEngine? = null
    private var afrHelper: AutoFrameRateHelper? = null

    private var rawSurfaceView: SurfaceView? = null
    private var rawTextureView: TextureView? = null
    private var vodPlayerView: PlayerView? = null
    private var rootContainer: FrameLayout? = null

    private var isVodPlayback = false
    private var currentVideoWidth = 0
    private var currentVideoHeight = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setupCleanEdgeToEdge()

        settingsManager = SettingsManager(this)
        settings = settingsManager.getSettings()

        if (settings.autoFrameRate) {
            try {
                afrHelper = AutoFrameRateHelper(this)
            } catch (e: Exception) {
                Log.w(tag, "Failed to initialize AFR: ${e.message}")
            }
        }

        // Pure black container; Live TV uses raw un-decorated surface, VOD inflates lightweight Media3 PlayerView
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = false
            isFocusable = false
        }
        rootContainer = container
        setContentView(container)

        startPlaybackFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setupCleanEdgeToEdge()
        startPlaybackFromIntent(intent)
    }

    private fun startPlaybackFromIntent(targetIntent: Intent?) {
        val streamUri = extractStreamUri(targetIntent)
        val headers = extractHeaders(targetIntent)
        isVodPlayback = targetIntent?.getBooleanExtra(EXTRA_IS_VOD, false) ?: false

        if (streamUri == null) {
            Log.e(tag, "No playable stream URI found in intent: $targetIntent")
            Toast.makeText(this, "No valid stream URL detected", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        Log.d(tag, "Launching Engine (vod=$isVodPlayback) for stream: $streamUri")

        try {
            // Release any prior engine cleanly before creating new one (important for singleTask switch)
            streamEngine?.let { prior ->
                vodPlayerView?.player = null
                rawSurfaceView?.let { prior.player?.clearVideoSurfaceView(it) }
                rawTextureView?.let { prior.player?.clearVideoTextureView(it) }
                prior.release()
            }

            val container = rootContainer ?: return
            container.removeAllViews()
            vodPlayerView = null
            rawSurfaceView = null
            rawTextureView = null

            streamEngine = ZeroStreamEngine(
                context = this,
                settings = settings,
                extraHeaders = headers,
                isVodContent = isVodPlayback,
                onVodFatalError = { errMsg ->
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this,
                            "${getString(R.string.vod_error_playback)}: $errMsg",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            )
            val exoPlayer = streamEngine!!.initPlayer()

            if (isVodPlayback) {
                val layoutRes = if (settings.useSurfaceView) {
                    R.layout.view_vod_player_surface
                } else {
                    R.layout.view_vod_player_texture
                }
                val pv = layoutInflater.inflate(layoutRes, container, false) as PlayerView
                pv.controllerAutoShow = true
                pv.controllerShowTimeoutMs = 4500
                pv.setShowRewindButton(true)
                pv.setShowFastForwardButton(true)
                pv.setShowSubtitleButton(true)
                pv.setShowNextButton(false)
                pv.setShowPreviousButton(false)
                pv.setShowShuffleButton(false)
                pv.setShowVrButton(false)
                pv.setKeepContentOnPlayerReset(true)
                pv.player = exoPlayer
                vodPlayerView = pv
                container.addView(pv)
                pv.requestFocus()
            } else if (settings.useSurfaceView) {
                val surfaceView = SurfaceView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    isClickable = false
                    isFocusable = false
                    holder.setKeepScreenOn(true)
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            val fps = exoPlayer.videoFormat?.frameRate ?: 0f
                            if (settings.autoFrameRate && fps > 0f) {
                                afrHelper?.applyFrameRate(fps, holder.surface)
                            }
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                        override fun surfaceDestroyed(holder: SurfaceHolder) {}
                    })
                }
                rawSurfaceView = surfaceView
                container.addView(surfaceView)
                exoPlayer.setVideoSurfaceView(surfaceView)
            } else {
                val textureView = TextureView(this).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    isClickable = false
                    isFocusable = false
                    keepScreenOn = true
                }
                rawTextureView = textureView
                container.addView(textureView)
                exoPlayer.setVideoTextureView(textureView)
            }

            exoPlayer.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        currentVideoWidth = videoSize.width
                        currentVideoHeight = videoSize.height
                        if (!isVodPlayback) {
                            adjustAspectRatio(
                                videoSize.width,
                                videoSize.height,
                                videoSize.pixelWidthHeightRatio
                            )
                        }

                        val fps = exoPlayer.videoFormat?.frameRate ?: 0f
                        if (settings.autoFrameRate && fps > 0f) {
                            val surface = rawSurfaceView?.holder?.surface
                            afrHelper?.applyFrameRate(fps, surface)
                        }
                    }
                }
            })

            val mediaItem = streamEngine!!.buildMediaItem(streamUri)
            streamEngine!!.playStream(mediaItem)
        } catch (e: Throwable) {
            Log.e(tag, "Fatal error initializing playback: ${e.message}", e)
            Toast.makeText(this, "Player error: ${e.message}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun setupCleanEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())

        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
        )
    }

    private fun adjustAspectRatio(videoWidth: Int, videoHeight: Int, pixelWidthHeightRatio: Float) {
        if (videoWidth <= 0 || videoHeight <= 0) return
        val videoView: View = rawSurfaceView ?: rawTextureView ?: return

        videoView.post {
            val containerWidth = rootContainer?.width ?: 0
            val containerHeight = rootContainer?.height ?: 0
            if (containerWidth <= 0 || containerHeight <= 0) return@post

            val effectivePixelRatio = if (pixelWidthHeightRatio > 0f) pixelWidthHeightRatio else 1f
            val videoRatio = (videoWidth.toFloat() * effectivePixelRatio) / videoHeight.toFloat()
            val containerRatio = containerWidth.toFloat() / containerHeight.toFloat()

            val targetW: Int
            val targetH: Int
            if (videoRatio > containerRatio) {
                targetW = containerWidth
                targetH = (containerWidth / videoRatio).toInt()
            } else {
                targetW = (containerHeight * videoRatio).toInt()
                targetH = containerHeight
            }

            val lp = videoView.layoutParams as? FrameLayout.LayoutParams ?: return@post
            // Only update layoutParams when dimensions actually changed to prevent SurfaceView flicker/freezes
            if (lp.width != targetW || lp.height != targetH || lp.gravity != android.view.Gravity.CENTER) {
                lp.width = targetW
                lp.height = targetH
                lp.gravity = android.view.Gravity.CENTER
                videoView.layoutParams = lp
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val pv = vodPlayerView
        if (isVodPlayback && pv != null) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP) {
                    if (pv.isControllerFullyVisible) {
                        pv.hideController()
                    } else {
                        finish()
                    }
                }
                return true
            }
            if (pv.dispatchKeyEvent(event)) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (isVodPlayback) {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    val pv = vodPlayerView
                    if (pv != null && pv.isControllerFullyVisible) {
                        pv.hideController()
                    } else {
                        finish()
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (streamEngine?.canSafelySeek() == true) {
                        streamEngine?.seekSafely(-10_000L)
                        vodPlayerView?.showController()
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (streamEngine?.canSafelySeek() == true) {
                        streamEngine?.seekSafely(10_000L)
                        vodPlayerView?.showController()
                    }
                    return true
                }
            }
            return super.onKeyDown(keyCode, event)
        }

        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                finish()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                // Nothing pauses Live TV playback
                streamEngine?.player?.play()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                // Only seek on genuine static long VOD videos; ignore on live/.ts/chunk streams so it never freezes
                if (streamEngine?.canSafelySeek() == true) {
                    streamEngine?.seekSafely(-10_000L)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (streamEngine?.canSafelySeek() == true) {
                    streamEngine?.seekSafely(10_000L)
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            streamEngine?.player?.isPlaying == true &&
            currentVideoWidth > 0 && currentVideoHeight > 0
        ) {
            try {
                val rational = Rational(
                    currentVideoWidth.coerceAtLeast(1),
                    currentVideoHeight.coerceAtLeast(1)
                )
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(rational)
                    .build()
                enterPictureInPictureMode(params)
            } catch (e: Exception) {
                Log.w(tag, "PiP error: ${e.message}")
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!isInPictureInPictureMode && !isFinishing) {
            setupCleanEdgeToEdge()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            afrHelper?.restore()
        } catch (e: Exception) {
            Log.w(tag, "Error restoring AFR: ${e.message}")
        }
        vodPlayerView?.player = null
        vodPlayerView = null
        streamEngine?.let { engine ->
            rawSurfaceView?.let { engine.player?.clearVideoSurfaceView(it) }
            rawTextureView?.let { engine.player?.clearVideoTextureView(it) }
            engine.release()
        }
        streamEngine = null
    }

    companion object {
        const val EXTRA_IS_VOD = "extra_is_vod"
        const val EXTRA_TITLE = "extra_title"

        private val URL_EXTRACT_REGEX =
            Regex("""(https?|rtmps?|rtsp|mms|mmsh|udp|rtp|content|file)://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

        fun launch(
            context: Context,
            uri: Uri,
            headers: Map<String, String> = emptyMap(),
            isVod: Boolean = false,
            title: String? = null
        ) {
            val intent = Intent(context, PlayerActivity::class.java).apply {
                data = uri
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_IS_VOD, isVod)
                if (!title.isNullOrBlank()) {
                    putExtra(EXTRA_TITLE, title)
                }
                for ((key, value) in headers) {
                    putExtra("header_$key", value)
                }
            }
            context.startActivity(intent)
        }

        private fun cleanRawUrl(raw: String): String {
            var url = raw.trim()
            url = url.replace("&amp;", "&")

            val prefixes = listOf("iptv://", "vlc://", "mx://", "play://", "intent://")
            for (p in prefixes) {
                if (url.startsWith(p, ignoreCase = true)) {
                    val candidate = url.substring(p.length)
                    if (candidate.startsWith("http://", ignoreCase = true) ||
                        candidate.startsWith("https://", ignoreCase = true) ||
                        candidate.startsWith("rtmp://", ignoreCase = true) ||
                        candidate.startsWith("rtsp://", ignoreCase = true)
                    ) {
                        url = candidate
                    }
                    break
                }
            }
            return url
        }

        private fun parseCandidateUri(raw: String?): Uri? {
            if (raw.isNullOrBlank()) return null
            val cleaned = cleanRawUrl(raw)
            // If string contains surrounding text (e.g. from ACTION_SEND), extract the URL
            val candidateStr = if (cleaned.contains(" ") || cleaned.contains("\n")) {
                URL_EXTRACT_REGEX.find(cleaned)?.value ?: cleaned
            } else {
                cleaned
            }
            return try {
                val uri = Uri.parse(candidateStr)
                if (!uri.scheme.isNullOrBlank()) uri else null
            } catch (_: Exception) {
                null
            }
        }

        private fun extractStreamUri(intent: Intent?): Uri? {
            if (intent == null) return null

            // 1. Direct intent data and dataString
            intent.data?.let {
                val candidate = parseCandidateUri(it.toString())
                if (candidate != null) return candidate
            }
            parseCandidateUri(intent.dataString)?.let { return it }

            // 2. ClipData
            intent.clipData?.let { clipData ->
                for (i in 0 until clipData.itemCount) {
                    val item = clipData.getItemAt(i)
                    item.uri?.let {
                        val candidate = parseCandidateUri(it.toString())
                        if (candidate != null) return candidate
                    }
                    item.text?.toString()?.let {
                        val candidate = parseCandidateUri(it)
                        if (candidate != null) return candidate
                    }
                }
            }

            // 3. Known IPTV & media player extra keys
            val urlKeys = listOf(
                "url", "uri", "video_url", "videoUrl", "stream_url", "streamUrl",
                "media_url", "mediaUrl", "content_url", "contentUrl", "play_url",
                "playUrl", "playlist_url", "m3u8_url", "live_url", "liveUrl",
                "link", "path", "source", "target_url", "targetUrl",
                "secure_uri", "video", "stream", "file",
                Intent.EXTRA_TEXT, Intent.EXTRA_PROCESS_TEXT, "android.intent.extra.ORIGINATING_URI"
            )
            for (key in urlKeys) {
                try {
                    intent.getStringExtra(key)?.let {
                        val candidate = parseCandidateUri(it)
                        if (candidate != null) return candidate
                    }
                } catch (_: Exception) {}
            }

            // 4. Parcelable Uri extras
            val parcelKeys = listOf(Intent.EXTRA_STREAM, "uri", "url", "video_uri", "videoUri")
            for (key in parcelKeys) {
                try {
                    val uriObj = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(key, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(key) as? Uri
                    }
                    uriObj?.let {
                        val candidate = parseCandidateUri(it.toString())
                        if (candidate != null) return candidate
                    }
                } catch (_: Exception) {}
            }

            // 5. Deep bundle scan
            intent.extras?.let { extras ->
                for (key in extras.keySet()) {
                    try {
                        val raw = extras.get(key)?.toString()
                        if (!raw.isNullOrBlank() && URL_EXTRACT_REGEX.containsMatchIn(raw)) {
                            val candidate = parseCandidateUri(raw)
                            if (candidate != null) return candidate
                        }
                    } catch (_: Exception) {}
                }
            }

            return null
        }

        private fun extractHeaders(intent: Intent?): Map<String, String> {
            val headers = mutableMapOf<String, String>()
            if (intent == null) return headers

            try {
                listOf("headers", "http_headers", "extra_headers").forEach { bundleKey ->
                    intent.getBundleExtra(bundleKey)?.let { bundle ->
                        for (key in bundle.keySet()) {
                            bundle.getString(key)?.let { headers[key] = it }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("PlayerActivity", "Error parsing bundle headers: ${e.message}")
            }

            try {
                listOf("headers", "http_headers", "extra_headers").forEach { mapKey ->
                    @Suppress("UNCHECKED_CAST")
                    (intent.getSerializableExtra(mapKey) as? Map<*, *>)?.let { map ->
                        for ((k, v) in map) {
                            if (k != null && v != null) {
                                headers[k.toString()] = v.toString()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("PlayerActivity", "Error parsing map headers: ${e.message}")
            }

            try {
                listOf("headers", "http_headers").forEach { arrayKey ->
                    intent.getStringArrayExtra(arrayKey)?.let { array ->
                        for (header in array) {
                            val parts = header.split(":", limit = 2)
                            if (parts.size == 2) {
                                headers[parts[0].trim()] = parts[1].trim()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("PlayerActivity", "Error parsing array headers: ${e.message}")
            }

            try {
                intent.getStringExtra("headers")?.let { jsonStr ->
                    if (jsonStr.trim().startsWith("{")) {
                        val json = JSONObject(jsonStr)
                        for (key in json.keys()) {
                            headers[key] = json.optString(key)
                        }
                    }
                }
            } catch (_: Exception) {}

            try {
                listOf("User-Agent", "user_agent", "userAgent").forEach { key ->
                    intent.getStringExtra(key)?.let { headers["User-Agent"] = it }
                }
                listOf("Referer", "referer", "referrer", "Referrer").forEach { key ->
                    intent.getStringExtra(key)?.let { headers["Referer"] = it }
                }
                listOf("Authorization", "authorization", "auth").forEach { key ->
                    intent.getStringExtra(key)?.let { headers["Authorization"] = it }
                }
                listOf("Cookie", "cookie").forEach { key ->
                    intent.getStringExtra(key)?.let { headers["Cookie"] = it }
                }
            } catch (e: Exception) {
                Log.w("PlayerActivity", "Error parsing direct headers: ${e.message}")
            }

            try {
                intent.extras?.let { extras ->
                    for (key in extras.keySet()) {
                        if (key.startsWith("header_")) {
                            extras.getString(key)?.let {
                                headers[key.removePrefix("header_")] = it
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("PlayerActivity", "Error parsing header_ extras: ${e.message}")
            }

            return headers
        }
    }
}
