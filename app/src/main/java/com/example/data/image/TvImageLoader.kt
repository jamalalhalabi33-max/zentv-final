package com.example.data.image

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.util.Base64
import android.util.LruCache
import android.widget.ImageView
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.dispose
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.load
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import coil.size.Precision
import coil.size.Scale
import com.example.R
import com.example.player.FastDns
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.Buffer
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Low-RAM, high-speed Coil image loader tuned for both Android TV boxes and mobile:
 * - FastDns (0ms IPv4-first cached DNS) + HTTP/2 + generous ConnectionPool avoids slow poster stalls
 * - Preserves caller headers (e.g., MAG200 User-Agent) instead of overwriting them
 * - RGB_565 decoding (50% lower bitmap RAM & faster decode, with automatic ARGB upgrade for alpha PNGs)
 * - Negative failed-URL cache (5-minute TTL) stops broken image URLs from re-stalling scrolling
 * - Lookahead poster prefetching via preloadPoster()
 */
class TvImageLoader private constructor(context: Context) {

    private val imageLoader: ImageLoader
    private val okHttpClient: OkHttpClient
    private val isLowRamDevice: Boolean

    // Small bounded negative cache so dead/404 IPTV image hosts never re-stall fast scrolling
    private val failedUrlTimestamps = LruCache<String, Long>(256)
    private val recentPreloadUrls = LruCache<String, Boolean>(256)

    init {
        val appContext = context.applicationContext
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        isLowRamDevice = am?.isLowRamDevice == true || (am?.memoryClass ?: 128) <= 128
        val memoryPercent = if (isLowRamDevice) 0.10 else 0.16

        val dispatcher = Dispatcher().apply {
            maxRequests = if (isLowRamDevice) 14 else 28
            maxRequestsPerHost = if (isLowRamDevice) 6 else 12
        }

        okHttpClient = OkHttpClient.Builder()
            .dns(FastDns)
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(5000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .addInterceptor { chain ->
                val orig = chain.request()
                val reqBuilder = orig.newBuilder()
                if (orig.header("User-Agent") == null) {
                    reqBuilder.header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    )
                }
                if (orig.header("Accept") == null) {
                    reqBuilder.header(
                        "Accept",
                        "image/webp,image/png,image/jpeg,image/svg+xml,image/*,*/*;q=0.8"
                    )
                }
                chain.proceed(reqBuilder.build())
            }
            .build()

        val favCacheDir = File(appContext.cacheDir, "zentv_fav_logos_cache")
        val legacyCacheDir = File(appContext.cacheDir, "zentv_logo_cache")
        if (legacyCacheDir.exists()) {
            legacyCacheDir.deleteRecursively()
        }

        imageLoader = ImageLoader.Builder(appContext)
            .okHttpClient(okHttpClient)
            .bitmapFactoryMaxParallelism(if (isLowRamDevice) 2 else 4)
            .respectCacheHeaders(false)
            .components {
                add(DataUriFetcher.Factory())
                add(SvgDecoder.Factory())
            }
            .memoryCache {
                MemoryCache.Builder(appContext)
                    .maxSizePercent(memoryPercent)
                    .weakReferencesEnabled(false)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(favCacheDir)
                    .maxSizeBytes(48L * 1024 * 1024)
                    .build()
            }
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .allowHardware(false)
            .allowRgb565(true)
            .crossfade(false)
            .build()
    }

    companion object {
        private const val LOGO_DECODE_PX = 216
        private const val POSTER_DECODE_W = 280
        private const val POSTER_DECODE_H = 380
        private const val FAILED_TTL_MS = 5 * 60 * 1000L

        @Volatile
        private var instance: TvImageLoader? = null

        fun get(context: Context): TvImageLoader {
            return instance ?: synchronized(this) {
                instance ?: TvImageLoader(context).also { instance = it }
            }
        }
    }

    private fun isRecentlyFailed(url: String): Boolean {
        val failedAt = failedUrlTimestamps.get(url) ?: return false
        if (System.currentTimeMillis() - failedAt < FAILED_TTL_MS) {
            return true
        }
        failedUrlTimestamps.remove(url)
        return false
    }

    fun getFavoriteLogoCacheDir(context: Context): File =
        File(context.applicationContext.cacheDir, "zentv_fav_logos_cache")

    private fun isSupportedImageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("data:image/", ignoreCase = true)
    }

    private fun sanitizeHeaderKey(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.trim()) {
            if (ch.code in 33..126 && ch != ':' && ch != '(' && ch != ')' && ch != '<' && ch != '>') {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun sanitizeHeaderValue(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.code in 32..126) {
                sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    private fun buildOkHttpHeaders(headers: Map<String, String>, validUrl: String): okhttp3.Headers? {
        if (headers.isEmpty() || validUrl.startsWith("data:", ignoreCase = true)) return null
        val hb = okhttp3.Headers.Builder()
        for ((k, v) in headers) {
            val cleanK = sanitizeHeaderKey(k)
            val cleanV = sanitizeHeaderValue(v)
            if (cleanK.isNotEmpty() && cleanV.isNotEmpty()) {
                try {
                    hb.addUnsafeNonAscii(cleanK, cleanV)
                } catch (_: Exception) {}
            }
        }
        val built = hb.build()
        return if (built.size > 0) built else null
    }

    fun load(imageView: ImageView, url: String?) {
        val cleanUrl = url?.trim()
        if (!isSupportedImageUrl(cleanUrl)) {
            imageView.setTag(R.id.iv_channel_logo, null)
            imageView.dispose()
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
            return
        }
        val validUrl = requireNotNull(cleanUrl)

        val currentTag = imageView.getTag(R.id.iv_channel_logo) as? String
        if (currentTag == validUrl && imageView.drawable != null) {
            return
        }

        if (isRecentlyFailed(validUrl)) {
            imageView.setTag(R.id.iv_channel_logo, null)
            imageView.dispose()
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
            return
        }

        imageView.setTag(R.id.iv_channel_logo, validUrl)

        try {
            imageView.load(validUrl, imageLoader) {
                memoryCacheKey(validUrl)
                diskCacheKey(validUrl)
                placeholder(R.drawable.ic_tv_placeholder)
                error(R.drawable.ic_tv_placeholder)
                size(LOGO_DECODE_PX, LOGO_DECODE_PX)
                scale(Scale.FIT)
                precision(Precision.INEXACT)
                allowHardware(false)
                allowRgb565(true)
                crossfade(false)
                listener(
                    onError = { _, _ ->
                        failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
                    },
                    onSuccess = { _, _ ->
                        failedUrlTimestamps.remove(validUrl)
                    }
                )
            }
        } catch (_: Throwable) {
            failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
        }
    }

    fun loadPoster(
        imageView: ImageView,
        url: String?,
        headers: Map<String, String> = emptyMap()
    ) {
        val cleanUrl = url?.trim()
        if (!isSupportedImageUrl(cleanUrl)) {
            imageView.setTag(R.id.iv_channel_logo, null)
            imageView.dispose()
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
            return
        }
        val validUrl = requireNotNull(cleanUrl)

        val currentTag = imageView.getTag(R.id.iv_channel_logo) as? String
        if (currentTag == validUrl && imageView.drawable != null) {
            return
        }

        if (isRecentlyFailed(validUrl)) {
            imageView.setTag(R.id.iv_channel_logo, null)
            imageView.dispose()
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
            return
        }

        imageView.setTag(R.id.iv_channel_logo, validUrl)

        try {
            val builtHeaders = buildOkHttpHeaders(headers, validUrl)

            imageView.load(validUrl, imageLoader) {
                memoryCacheKey(validUrl)
                diskCacheKey(validUrl)
                placeholder(R.drawable.ic_tv_placeholder)
                error(R.drawable.ic_tv_placeholder)
                size(POSTER_DECODE_W, POSTER_DECODE_H)
                scale(Scale.FIT)
                precision(Precision.INEXACT)
                allowHardware(false)
                allowRgb565(true)
                crossfade(false)
                if (builtHeaders != null) {
                    headers(builtHeaders)
                }
                listener(
                    onError = { _, _ ->
                        failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
                    },
                    onSuccess = { _, _ ->
                        failedUrlTimestamps.remove(validUrl)
                    }
                )
            }
        } catch (_: Throwable) {
            failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
        }
    }

    fun preloadPoster(
        context: Context,
        url: String?,
        headers: Map<String, String> = emptyMap()
    ) {
        val cleanUrl = url?.trim()
        if (!isSupportedImageUrl(cleanUrl)) return
        val validUrl = requireNotNull(cleanUrl)
        if (isRecentlyFailed(validUrl)) return
        if (imageLoader.memoryCache?.get(MemoryCache.Key(validUrl)) != null) return
        if (recentPreloadUrls.get(validUrl) != null) return
        recentPreloadUrls.put(validUrl, true)

        try {
            val builtHeaders = buildOkHttpHeaders(headers, validUrl)
            val request = ImageRequest.Builder(context.applicationContext)
                .data(validUrl)
                .memoryCacheKey(validUrl)
                .diskCacheKey(validUrl)
                .size(POSTER_DECODE_W, POSTER_DECODE_H)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .allowRgb565(true)
                .apply {
                    if (builtHeaders != null) {
                        headers(builtHeaders)
                    }
                }
                .listener(
                    onError = { _, _ ->
                        failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
                    },
                    onSuccess = { _, _ ->
                        failedUrlTimestamps.remove(validUrl)
                    }
                )
                .build()
            imageLoader.enqueue(request)
        } catch (_: Throwable) {
            failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
        }
    }

    fun clear(imageView: ImageView) {
        imageView.setTag(R.id.iv_channel_logo, null)
        imageView.dispose()
        imageView.setImageResource(R.drawable.ic_tv_placeholder)
    }

    /**
     * Loads and caches a logo into app cache ONLY for favorited channels.
     */
    fun cacheFavoriteLogo(context: Context, url: String?) {
        val cleanUrl = url?.trim()
        if (!isSupportedImageUrl(cleanUrl)) return
        val validUrl = requireNotNull(cleanUrl)
        if (isRecentlyFailed(validUrl)) return
        if (imageLoader.memoryCache?.get(MemoryCache.Key(validUrl)) != null) return
        if (recentPreloadUrls.get(validUrl) != null) return
        recentPreloadUrls.put(validUrl, true)

        try {
            val request = ImageRequest.Builder(context.applicationContext)
                .data(validUrl)
                .memoryCacheKey(validUrl)
                .diskCacheKey(validUrl)
                .size(LOGO_DECODE_PX, LOGO_DECODE_PX)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .allowRgb565(true)
                .listener(
                    onError = { _, _ ->
                        failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
                    }
                )
                .build()
            imageLoader.enqueue(request)
        } catch (_: Throwable) {
            failedUrlTimestamps.put(validUrl, System.currentTimeMillis())
        }
    }

    /**
     * Evicts a channel logo from both memory and disk app cache when removed from Favorites.
     */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun evictLogo(url: String?) {
        if (url.isNullOrBlank()) return
        recentPreloadUrls.remove(url)
        failedUrlTimestamps.remove(url)
        imageLoader.memoryCache?.remove(MemoryCache.Key(url))
        try {
            imageLoader.diskCache?.remove(url)
        } catch (_: Exception) {}
    }

    private fun evictNetworkIdleAsync(cancelPending: Boolean) {
        val t = Thread {
            runCatching {
                if (cancelPending) {
                    okHttpClient.dispatcher.cancelAll()
                }
                okHttpClient.connectionPool.evictAll()
            }
        }
        t.isDaemon = true
        t.start()
    }

    /**
     * Proactively frees bitmap memory cache & sockets right before/when switching to video player,
     * dramatically reducing LMK process kills on 1GB RAM TV sticks while keeping Favorites disk cache intact.
     */
    fun releaseForPlayback() {
        recentPreloadUrls.evictAll()
        imageLoader.memoryCache?.clear()
        evictNetworkIdleAsync(cancelPending = true)
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            (isLowRamDevice && level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        ) {
            recentPreloadUrls.evictAll()
            imageLoader.memoryCache?.clear()
            evictNetworkIdleAsync(cancelPending = false)
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            imageLoader.memoryCache?.trimMemory(level)
            evictNetworkIdleAsync(cancelPending = false)
        }
    }

    private class DataUriFetcher(
        private val dataUri: String,
        private val options: Options
    ) : Fetcher {

        override suspend fun fetch(): FetchResult? {
            return try {
                val commaIdx = dataUri.indexOf(',')
                if (commaIdx <= 5 || commaIdx + 1 >= dataUri.length) return null

                val header = dataUri.substring(5, commaIdx)
                val mimeType = header.substringBefore(';').ifBlank { "image/png" }
                val isBase64 = header.contains(";base64", ignoreCase = true)
                val payload = dataUri.substring(commaIdx + 1)

                val bytes = if (isBase64) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    payload.toByteArray(Charsets.UTF_8)
                }
                if (bytes.isEmpty()) return null
                val buffer = Buffer().write(bytes)
                SourceResult(
                    source = ImageSource(buffer, options.context),
                    mimeType = mimeType,
                    dataSource = DataSource.MEMORY
                )
            } catch (_: Throwable) {
                null
            }
        }

        class Factory : Fetcher.Factory<String> {
            override fun create(data: String, options: Options, imageLoader: ImageLoader): Fetcher? {
                return if (data.startsWith("data:image/", ignoreCase = true)) {
                    DataUriFetcher(data, options)
                } else {
                    null
                }
            }
        }
    }
}
