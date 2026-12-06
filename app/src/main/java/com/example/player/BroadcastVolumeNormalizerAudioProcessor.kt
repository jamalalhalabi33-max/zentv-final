package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Broadcast wideband loudness normalizer + clean normal gain booster (`BaseAudioProcessor`).
 *
 * - Normalizes quiet, barely audible streams cleanly upward (up to ~+13 dB) while attenuating
 *   loud/blasting channels smoothly so volume stays consistent across Live TV, Movies, Shows, and Matches.
 * - Uses flat wideband linked gain across all channels of each frame (zero EQ / zero bass boost /
 *   zero frequency coloration) plus a transparent soft-knee peak limiter above 0.88 full scale
 *   to guarantee zero digital clipping.
 * - Preserves digital silence (samples remain 0) so [SilentAudioDetectorProcessor] and
 *   [SilentAudioWatchdog] continue operating accurately.
 */
@OptIn(UnstableApi::class)
class BroadcastVolumeNormalizerAudioProcessor : BaseAudioProcessor() {

    private var currentGain: Float = 1.0f
    private var smoothedRms: Float = TARGET_RMS
    private var hasObservedAudibleBlock: Boolean = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return when {
            inputAudioFormat.channelCount <= 0 -> AudioProcessor.AudioFormat.NOT_SET
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT -> inputAudioFormat
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val encoding = inputAudioFormat.encoding
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val bytesPerFrame = channels * bytesPerSample
        val frameCount = remaining / bytesPerFrame
        if (frameCount <= 0) return

        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        val startPos = inputBuffer.position()
        val inOrder = inputBuffer.order()

        val stats = measureBlockStats(
            buffer = inputBuffer,
            startPos = startPos,
            frameCount = frameCount,
            channels = channels,
            encoding = encoding,
            order = inOrder
        )

        val blockDurationSec = frameCount.toFloat() / sampleRate.toFloat()
        val targetGain = computeNextTargetGain(
            blockRms = stats.rms,
            blockPeak = stats.peak,
            blockDurationSec = blockDurationSec
        )

        val startGain = currentGain
        val outBuffer = replaceOutputBuffer(frameCount * bytesPerFrame).order(inOrder)

        if (encoding == C.ENCODING_PCM_16BIT) {
            processPcm16(
                inBuf = inputBuffer,
                outBuf = outBuffer,
                startPos = startPos,
                frameCount = frameCount,
                channels = channels,
                order = inOrder,
                startGain = startGain,
                endGain = targetGain
            )
        } else {
            processPcmFloat(
                inBuf = inputBuffer,
                outBuf = outBuffer,
                startPos = startPos,
                frameCount = frameCount,
                channels = channels,
                order = inOrder,
                startGain = startGain,
                endGain = targetGain
            )
        }

        currentGain = targetGain
        inputBuffer.position(startPos + frameCount * bytesPerFrame)
        outBuffer.flip()
    }

    override fun onFlush() {
        currentGain = 1.0f
        smoothedRms = TARGET_RMS
        hasObservedAudibleBlock = false
    }

    override fun onReset() {
        currentGain = 1.0f
        smoothedRms = TARGET_RMS
        hasObservedAudibleBlock = false
    }

    internal data class BlockStats(val rms: Float, val peak: Float)

    private fun measureBlockStats(
        buffer: ByteBuffer,
        startPos: Int,
        frameCount: Int,
        channels: Int,
        encoding: Int,
        order: ByteOrder
    ): BlockStats {
        var sumSq = 0.0
        var peak = 0f
        val totalSamples = frameCount * channels
        var idx = startPos

        if (encoding == C.ENCODING_PCM_16BIT) {
            val little = (order == ByteOrder.LITTLE_ENDIAN)
            for (s in 0 until totalSamples) {
                val b0 = buffer.get(idx).toInt()
                val b1 = buffer.get(idx + 1).toInt()
                val sampleInt = if (little) {
                    ((b1 shl 8) or (b0 and 0xFF)).toShort().toInt()
                } else {
                    ((b0 shl 8) or (b1 and 0xFF)).toShort().toInt()
                }
                val norm = sampleInt * INV_PCM16_SCALE
                val absNorm = abs(norm)
                if (absNorm > peak) peak = absNorm
                sumSq += norm * norm
                idx += 2
            }
        } else {
            val little = (order == ByteOrder.LITTLE_ENDIAN)
            for (s in 0 until totalSamples) {
                val sample = readFloatBits(buffer, idx, little)
                if (sample.isFinite()) {
                    val absS = abs(sample)
                    if (absS > peak) peak = absS
                    sumSq += sample * sample
                }
                idx += 4
            }
        }

        val rms = if (totalSamples > 0) sqrt(sumSq / totalSamples).toFloat() else 0f
        return BlockStats(rms = rms, peak = peak)
    }

    internal fun computeNextTargetGain(
        blockRms: Float,
        blockPeak: Float,
        blockDurationSec: Float
    ): Float {
        if (blockRms < SILENCE_RMS_THRESHOLD && blockPeak < SILENCE_PEAK_THRESHOLD) {
            // Do not boost noise floor or analog hum during quiet pauses; drift gently toward 1.0x
            val driftAlpha = 1f - exp((-blockDurationSec / SILENCE_DRIFT_TAU_SEC).toDouble()).toFloat()
            val settled = currentGain + (1.0f - currentGain) * driftAlpha
            return settled.coerceIn(MIN_GAIN, MAX_GAIN)
        }

        if (!hasObservedAudibleBlock) {
            smoothedRms = blockRms
            hasObservedAudibleBlock = true
        } else {
            val rmsTau = if (blockRms > smoothedRms) RMS_ATTACK_TAU_SEC else RMS_RELEASE_TAU_SEC
            val rmsAlpha = 1f - exp((-blockDurationSec / rmsTau).toDouble()).toFloat()
            smoothedRms += (blockRms - smoothedRms) * rmsAlpha
        }

        val effectiveRms = max(smoothedRms, 1e-4f)
        val rmsDesired = TARGET_RMS / effectiveRms

        // Keep peaks comfortably inside linear headroom whenever possible before soft limiter
        val peakHeadroomGain = if (blockPeak > 1e-5f) {
            PEAK_CEILING / blockPeak
        } else {
            MAX_GAIN
        }

        val desiredGain = minOf(rmsDesired, peakHeadroomGain).coerceIn(MIN_GAIN, MAX_GAIN)
        val gainTau = if (desiredGain < currentGain) GAIN_ATTACK_TAU_SEC else GAIN_RELEASE_TAU_SEC
        val gainAlpha = 1f - exp((-blockDurationSec / gainTau).toDouble()).toFloat()
        return (currentGain + (desiredGain - currentGain) * gainAlpha).coerceIn(MIN_GAIN, MAX_GAIN)
    }

    private fun processPcm16(
        inBuf: ByteBuffer,
        outBuf: ByteBuffer,
        startPos: Int,
        frameCount: Int,
        channels: Int,
        order: ByteOrder,
        startGain: Float,
        endGain: Float
    ) {
        val little = (order == ByteOrder.LITTLE_ENDIAN)
        val gainStep = if (frameCount > 1) (endGain - startGain) / frameCount else 0f
        var gain = startGain
        var idx = startPos

        for (f in 0 until frameCount) {
            for (c in 0 until channels) {
                val b0 = inBuf.get(idx).toInt()
                val b1 = inBuf.get(idx + 1).toInt()
                val rawInt = if (little) {
                    ((b1 shl 8) or (b0 and 0xFF)).toShort().toInt()
                } else {
                    ((b0 shl 8) or (b1 and 0xFF)).toShort().toInt()
                }
                val scaled = softLimitSample((rawInt * INV_PCM16_SCALE) * gain)
                val outInt = (scaled * PCM16_MAX_FLOAT).toInt().coerceIn(-32768, 32767)
                outBuf.putShort(outInt.toShort())
                idx += 2
            }
            gain += gainStep
        }
    }

    private fun processPcmFloat(
        inBuf: ByteBuffer,
        outBuf: ByteBuffer,
        startPos: Int,
        frameCount: Int,
        channels: Int,
        order: ByteOrder,
        startGain: Float,
        endGain: Float
    ) {
        val little = (order == ByteOrder.LITTLE_ENDIAN)
        val gainStep = if (frameCount > 1) (endGain - startGain) / frameCount else 0f
        var gain = startGain
        var idx = startPos

        for (f in 0 until frameCount) {
            for (c in 0 until channels) {
                val raw = readFloatBits(inBuf, idx, little)
                val safeRaw = if (raw.isFinite()) raw else 0f
                val scaled = softLimitSample(safeRaw * gain)
                outBuf.putFloat(scaled)
                idx += 4
            }
            gain += gainStep
        }
    }

    private fun readFloatBits(buf: ByteBuffer, idx: Int, little: Boolean): Float {
        val bits = if (little) {
            (buf.get(idx).toInt() and 0xFF) or
                ((buf.get(idx + 1).toInt() and 0xFF) shl 8) or
                ((buf.get(idx + 2).toInt() and 0xFF) shl 16) or
                ((buf.get(idx + 3).toInt() and 0xFF) shl 24)
        } else {
            ((buf.get(idx).toInt() and 0xFF) shl 24) or
                ((buf.get(idx + 1).toInt() and 0xFF) shl 16) or
                ((buf.get(idx + 2).toInt() and 0xFF) shl 8) or
                (buf.get(idx + 3).toInt() and 0xFF)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }

    companion object {
        // ~ -12.4 dBFS RMS target: crisp, loud broadcast dialogue without pushing device volume to 100%
        const val TARGET_RMS = 0.24f
        const val MIN_GAIN = 0.25f   // ~ -12.0 dB attenuation for overly hot/blasting channels
        const val MAX_GAIN = 4.50f   // ~ +13.1 dB clean normal boost for quiet channels

        private const val PEAK_CEILING = 0.90f
        private const val LIMITER_KNEE = 0.88f
        private const val LIMITER_HEADROOM = 0.11f // max peak = 0.88 + 0.11 = 0.99f

        private const val SILENCE_RMS_THRESHOLD = 0.0025f
        private const val SILENCE_PEAK_THRESHOLD = 0.010f
        private const val SILENCE_DRIFT_TAU_SEC = 1.6f

        private const val RMS_ATTACK_TAU_SEC = 0.08f
        private const val RMS_RELEASE_TAU_SEC = 0.22f
        private const val GAIN_ATTACK_TAU_SEC = 0.03f
        private const val GAIN_RELEASE_TAU_SEC = 0.22f

        private const val INV_PCM16_SCALE = 1.0f / 32768.0f
        private const val PCM16_MAX_FLOAT = 32767.0f

        /**
         * Transparent soft-knee limiter:
         * - Completely linear below [LIMITER_KNEE] (zero harmonic coloration on normal dialogue/music)
         * - Smooth hyperbolic saturation strictly bounded to [-0.99, +0.99] above [LIMITER_KNEE]
         */
        internal fun softLimitSample(x: Float): Float {
            val absX = abs(x)
            if (absX <= LIMITER_KNEE) return x
            val over = absX - LIMITER_KNEE
            val compressed = LIMITER_KNEE + LIMITER_HEADROOM * (over / (over + LIMITER_HEADROOM))
            return if (x >= 0f) compressed.coerceAtMost(0.99f) else (-compressed).coerceAtLeast(-0.99f)
        }
    }
}
