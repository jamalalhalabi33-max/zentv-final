package com.example.data.image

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
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * High-performance Coil singleton image pipeline optimized for 40,000+ channel scrolling:
 * - SVG + PNG/WebP/JPG decoding
 * - Browser User-Agent so CDNs/Cloudflare never reject logo requests with 403
 * - Bounded OkHttp Dispatcher to prevent socket congestion & frame drops on fast TV flings
 * - Hardware Bitmaps & automatic ViewHolder recycle request cancellation
 */
class TvImageLoader private constructor(context: Context) {

    private val imageLoader: ImageLoader

    init {
        val appContext = context.applicationContext

        val dispatcher = Dispatcher().apply {
            maxRequests = 20
            maxRequestsPerHost = 6
        }

        val okHttpClient = OkHttpClient.Builder()
            .dispatcher(dispatcher)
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
            .components {
                add(SvgDecoder.Factory())
            }
            .memoryCache {
                MemoryCache.Builder(appContext)
                    .maxSizePercent(0.18)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(appContext.cacheDir, "zentv_logo_cache"))
                    .maxSizeBytes(80L * 1024 * 1024)
                    .build()
            }
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .allowHardware(true)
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
            precision(Precision.INEXACT)
            allowHardware(true)
        }
    }
}
