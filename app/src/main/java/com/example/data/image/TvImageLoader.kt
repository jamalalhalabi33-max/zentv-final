package com.example.data.image

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.widget.ImageView
import coil.ImageLoader
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.dispose
import coil.load
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.size.Precision
import com.example.R
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Ultra-lean Coil image loader tuned for 1GB RAM Android TV sticks:
 * - Adaptive MemoryCache (6% heap on low-RAM devices, 10% otherwise)
 * - Strict 96x96 decode cap so oversized TV logos never allocate multi-MB bitmaps
 * - Max 2 parallel bitmap decoders to prevent native OOM spikes
 * - trimMemory() support to keep ZenTV alive in background when external video players launch
 */
class TvImageLoader private constructor(context: Context) {

    private val imageLoader: ImageLoader
    private val okHttpClient: OkHttpClient

    init {
        val appContext = context.applicationContext
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true || (am?.memoryClass ?: 128) <= 128
        val memoryPercent = if (isLowRam) 0.06 else 0.10

        val dispatcher = Dispatcher().apply {
            maxRequests = if (isLowRam) 8 else 14
            maxRequestsPerHost = 4
        }

        okHttpClient = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(3, 20, TimeUnit.SECONDS))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    )
                    .build()
                chain.proceed(request)
            }
            .build()

        imageLoader = ImageLoader.Builder(appContext)
            .okHttpClient(okHttpClient)
            .bitmapFactoryMaxParallelism(2)
            .components {
                add(SvgDecoder.Factory())
            }
            .memoryCache {
                MemoryCache.Builder(appContext)
                    .maxSizePercent(memoryPercent)
                    .weakReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(appContext.cacheDir, "zentv_logo_cache"))
                    .maxSizeBytes(32L * 1024 * 1024)
                    .build()
            }
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .allowHardware(true)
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
            imageView.dispose()
            imageView.setImageResource(R.drawable.ic_tv_placeholder)
            return
        }

        imageView.load(url, imageLoader) {
            placeholder(R.drawable.ic_tv_placeholder)
            error(R.drawable.ic_tv_placeholder)
            size(96, 96)
            precision(Precision.INEXACT)
            allowHardware(true)
            allowRgb565(true)
        }
    }

    fun clear(imageView: ImageView) {
        imageView.dispose()
        imageView.setImageDrawable(null)
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            imageLoader.memoryCache?.clear()
            okHttpClient.connectionPool.evictAll()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            imageLoader.memoryCache?.trimMemory(level)
            okHttpClient.connectionPool.evictAll()
        }
    }
}
