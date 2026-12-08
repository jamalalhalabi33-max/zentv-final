package com.example.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.Loader
import java.io.FileNotFoundException
import kotlin.math.min

/**
 * Near-0ms live retry policy:
 * - Immediate 0ms retry on first transient IO/socket error, 80ms on second, then fail fast
 *   so ZeroStreamEngine / MatchExoPlayerEngine can immediately refresh the live URL or switch CDN mirrors
 *   instead of stalling 6+ seconds inside ExoPlayer's default exponential backoff.
 * - Fails instantaneously (C.TIME_UNSET) on non-retryable HTTP auth/missing errors (401/403/404/410)
 *   and parser errors so expired tokens or broken manifests trigger instant recovery.
 */
@OptIn(UnstableApi::class)
internal class LiveLoadErrorHandlingPolicy(
    private val maxRetries: Int = 2
) : DefaultLoadErrorHandlingPolicy(maxRetries) {

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = maxRetries

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val ex = loadErrorInfo.exception
        if (ex is ParserException ||
            ex is FileNotFoundException ||
            ex is HttpDataSource.CleartextNotPermittedException ||
            ex is Loader.UnexpectedLoaderException
        ) {
            return C.TIME_UNSET
        }
        if (ex is HttpDataSource.InvalidResponseCodeException &&
            NON_RETRYABLE_HTTP_CODES.contains(ex.responseCode)
        ) {
            return C.TIME_UNSET
        }
        return when (loadErrorInfo.errorCount) {
            1 -> 0L
            2 -> 80L
            else -> C.TIME_UNSET
        }
    }

    companion object {
        private val NON_RETRYABLE_HTTP_CODES = setOf(400, 401, 403, 404, 410, 451)
    }
}

/**
 * 64 KB non-blocking read-ahead DataSource wrapper for live streams.
 * Coalesces tiny TS/demuxer reads (e.g. 188B packets) from a reusable buffer without waiting
 * to fill the whole 64 KB buffer on startup, eliminating excess socket syscalls and GC churn
 * on low-end ARMv7a TVs and phones.
 */
@OptIn(UnstableApi::class)
internal class LiveBufferedDataSource(
    private val upstream: DataSource,
    bufferSizeBytes: Int = DEFAULT_BUFFER_SIZE_BYTES
) : DataSource {

    private val readAheadBuf = ByteArray(bufferSizeBytes)
    private var bufPos = 0
    private var bufLen = 0
    private var hitEof = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        bufPos = 0
        bufLen = 0
        hitEof = false
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0

        val buffered = bufLen - bufPos
        if (buffered > 0) {
            val toCopy = min(length, buffered)
            System.arraycopy(readAheadBuf, bufPos, buffer, offset, toCopy)
            bufPos += toCopy
            return toCopy
        }

        if (hitEof) return C.RESULT_END_OF_INPUT

        // Skip intermediate copy for large consumer buffers
        if (length >= readAheadBuf.size) {
            val directRead = upstream.read(buffer, offset, length)
            if (directRead == C.RESULT_END_OF_INPUT) {
                hitEof = true
            }
            return directRead
        }

        val filled = upstream.read(readAheadBuf, 0, readAheadBuf.size)
        if (filled == C.RESULT_END_OF_INPUT) {
            hitEof = true
            return C.RESULT_END_OF_INPUT
        }
        if (filled <= 0) return filled

        bufLen = filled
        val toCopy = min(length, filled)
        System.arraycopy(readAheadBuf, 0, buffer, offset, toCopy)
        bufPos = toCopy
        return toCopy
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        bufPos = 0
        bufLen = 0
        hitEof = false
        upstream.close()
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val bufferSizeBytes: Int = DEFAULT_BUFFER_SIZE_BYTES
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return LiveBufferedDataSource(upstreamFactory.createDataSource(), bufferSizeBytes)
        }
    }

    companion object {
        const val DEFAULT_BUFFER_SIZE_BYTES = 256 * 1024
    }
}

/**
 * Unstoppable progressive Live TV DataSource wrapper.
 * Emulates MAG / STB Emu Pro connection continuity: when an endless live HTTP `.ts` or
 * `/play/live.php` socket closes early (EOF / server keep-alive cutoff) or drops transiently
 * mid-playback, silently re-opens or regenerates a fresh `play_token` inline, realigns on an
 * MPEG-TS `0x47` 188-byte packet boundary, and streams bytes uninterrupted while ExoPlayer's
 * 12-30s forward buffer conceals the reconnect with zero visible pause or player restart.
 */
@OptIn(UnstableApi::class)
internal class ContinuousLiveDataSource(
    private val upstream: DataSource,
    private val liveSourceResolver: (() -> Pair<Uri, Map<String, String>>?)? = null,
    bufferSizeBytes: Int = LiveBufferedDataSource.DEFAULT_BUFFER_SIZE_BYTES,
    private val assumeContinuousLive: Boolean = false
) : DataSource {

    private val readAheadBuf = ByteArray(bufferSizeBytes)
    private var bufPos = 0
    private var bufLen = 0
    private var pendingPadBytes = 0
    private var closed = false
    private var isEndlessLive = false
    private var bytesStreamedTotal = 0L
    private var currentSpec: DataSpec? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        closed = false
        bufPos = 0
        bufLen = 0
        pendingPadBytes = 0
        bytesStreamedTotal = 0L
        currentSpec = dataSpec

        val length = upstream.open(dataSpec)
        isEndlessLive = classifyAsEndlessLive(
            spec = dataSpec,
            openedLength = length,
            responseHeaders = upstream.responseHeaders,
            assumeContinuousLive = assumeContinuousLive
        )
        return if (isEndlessLive && length > 0L) C.LENGTH_UNSET.toLong() else length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (closed) return C.RESULT_END_OF_INPUT

        if (pendingPadBytes > 0) {
            val padCopy = min(length, pendingPadBytes)
            java.util.Arrays.fill(buffer, offset, offset + padCopy, TS_STUFFING_BYTE)
            pendingPadBytes -= padCopy
            bytesStreamedTotal += padCopy
            return padCopy
        }

        val buffered = bufLen - bufPos
        if (buffered > 0) {
            val toCopy = min(length, buffered)
            System.arraycopy(readAheadBuf, bufPos, buffer, offset, toCopy)
            bufPos += toCopy
            bytesStreamedTotal += toCopy
            return toCopy
        }

        try {
            val n = if (length >= readAheadBuf.size) {
                upstream.read(buffer, offset, length)
            } else {
                val filled = upstream.read(readAheadBuf, 0, readAheadBuf.size)
                if (filled > 0) {
                    bufPos = 0
                    bufLen = filled
                    val toCopy = min(length, filled)
                    System.arraycopy(readAheadBuf, 0, buffer, offset, toCopy)
                    bufPos = toCopy
                    toCopy
                } else {
                    filled
                }
            }

            if (n > 0) {
                bytesStreamedTotal += n
                return n
            }

            if (n == C.RESULT_END_OF_INPUT && isEndlessLive && !closed) {
                val recovered = tryInlineReconnect(buffer, offset, length, forceTokenRefresh = false)
                if (recovered > 0) return recovered
            }
            return n
        } catch (ioe: java.io.IOException) {
            if (!isEndlessLive || closed ||
                ioe is HttpDataSource.CleartextNotPermittedException
            ) {
                throw ioe
            }
            val authOrGone = ioe is HttpDataSource.InvalidResponseCodeException &&
                NON_RETRYABLE_AUTH_CODES.contains(ioe.responseCode)
            if (bytesStreamedTotal > 0L || authOrGone || ioe is java.net.SocketTimeoutException || ioe is java.io.EOFException) {
                val recovered = tryInlineReconnect(buffer, offset, length, forceTokenRefresh = authOrGone)
                if (recovered > 0) return recovered
            }
            throw ioe
        }
    }

    private fun tryInlineReconnect(
        outBuffer: ByteArray,
        outOffset: Int,
        outLength: Int,
        forceTokenRefresh: Boolean
    ): Int {
        val baseSpec = currentSpec ?: return C.RESULT_END_OF_INPUT
        val baseUrlLower = baseSpec.uri.toString().lowercase()
        val urlLooksTokened = baseUrlLower.contains("play_token=") ||
            baseUrlLower.contains("token=") ||
            baseUrlLower.contains("hash=") ||
            baseUrlLower.contains("expires=") ||
            baseUrlLower.contains("/play/")

        for (attempt in 0 until MAX_INLINE_RECONNECTS) {
            if (closed) return C.RESULT_END_OF_INPUT
            runCatching { upstream.close() }

            val delayMs = when (attempt) {
                0 -> 0L
                1 -> 120L
                else -> 320L
            }
            if (delayMs > 0L) {
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return C.RESULT_END_OF_INPUT
                }
            }
            if (closed) return C.RESULT_END_OF_INPUT

            var targetUri = baseSpec.uri
            var targetHeaders = baseSpec.httpRequestHeaders
            val shouldResolveFresh = forceTokenRefresh || attempt >= 1 || urlLooksTokened
            if (shouldResolveFresh && liveSourceResolver != null) {
                val fresh = runCatching { liveSourceResolver?.invoke() }.getOrNull()
                if (fresh != null) {
                    targetUri = fresh.first
                    targetHeaders = if (fresh.second.isNotEmpty()) fresh.second else targetHeaders
                }
            }

            val reconnectSpec = DataSpec.Builder()
                .setUri(targetUri)
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .setHttpRequestHeaders(targetHeaders)
                .setFlags(baseSpec.flags)
                .build()
            currentSpec = reconnectSpec

            try {
                val rem = (bytesStreamedTotal % TS_PACKET_BYTES).toInt()
                val padNeeded = if (rem > 0) TS_PACKET_BYTES - rem else 0
                upstream.open(reconnectSpec)
                val filled = upstream.read(readAheadBuf, 0, readAheadBuf.size)
                if (filled > 0) {
                    val syncStart = findTsPacketSyncOffset(readAheadBuf, filled)
                    bufPos = syncStart
                    bufLen = filled
                    if (padNeeded > 0) {
                        val padCopy = min(outLength, padNeeded)
                        java.util.Arrays.fill(outBuffer, outOffset, outOffset + padCopy, TS_STUFFING_BYTE)
                        pendingPadBytes = padNeeded - padCopy
                        bytesStreamedTotal += padCopy
                        return padCopy
                    }
                    val available = bufLen - bufPos
                    if (available > 0) {
                        val toCopy = min(outLength, available)
                        System.arraycopy(readAheadBuf, bufPos, outBuffer, outOffset, toCopy)
                        bufPos += toCopy
                        bytesStreamedTotal += toCopy
                        return toCopy
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return C.RESULT_END_OF_INPUT
            } catch (_: java.io.IOException) {
                // Retry next attempt cleanly
            }
        }
        return C.RESULT_END_OF_INPUT
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closed = true
        bufPos = 0
        bufLen = 0
        pendingPadBytes = 0
        runCatching { upstream.close() }
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val liveSourceResolver: (() -> Pair<Uri, Map<String, String>>?)? = null,
        private val bufferSizeBytes: Int = LiveBufferedDataSource.DEFAULT_BUFFER_SIZE_BYTES,
        private val assumeContinuousLive: Boolean = false
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return ContinuousLiveDataSource(
                upstreamFactory.createDataSource(),
                liveSourceResolver,
                bufferSizeBytes,
                assumeContinuousLive
            )
        }
    }

    companion object {
        private const val MAX_INLINE_RECONNECTS = 3
        private const val TS_PACKET_BYTES = 188
        private const val TS_SYNC_BYTE = 0x47.toByte()
        private const val TS_STUFFING_BYTE = 0xFF.toByte()
        private const val MIN_BOUNDED_LENGTH_THRESHOLD = 32L * 1024L * 1024L
        private val NON_RETRYABLE_AUTH_CODES = setOf(401, 403, 410, 451)

        internal fun classifyAsEndlessLive(
            spec: DataSpec,
            openedLength: Long,
            responseHeaders: Map<String, List<String>>,
            assumeContinuousLive: Boolean = false
        ): Boolean {
            if (spec.position > 0L) return false
            if (spec.length != C.LENGTH_UNSET.toLong()) return false
            if (!assumeContinuousLive && openedLength > 0L && openedLength <= MIN_BOUNDED_LENGTH_THRESHOLD) return false

            val uriLower = spec.uri.toString().lowercase()
            if (uriLower.contains(".m3u8") ||
                uriLower.contains(".mpd") ||
                uriLower.contains(".key") ||
                uriLower.contains(".vtt") ||
                uriLower.contains(".srt") ||
                uriLower.contains(".mp4") ||
                uriLower.contains(".mkv")
            ) {
                return false
            }
            val ct = responseHeaders.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value?.firstOrNull()?.lowercase().orEmpty()
            if (ct.contains("mpegurl") ||
                ct.contains("dash+xml") ||
                ct.startsWith("text/") ||
                ct.contains("json")
            ) {
                return false
            }
            return true
        }

        internal fun findTsPacketSyncOffset(buffer: ByteArray, length: Int): Int {
            if (length <= TS_PACKET_BYTES) return 0
            val requireTripleSync = length >= TS_PACKET_BYTES * 3
            val tailSpan = if (requireTripleSync) TS_PACKET_BYTES * 2 else TS_PACKET_BYTES
            val searchLimit = min(length - tailSpan, TS_PACKET_BYTES * 2)
            for (i in 0 until searchLimit) {
                if (buffer[i] == TS_SYNC_BYTE &&
                    buffer[i + TS_PACKET_BYTES] == TS_SYNC_BYTE &&
                    (!requireTripleSync || buffer[i + TS_PACKET_BYTES * 2] == TS_SYNC_BYTE)
                ) {
                    return i
                }
            }
            return 0
        }
    }
}

