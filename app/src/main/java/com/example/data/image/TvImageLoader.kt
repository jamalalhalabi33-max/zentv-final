package com.example.data.image

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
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
import coil.request.Options
import coil.size.Precision
import com.example.R
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okio.Buffer
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Fast, zero-glitch Coil image loader for PNG / JPEG / WebP / SVG / base64 channel logos:
 * - respectCacheHeaders(false) prevents IPTV servers without cache headers from resetting logos on category switches
 * - Synchronous MemoryCache check + URL tag guard eliminates wrong-logo flash on ViewHolder reuse
 * - Fast-fail timeouts (2.5s connect / 3.5s read) keep slow/dead logo servers from delaying other logos
 * - Software-backed ARGB_8888 / RGB_565 (112x112 max) avoids Amlogic TV hardware-bitmap quirks at ~36KB/logo
 */
class TvImageLoader private constructor(context: Context) {

    private val imageLoader: ImageLoader
    private val okHttpClient: OkHttpClient

    init {
        val appContext = context.applicationContext
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true || (am?.memoryClass ?: 128) <= 128
        val memoryPercent = if (isLowRam) 0.10 else 0.14

        val dispatcher = Dispatcher().apply {
            maxRequests = if (isLowRam) 12 else 20
            maxRequestsPerHost = 6
        }

        okHttpClient = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    )
                    .header("Accept", "image/png,image/jpeg,image/webp,image/svg+xml,image/*,*/*;q=0.8")
                    .build()
                chain.proceed(request)
            }
            .build()

        imageLoader = ImageLoader.Builder(appContext)
            .okHttpClient(okHttpClient)
            .bitmapFactoryMaxParallelism(3)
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
                    .directory(File(appContext.cacheDir, "zentv_logo_cache"))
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
        @Volatile
        private var instance: TvImageLoader? = null

        fun get(context: Context): TvImageLoader {
            return instance ?: synchronized(this) {
                instance ?: TvImageLoader(context).also { instance = it }
            }
        }
    }

    fun load(imageView: ImageView, url: String?) {
        if (url.isNullOrBlank()) {
            imageView.setTag(R.id.iv_channel_logo, null)
            imageView.dispose()
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
            return
        }

        val currentTag = imageView.getTag(R.id.iv_channel_logo) as? String
        if (currentTag == url && imageView.drawable != null) {
            return
        }

        imageView.dispose()
        imageView.setTag(R.id.iv_channel_logo, url)

        val memCached = imageLoader.memoryCache?.get(MemoryCache.Key(url))
        val cachedBitmap: Bitmap? = memCached?.bitmap
        if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            imageView.setImageDrawable(BitmapDrawable(imageView.resources, cachedBitmap))
            return
        }

        imageView.setImageResource(R.drawable.ic_tv_placeholder)

        imageView.load(url, imageLoader) {
            memoryCacheKey(url)
            diskCacheKey(url)
            placeholder(R.drawable.ic_tv_placeholder)
            error(R.drawable.ic_tv_placeholder)
            size(112, 112)
            precision(Precision.INEXACT)
            allowHardware(false)
            allowRgb565(true)
            crossfade(false)
        }
    }

    fun clear(imageView: ImageView) {
        imageView.setTag(R.id.iv_channel_logo, null)
        imageView.dispose()
        imageView.setImageResource(R.drawable.ic_tv_placeholder)
    }

    fun preload(context: Context, url: String?) {
        if (url.isNullOrBlank()) return
        if (imageLoader.memoryCache?.get(MemoryCache.Key(url)) != null) return
        val request = coil.request.ImageRequest.Builder(context.applicationContext)
            .data(url)
            .memoryCacheKey(url)
            .diskCacheKey(url)
            .size(112, 112)
            .precision(Precision.INEXACT)
            .allowHardware(false)
            .allowRgb565(true)
            .build()
        imageLoader.enqueue(request)
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            imageLoader.memoryCache?.clear()
            okHttpClient.connectionPool.evictAll()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            imageLoader.memoryCache?.trimMemory(level)
            okHttpClient.connectionPool.evictAll()
        }
    }

    private class DataUriFetcher(
        private val dataUri: String,
        private val options: Options
    ) : Fetcher {

        override suspend fun fetch(): FetchResult? {
            val commaIdx = dataUri.indexOf(',')
            if (commaIdx == -1 || commaIdx + 1 >= dataUri.length) return null

            val header = dataUri.substring(5, commaIdx)
            val mimeType = header.substringBefore(';').ifBlank { "image/png" }
            val isBase64 = header.contains(";base64", ignoreCase = true)
            val payload = dataUri.substring(commaIdx + 1)

            val bytes = if (isBase64) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                payload.toByteArray(Charsets.UTF_8)
            }
            val buffer = Buffer().write(bytes)
            return SourceResult(
                source = ImageSource(buffer, options.context),
                mimeType = mimeType,
                dataSource = DataSource.MEMORY
            )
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
