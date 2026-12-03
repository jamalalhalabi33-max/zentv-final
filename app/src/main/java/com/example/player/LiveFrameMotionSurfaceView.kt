package com.example.player

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.example.data.settings.LiveFrameMotionMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs

/**
 * Pure, lock-free timing math for 60Hz VSync frame blending & motion-compensated interpolation.
 * Guarantees C0 continuity across source frame arrivals, clean stall clamping to the last crisp frame,
 * and automatic passthrough for native >= 56fps streams.
 */
internal class LiveFramePhaseEstimator {

    companion object {
        const val DEFAULT_INTERVAL_NS = 33_333_333L // ~30fps baseline
        const val MIN_VALID_PTS_DELTA_NS = 10_000_000L // 100fps cap
        const val MAX_VALID_PTS_DELTA_NS = 85_000_000L // ~12fps floor
        const val HIGH_FPS_BYPASS_THRESHOLD_NS = 17_800_000L // >= ~56fps passes through natively
    }

    var estimatedSourceIntervalNs: Long = DEFAULT_INTERVAL_NS
        private set

    private var lastSourcePtsNs: Long = Long.MIN_VALUE
    private var lastArrivalNs: Long = 0L
    var currFrameArrivalNs: Long = 0L
        private set
    var frameCount: Int = 0
        private set

    fun onFrameArrived(sourcePtsNs: Long, arrivalElapsedNs: Long) {
        frameCount++
        val ptsDelta = if (sourcePtsNs > 0L && lastSourcePtsNs > 0L) {
            sourcePtsNs - lastSourcePtsNs
        } else {
            0L
        }
        val arrivalDelta = if (lastArrivalNs > 0L) {
            arrivalElapsedNs - lastArrivalNs
        } else {
            0L
        }

        val sampleDelta = when {
            ptsDelta in MIN_VALID_PTS_DELTA_NS..MAX_VALID_PTS_DELTA_NS -> ptsDelta
            arrivalDelta in MIN_VALID_PTS_DELTA_NS..MAX_VALID_PTS_DELTA_NS -> arrivalDelta
            else -> 0L
        }

        if (sampleDelta > 0L) {
            estimatedSourceIntervalNs = if (frameCount <= 2) {
                sampleDelta
            } else {
                (estimatedSourceIntervalNs * 7L + sampleDelta * 3L) / 10L
            }.coerceIn(MIN_VALID_PTS_DELTA_NS, MAX_VALID_PTS_DELTA_NS)
        }

        if (sourcePtsNs > 0L) {
            lastSourcePtsNs = sourcePtsNs
        }
        lastArrivalNs = arrivalElapsedNs
        currFrameArrivalNs = arrivalElapsedNs
    }

    fun shouldBypassForHighFps(): Boolean =
        frameCount >= 3 && estimatedSourceIntervalNs <= HIGH_FPS_BYPASS_THRESHOLD_NS

    fun computeAlpha(vsyncElapsedNs: Long): Float {
        if (frameCount < 2 || currFrameArrivalNs <= 0L || shouldBypassForHighFps()) {
            return 1.0f
        }
        val elapsed = (vsyncElapsedNs - currFrameArrivalNs).coerceAtLeast(0L)
        val interval = estimatedSourceIntervalNs.coerceAtLeast(1L)
        return (elapsed.toFloat() / interval.toFloat()).coerceIn(0f, 1f)
    }

    fun reset() {
        estimatedSourceIntervalNs = DEFAULT_INTERVAL_NS
        lastSourcePtsNs = Long.MIN_VALUE
        lastArrivalNs = 0L
        currFrameArrivalNs = 0L
        frameCount = 0
    }
}

/**
 * Lightweight OpenGL ES 2.0 SurfaceView for Live TV and Live Match streams.
 *
 * Supports two experimental modes (VOD is never routed here):
 * - FRAME_BLENDING: Blends consecutive decoded frames at 60Hz VSync: (1 - alpha) * F_{n-1} + alpha * F_n.
 * - FRAME_INTERPOLATION_60FPS: Performs bidirectional block-matching motion estimation (160x90) +
 *   bilateral spatial vector smoothing + bidirectional warped synthesis with occlusion guard and
 *   anti-ringing Contrast-Adaptive Sharpening so 24/25/30/40/50fps streams render at crisp 60fps
 *   without frame-blending ghosting or softness.
 *
 * Keeps the last GPU FBO frame visible cleanly across upstream reconnects (zero black screen).
 */
class LiveFrameMotionSurfaceView(
    context: Context,
    private val mode: LiveFrameMotionMode,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onFallbackToStandardSurface: (String) -> Unit
) : SurfaceView(context), SurfaceHolder.Callback {

    companion object {
        private const val TAG = "LiveMotionSurface"
        private const val MV_WIDTH = 160
        private const val MV_HEIGHT = 90
        private const val MAX_FBO_WIDTH = 1920
        private const val MAX_FBO_HEIGHT = 1080
    }

    private var renderThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var glWorker: GlMotionWorker? = null

    @Volatile
    private var released = false

    @Volatile
    private var fallbackTriggered = false

    var inputSurface: Surface? = null
        private set

    init {
        isClickable = false
        isFocusable = false
        holder.setKeepScreenOn(true)
        holder.setFormat(PixelFormat.OPAQUE)
        holder.addCallback(this)
    }

    fun setVideoSize(width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) return
        glHandler?.post {
            glWorker?.updateVideoSize(width, height)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (released) return
        startWorker(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) return
        glHandler?.post {
            glWorker?.updateViewport(width, height)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopWorker()
    }

    fun release() {
        if (released) return
        released = true
        stopWorker()
    }

    private fun startWorker(holder: SurfaceHolder) {
        stopWorker()
        if (released) return

        val thread = HandlerThread("ZenLiveMotionGL").apply { start() }
        val handler = Handler(thread.looper)
        val worker = GlMotionWorker(
            holder = holder,
            mode = mode,
            handler = handler,
            onDecoderSurfaceCreated = { surface ->
                inputSurface = surface
                if (!released) {
                    post {
                        if (!released) {
                            onSurfaceReady(surface)
                        }
                    }
                }
            },
            onFatalGlError = { reason ->
                if (!released && !fallbackTriggered) {
                    fallbackTriggered = true
                    post {
                        if (!released) {
                            onFallbackToStandardSurface(reason)
                        }
                    }
                }
            }
        )
        renderThread = thread
        glHandler = handler
        glWorker = worker
        handler.post { worker.initialize() }
    }

    private fun stopWorker() {
        val worker = glWorker
        val handler = glHandler
        val thread = renderThread
        glWorker = null
        glHandler = null
        renderThread = null
        inputSurface = null

        if (worker != null && handler != null && thread != null) {
            val done = Object()
            var finished = false
            val posted = handler.post {
                runCatching { worker.destroy() }
                synchronized(done) {
                    finished = true
                    done.notifyAll()
                }
            }
            if (posted) {
                synchronized(done) {
                    val deadline = SystemClock.uptimeMillis() + 350L
                    while (!finished) {
                        val remaining = deadline - SystemClock.uptimeMillis()
                        if (remaining <= 0L) break
                        runCatching { done.wait(remaining) }
                    }
                }
            }
            runCatching { thread.quitSafely() }
        }
    }

    private class GlMotionWorker(
        private val holder: SurfaceHolder,
        private val mode: LiveFrameMotionMode,
        private val handler: Handler,
        private val onDecoderSurfaceCreated: (Surface) -> Unit,
        private val onFatalGlError: (String) -> Unit
    ) : Choreographer.FrameCallback {

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var choreographer: Choreographer? = null

        private var oesTexId = 0
        private var surfaceTexture: SurfaceTexture? = null
        private var decoderSurface: Surface? = null

        private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
        private val quadBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                // x, y, u, v
                put(
                    floatArrayOf(
                        -1f, -1f, 0f, 0f,
                        1f, -1f, 1f, 0f,
                        -1f, 1f, 0f, 1f,
                        1f, 1f, 1f, 1f
                    )
                )
                position(0)
            }

        private var viewportW = 1280
        private var viewportH = 720
        private var videoW = 1280
        private var videoH = 720
        private var fboW = 0
        private var fboH = 0

        // Double-buffered decoded RGB frame textures & FBOs (index 0 and 1 ping-pong)
        private val frameTex = IntArray(2)
        private val frameFbo = IntArray(2)
        private var currIdx = 0
        private var prevIdx = 1

        // 160x90 Motion Vector field & bilaterally smoothed MV field
        private var mvRawTex = 0
        private var mvRawFbo = 0
        private var mvSmoothTex = 0
        private var mvSmoothFbo = 0

        // Programs & uniform locations
        private var progOesCopy = 0
        private var locOesStMatrix = -1
        private var locOesTex = -1

        private var progBlend = 0
        private var locBlendPrev = -1
        private var locBlendCurr = -1
        private var locBlendAlpha = -1

        private var progMotionEst = 0
        private var locEstPrev = -1
        private var locEstCurr = -1
        private var locEstAspect = -1

        private var progMvSmooth = 0
        private var locSmoothMv = -1
        private var locSmoothCurr = -1
        private var locSmoothStep = -1

        private var progInterp = 0
        private var locInterpPrev = -1
        private var locInterpCurr = -1
        private var locInterpMv = -1
        private var locInterpAlpha = -1
        private var locInterpTexel = -1

        private val phaseEstimator = LiveFramePhaseEstimator()
        private var destroyed = false
        private var pendingFrameAvailable = false
        private var vsyncScheduled = false

        fun initialize() {
            if (destroyed) return
            try {
                initEgl()
                initPrograms()

                val texOut = IntArray(1)
                GLES20.glGenTextures(1, texOut, 0)
                oesTexId = texOut[0]
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
                GLES20.glTexParameteri(
                    GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR
                )
                GLES20.glTexParameteri(
                    GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_LINEAR
                )
                GLES20.glTexParameteri(
                    GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE
                )
                GLES20.glTexParameteri(
                    GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE
                )
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

                val st = SurfaceTexture(oesTexId).apply {
                    setDefaultBufferSize(videoW, videoH)
                    setOnFrameAvailableListener({
                        if (!destroyed) {
                            pendingFrameAvailable = true
                            scheduleVsync()
                        }
                    }, handler)
                }
                surfaceTexture = st
                val surface = Surface(st)
                decoderSurface = surface

                val frame = holder.surfaceFrame
                if (frame != null && frame.width() > 0 && frame.height() > 0) {
                    viewportW = frame.width()
                    viewportH = frame.height()
                }
                ensureFbos(videoW, videoH)

                choreographer = Choreographer.getInstance()
                onDecoderSurfaceCreated(surface)
            } catch (t: Throwable) {
                Log.e(TAG, "GL initialization failed, falling back to standard surface: ${t.message}", t)
                destroy()
                onFatalGlError(t.message ?: "GL init failed")
            }
        }

        fun updateViewport(width: Int, height: Int) {
            if (destroyed) return
            viewportW = width.coerceAtLeast(1)
            viewportH = height.coerceAtLeast(1)
            ensureFbos(videoW, videoH)
            scheduleVsync()
        }

        fun updateVideoSize(width: Int, height: Int) {
            if (destroyed) return
            videoW = width.coerceAtLeast(16)
            videoH = height.coerceAtLeast(16)
            runCatching { surfaceTexture?.setDefaultBufferSize(videoW, videoH) }
            ensureFbos(videoW, videoH)
            scheduleVsync()
        }

        private fun scheduleVsync() {
            if (!destroyed && !vsyncScheduled) {
                vsyncScheduled = true
                choreographer?.postFrameCallback(this)
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            vsyncScheduled = false
            if (destroyed || eglDisplay === EGL14.EGL_NO_DISPLAY) return

            try {
                if (pendingFrameAvailable) {
                    pendingFrameAvailable = false
                    val st = surfaceTexture
                    if (st != null) {
                        st.updateTexImage()
                        st.getTransformMatrix(stMatrix)
                        val arrivalNs = SystemClock.elapsedRealtimeNanos()
                        val prevInterval = phaseEstimator.estimatedSourceIntervalNs
                        phaseEstimator.onFrameArrived(st.timestamp, arrivalNs)

                        // Ping-pong previous and current frame FBOs so prior frame remains untouched
                        val tmp = prevIdx
                        prevIdx = currIdx
                        currIdx = tmp

                        copyOesToCurrentFbo()

                        if (mode == LiveFrameMotionMode.FRAME_INTERPOLATION_60FPS &&
                            phaseEstimator.frameCount >= 2 &&
                            !phaseEstimator.shouldBypassForHighFps()
                        ) {
                            computeMotionVectors()
                        } else if (prevInterval <= 0L) {
                            // no-op
                        }
                    }
                }

                if (phaseEstimator.frameCount > 0) {
                    renderOutputFrame(SystemClock.elapsedRealtimeNanos())
                }

                // Keep 60Hz VSync running while interpolating within the current frame interval;
                // stop automatically once clamped at alpha == 1.0 during paused/stalled streams to save battery/CPU
                if (phaseEstimator.frameCount >= 2 &&
                    !phaseEstimator.shouldBypassForHighFps() &&
                    phaseEstimator.computeAlpha(SystemClock.elapsedRealtimeNanos()) < 1.0f
                ) {
                    scheduleVsync()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "GL frame render warning: ${t.message}")
            }
        }

        private fun copyOesToCurrentFbo() {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frameFbo[currIdx])
            GLES20.glViewport(0, 0, fboW, fboH)
            GLES20.glUseProgram(progOesCopy)
            bindQuadAttributes(progOesCopy)
            GLES20.glUniformMatrix4fv(locOesStMatrix, 1, false, stMatrix, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniform1i(locOesTex, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        private fun computeMotionVectors() {
            // Pass 1A: Bidirectional diamond block matching -> 160x90 mvRawTex
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, mvRawFbo)
            GLES20.glViewport(0, 0, MV_WIDTH, MV_HEIGHT)
            GLES20.glUseProgram(progMotionEst)
            bindQuadAttributes(progMotionEst)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[prevIdx])
            GLES20.glUniform1i(locEstPrev, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[currIdx])
            GLES20.glUniform1i(locEstCurr, 1)
            GLES20.glUniform1f(locEstAspect, fboW.toFloat() / fboH.coerceAtLeast(1).toFloat())
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            // Pass 1B: Bilateral edge-aware spatial smoothing -> 160x90 mvSmoothTex
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, mvSmoothFbo)
            GLES20.glViewport(0, 0, MV_WIDTH, MV_HEIGHT)
            GLES20.glUseProgram(progMvSmooth)
            bindQuadAttributes(progMvSmooth)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mvRawTex)
            GLES20.glUniform1i(locSmoothMv, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[currIdx])
            GLES20.glUniform1i(locSmoothCurr, 1)
            GLES20.glUniform2f(locSmoothStep, 1f / MV_WIDTH.toFloat(), 1f / MV_HEIGHT.toFloat())
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        private fun renderOutputFrame(nowNs: Long) {
            val alpha = phaseEstimator.computeAlpha(nowNs)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, viewportW, viewportH)

            if (mode == LiveFrameMotionMode.FRAME_INTERPOLATION_60FPS &&
                phaseEstimator.frameCount >= 2 &&
                !phaseEstimator.shouldBypassForHighFps()
            ) {
                GLES20.glUseProgram(progInterp)
                bindQuadAttributes(progInterp)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[prevIdx])
                GLES20.glUniform1i(locInterpPrev, 0)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[currIdx])
                GLES20.glUniform1i(locInterpCurr, 1)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mvSmoothTex)
                GLES20.glUniform1i(locInterpMv, 2)
                GLES20.glUniform1f(locInterpAlpha, alpha)
                GLES20.glUniform2f(locInterpTexel, 1f / fboW.toFloat(), 1f / fboH.toFloat())
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            } else {
                GLES20.glUseProgram(progBlend)
                bindQuadAttributes(progBlend)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[prevIdx])
                GLES20.glUniform1i(locBlendPrev, 0)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex[currIdx])
                GLES20.glUniform1i(locBlendCurr, 1)
                GLES20.glUniform1f(locBlendAlpha, alpha)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }

            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        private fun bindQuadAttributes(program: Int) {
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aTex = GLES20.glGetAttribLocation(program, "aTexCoord")
            quadBuffer.position(0)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            GLES20.glEnableVertexAttribArray(aPos)
            quadBuffer.position(2)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            GLES20.glEnableVertexAttribArray(aTex)
        }

        private fun ensureFbos(targetW: Int, targetH: Int) {
            val clampedW = targetW.coerceIn(64, minOf(MAX_FBO_WIDTH, viewportW.coerceAtLeast(targetW).coerceAtMost(MAX_FBO_WIDTH)))
            val clampedH = targetH.coerceIn(64, minOf(MAX_FBO_HEIGHT, viewportH.coerceAtLeast(targetH).coerceAtMost(MAX_FBO_HEIGHT)))
            if (clampedW == fboW && clampedH == fboH && frameFbo[0] != 0) return

            deleteFbos()
            fboW = clampedW
            fboH = clampedH

            GLES20.glGenTextures(2, frameTex, 0)
            GLES20.glGenFramebuffers(2, frameFbo, 0)
            for (i in 0..1) {
                initRgbTextureAndFbo(frameTex[i], frameFbo[i], fboW, fboH)
            }

            if (mode == LiveFrameMotionMode.FRAME_INTERPOLATION_60FPS) {
                val mvTex = IntArray(2)
                val mvFbo = IntArray(2)
                GLES20.glGenTextures(2, mvTex, 0)
                GLES20.glGenFramebuffers(2, mvFbo, 0)
                mvRawTex = mvTex[0]
                mvSmoothTex = mvTex[1]
                mvRawFbo = mvFbo[0]
                mvSmoothFbo = mvFbo[1]
                initRgbTextureAndFbo(mvRawTex, mvRawFbo, MV_WIDTH, MV_HEIGHT)
                initRgbTextureAndFbo(mvSmoothTex, mvSmoothFbo, MV_WIDTH, MV_HEIGHT)
            }
        }

        private fun initRgbTextureAndFbo(texId: Int, fboId: Int, width: Int, height: Int) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                width,
                height,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                texId,
                0
            )
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }

        private fun initEgl() {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display === EGL14.EGL_NO_DISPLAY) {
                throw IllegalStateException("No EGL display")
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                throw IllegalStateException("eglInitialize failed")
            }
            eglDisplay = display

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0) ||
                configs[0] == null
            ) {
                throw IllegalStateException("eglChooseConfig failed")
            }

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (ctx === EGL14.EGL_NO_CONTEXT) {
                throw IllegalStateException("eglCreateContext failed")
            }
            eglContext = ctx

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            val surface = EGL14.eglCreateWindowSurface(display, configs[0], holder.surface, surfAttribs, 0)
            if (surface === EGL14.EGL_NO_SURFACE) {
                throw IllegalStateException("eglCreateWindowSurface failed")
            }
            eglSurface = surface

            if (!EGL14.eglMakeCurrent(display, surface, surface, ctx)) {
                throw IllegalStateException("eglMakeCurrent failed")
            }
            EGL14.eglSwapInterval(display, 1)
        }

        private fun initPrograms() {
            progOesCopy = buildProgram(VERTEX_OES_SHADER, FRAG_OES_COPY)
            locOesStMatrix = GLES20.glGetUniformLocation(progOesCopy, "uStMatrix")
            locOesTex = GLES20.glGetUniformLocation(progOesCopy, "uOesTex")

            progBlend = buildProgram(VERTEX_STD_SHADER, FRAG_FRAME_BLEND)
            locBlendPrev = GLES20.glGetUniformLocation(progBlend, "uPrevTex")
            locBlendCurr = GLES20.glGetUniformLocation(progBlend, "uCurrTex")
            locBlendAlpha = GLES20.glGetUniformLocation(progBlend, "uAlpha")

            if (mode == LiveFrameMotionMode.FRAME_INTERPOLATION_60FPS) {
                progMotionEst = buildProgram(VERTEX_STD_SHADER, FRAG_MOTION_ESTIMATE)
                locEstPrev = GLES20.glGetUniformLocation(progMotionEst, "uPrevTex")
                locEstCurr = GLES20.glGetUniformLocation(progMotionEst, "uCurrTex")
                locEstAspect = GLES20.glGetUniformLocation(progMotionEst, "uAspect")

                progMvSmooth = buildProgram(VERTEX_STD_SHADER, FRAG_MV_BILATERAL_SMOOTH)
                locSmoothMv = GLES20.glGetUniformLocation(progMvSmooth, "uMvTex")
                locSmoothCurr = GLES20.glGetUniformLocation(progMvSmooth, "uCurrTex")
                locSmoothStep = GLES20.glGetUniformLocation(progMvSmooth, "uStep")

                progInterp = buildProgram(VERTEX_STD_SHADER, FRAG_MOTION_INTERPOLATE_SHARP)
                locInterpPrev = GLES20.glGetUniformLocation(progInterp, "uPrevTex")
                locInterpCurr = GLES20.glGetUniformLocation(progInterp, "uCurrTex")
                locInterpMv = GLES20.glGetUniformLocation(progInterp, "uMvTex")
                locInterpAlpha = GLES20.glGetUniformLocation(progInterp, "uAlpha")
                locInterpTexel = GLES20.glGetUniformLocation(progInterp, "uTexel")
            }
        }

        private fun buildProgram(vsSource: String, fsSource: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            if (linkStatus[0] == 0) {
                val err = GLES20.glGetProgramInfoLog(prog)
                GLES20.glDeleteProgram(prog)
                throw IllegalStateException("Program link error: $err")
            }
            return prog
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val err = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Shader compile error: $err")
            }
            return shader
        }

        private fun deleteFbos() {
            if (frameFbo[0] != 0 || frameFbo[1] != 0) {
                GLES20.glDeleteFramebuffers(2, frameFbo, 0)
                GLES20.glDeleteTextures(2, frameTex, 0)
                frameFbo[0] = 0
                frameFbo[1] = 0
                frameTex[0] = 0
                frameTex[1] = 0
            }
            if (mvRawFbo != 0 || mvSmoothFbo != 0) {
                GLES20.glDeleteFramebuffers(2, intArrayOf(mvRawFbo, mvSmoothFbo), 0)
                GLES20.glDeleteTextures(2, intArrayOf(mvRawTex, mvSmoothTex), 0)
                mvRawFbo = 0
                mvSmoothFbo = 0
                mvRawTex = 0
                mvSmoothTex = 0
            }
            fboW = 0
            fboH = 0
        }

        fun destroy() {
            if (destroyed) return
            destroyed = true
            vsyncScheduled = false
            choreographer?.removeFrameCallback(this)
            choreographer = null

            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.release() }
            decoderSurface = null
            surfaceTexture = null
            phaseEstimator.reset()

            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                    deleteFbos()
                    if (oesTexId != 0) {
                        GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
                        oesTexId = 0
                    }
                    intArrayOf(progOesCopy, progBlend, progMotionEst, progMvSmooth, progInterp).forEach { p ->
                        if (p != 0) GLES20.glDeleteProgram(p)
                    }
                    progOesCopy = 0
                    progBlend = 0
                    progMotionEst = 0
                    progMvSmooth = 0
                    progInterp = 0
                    EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT
                    )
                    if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                    if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                    EGL14.eglTerminate(eglDisplay)
                }
            }
            eglSurface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }
}

private const val VERTEX_OES_SHADER = """
    attribute vec4 aPos;
    attribute vec2 aTexCoord;
    uniform mat4 uStMatrix;
    varying vec2 vTexCoord;
    void main() {
        gl_Position = aPos;
        vTexCoord = (uStMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    }
"""

private const val VERTEX_STD_SHADER = """
    attribute vec4 aPos;
    attribute vec2 aTexCoord;
    varying vec2 vTexCoord;
    void main() {
        gl_Position = aPos;
        vTexCoord = aTexCoord;
    }
"""

private const val FRAG_OES_COPY = """
    #extension GL_OES_EGL_image_external : require
    precision mediump float;
    varying vec2 vTexCoord;
    uniform samplerExternalOES uOesTex;
    void main() {
        gl_FragColor = texture2D(uOesTex, vTexCoord);
    }
"""

private const val FRAG_FRAME_BLEND = """
    precision mediump float;
    varying vec2 vTexCoord;
    uniform sampler2D uPrevTex;
    uniform sampler2D uCurrTex;
    uniform float uAlpha;
    void main() {
        vec4 prevCol = texture2D(uPrevTex, vTexCoord);
        vec4 currCol = texture2D(uCurrTex, vTexCoord);
        gl_FragColor = mix(prevCol, currCol, uAlpha);
    }
"""

/**
 * Bidirectional symmetric block-matching optical flow at 160x90 resolution.
 * Encodes motion vector (vx, vy) into RG (centered at 0.5, range [-MAX_MV..+MAX_MV])
 * and match confidence into B so occlusion/scene-cut pixels never smear.
 */
private const val FRAG_MOTION_ESTIMATE = """
    precision mediump float;
    varying vec2 vTexCoord;
    uniform sampler2D uPrevTex;
    uniform sampler2D uCurrTex;
    uniform float uAspect;

    const float MAX_MV = 0.065;
    const vec3 LUMA = vec3(0.299, 0.587, 0.114);

    float sampleLumaPrev(vec2 uv) {
        return dot(texture2D(uPrevTex, clamp(uv, 0.0, 1.0)).rgb, LUMA);
    }

    float sampleLumaCurr(vec2 uv) {
        return dot(texture2D(uCurrTex, clamp(uv, 0.0, 1.0)).rgb, LUMA);
    }

    float sadSym(vec2 uv, vec2 v, float px, float py) {
        vec2 pUV = uv - v * 0.5;
        vec2 cUV = uv + v * 0.5;
        float e = 0.0;
        e += abs(sampleLumaCurr(cUV) - sampleLumaPrev(pUV));
        e += abs(sampleLumaCurr(cUV + vec2(px, 0.0)) - sampleLumaPrev(pUV + vec2(px, 0.0)));
        e += abs(sampleLumaCurr(cUV - vec2(px, 0.0)) - sampleLumaPrev(pUV - vec2(px, 0.0)));
        e += abs(sampleLumaCurr(cUV + vec2(0.0, py)) - sampleLumaPrev(pUV + vec2(0.0, py)));
        e += abs(sampleLumaCurr(cUV - vec2(0.0, py)) - sampleLumaPrev(pUV - vec2(0.0, py)));
        return e * 0.2;
    }

    void main() {
        float px = 0.0055;
        float py = px * uAspect;

        float zeroErr = sadSym(vTexCoord, vec2(0.0), px, py);
        // Slightly bias static lock so flat sky/pitch/HUD never hunts noise
        vec2 bestV = vec2(0.0);
        float bestErr = max(0.0, zeroErr - 0.010);

        // Stage 1: Coarse 8-direction + outer horizontal pan ring
        float rx = 0.022;
        float ry = rx * uAspect;
        for (int i = 0; i < 8; i++) {
            vec2 dir;
            if (i == 0) dir = vec2(rx, 0.0);
            else if (i == 1) dir = vec2(-rx, 0.0);
            else if (i == 2) dir = vec2(0.0, ry);
            else if (i == 3) dir = vec2(0.0, -ry);
            else if (i == 4) dir = vec2(rx * 0.72, ry * 0.72);
            else if (i == 5) dir = vec2(-rx * 0.72, ry * 0.72);
            else if (i == 6) dir = vec2(rx * 0.72, -ry * 0.72);
            else dir = vec2(-rx * 0.72, -ry * 0.72);

            float e = sadSym(vTexCoord, dir, px, py);
            if (e < bestErr) {
                bestErr = e;
                bestV = dir;
            }
        }

        // Fast horizontal camera pan candidates (common in live sports)
        vec2 panR = vec2(0.048, 0.0);
        float ePanR = sadSym(vTexCoord, panR, px, py);
        if (ePanR < bestErr) { bestErr = ePanR; bestV = panR; }
        vec2 panL = vec2(-0.048, 0.0);
        float ePanL = sadSym(vTexCoord, panL, px, py);
        if (ePanL < bestErr) { bestErr = ePanL; bestV = panL; }

        // Stage 2: Medium refinement cross around bestV
        float r2x = 0.009;
        float r2y = r2x * uAspect;
        for (int i = 0; i < 4; i++) {
            vec2 d2;
            if (i == 0) d2 = bestV + vec2(r2x, 0.0);
            else if (i == 1) d2 = bestV - vec2(r2x, 0.0);
            else if (i == 2) d2 = bestV + vec2(0.0, r2y);
            else d2 = bestV - vec2(0.0, r2y);
            float e = sadSym(vTexCoord, d2, px, py);
            if (e < bestErr) {
                bestErr = e;
                bestV = d2;
            }
        }

        // Stage 3: Sub-block fine refinement cross
        float r3x = 0.0032;
        float r3y = r3x * uAspect;
        for (int i = 0; i < 4; i++) {
            vec2 d3;
            if (i == 0) d3 = bestV + vec2(r3x, 0.0);
            else if (i == 1) d3 = bestV - vec2(r3x, 0.0);
            else if (i == 2) d3 = bestV + vec2(0.0, r3y);
            else d3 = bestV - vec2(0.0, r3y);
            float e = sadSym(vTexCoord, d3, px, py);
            if (e < bestErr) {
                bestErr = e;
                bestV = d3;
            }
        }

        // Scene-cut / occlusion confidence guard
        float conf = 1.0 - smoothstep(0.05, 0.19, bestErr);
        if (zeroErr > 0.24 && bestErr > 0.16) {
            bestV = vec2(0.0);
            conf = 0.0;
        }

        vec2 enc = clamp(bestV / (2.0 * MAX_MV) + 0.5, 0.0, 1.0);
        gl_FragColor = vec4(enc.x, enc.y, conf, 1.0);
    }
"""

/**
 * Bilateral edge-aware 5-tap smoother on the 160x90 vector grid so foreground motion
 * does not bleed across sharp object edges onto static backgrounds.
 */
private const val FRAG_MV_BILATERAL_SMOOTH = """
    precision mediump float;
    varying vec2 vTexCoord;
    uniform sampler2D uMvTex;
    uniform sampler2D uCurrTex;
    uniform vec2 uStep;

    const vec3 LUMA = vec3(0.299, 0.587, 0.114);

    void main() {
        float cLuma = dot(texture2D(uCurrTex, vTexCoord).rgb, LUMA);
        vec4 cMv = texture2D(uMvTex, vTexCoord);

        vec2 sumV = cMv.xy * (cMv.z + 0.05);
        float sumW = cMv.z + 0.05;
        float sumConf = cMv.z;

        for (int i = 0; i < 4; i++) {
            vec2 off;
            if (i == 0) off = vec2(uStep.x, 0.0);
            else if (i == 1) off = vec2(-uStep.x, 0.0);
            else if (i == 2) off = vec2(0.0, uStep.y);
            else off = vec2(0.0, -uStep.y);

            vec2 nUV = clamp(vTexCoord + off, 0.0, 1.0);
            vec4 nMv = texture2D(uMvTex, nUV);
            float nLuma = dot(texture2D(uCurrTex, nUV).rgb, LUMA);
            float edgeW = exp(-abs(cLuma - nLuma) * 14.0);
            float w = edgeW * (nMv.z + 0.05);
            sumV += nMv.xy * w;
            sumW += w;
            sumConf += nMv.z;
        }

        vec2 finalMv = sumV / max(sumW, 0.001);
        float finalConf = clamp(sumConf * 0.2, 0.0, 1.0);
        gl_FragColor = vec4(finalMv.x, finalMv.y, finalConf, 1.0);
    }
"""

/**
 * Output synthesis: Bidirectional motion-compensated warp + occlusion fallback +
 * anti-ringing Contrast-Adaptive Sharpening (CAS) so interpolated 60fps frames remain
 * sharp without double-ghosting or bilinear softness.
 */
private const val FRAG_MOTION_INTERPOLATE_SHARP = """
    precision mediump float;
    varying vec2 vTexCoord;
    uniform sampler2D uPrevTex;
    uniform sampler2D uCurrTex;
    uniform sampler2D uMvTex;
    uniform float uAlpha;
    uniform vec2 uTexel;

    const float MAX_MV = 0.065;

    void main() {
        // Exact source alignment: return pure native frame with zero filtering
        if (uAlpha >= 0.995) {
            gl_FragColor = texture2D(uCurrTex, vTexCoord);
            return;
        }
        if (uAlpha <= 0.005) {
            gl_FragColor = texture2D(uPrevTex, vTexCoord);
            return;
        }

        vec4 mvSample = texture2D(uMvTex, vTexCoord);
        vec2 v = (mvSample.xy - 0.5) * (2.0 * MAX_MV);
        float conf = mvSample.z;
        vec2 activeV = v * conf;

        vec2 uvPrev = clamp(vTexCoord - activeV * uAlpha, 0.0, 1.0);
        vec2 uvCurr = clamp(vTexCoord + activeV * (1.0 - uAlpha), 0.0, 1.0);

        vec3 wPrev = texture2D(uPrevTex, uvPrev).rgb;
        vec3 wCurr = texture2D(uCurrTex, uvCurr).rgb;

        // Photometric agreement & disocclusion fallback:
        // When warped endpoints diverge strongly, pick nearest unoccluded frame instead of ghosting.
        float diff = length(wPrev - wCurr);
        float occlFactor = smoothstep(0.08, 0.24, diff);
        vec3 baseInterp = mix(wPrev, wCurr, uAlpha);
        vec3 nearestCrisp = (uAlpha < 0.5) ? wPrev : wCurr;
        vec3 color = mix(baseInterp, nearestCrisp, occlFactor * 0.85);

        // Contrast-Adaptive anti-ringing sharpening (strongest at midpoint alpha=0.5 where bilinear fetch softens detail)
        float midWeight = 4.0 * uAlpha * (1.0 - uAlpha);
        vec3 n1 = texture2D(uCurrTex, clamp(uvCurr + vec2(uTexel.x, 0.0), 0.0, 1.0)).rgb;
        vec3 n2 = texture2D(uCurrTex, clamp(uvCurr - vec2(uTexel.x, 0.0), 0.0, 1.0)).rgb;
        vec3 n3 = texture2D(uCurrTex, clamp(uvCurr + vec2(0.0, uTexel.y), 0.0, 1.0)).rgb;
        vec3 n4 = texture2D(uCurrTex, clamp(uvCurr - vec2(0.0, uTexel.y), 0.0, 1.0)).rgb;

        vec3 blurNeighbors = 0.25 * (n1 + n2 + n3 + n4);
        vec3 detail = color - blurNeighbors;
        vec3 minN = min(min(wCurr, wPrev), min(min(n1, n2), min(n3, n4)));
        vec3 maxN = max(max(wCurr, wPrev), max(max(n1, n2), max(n3, n4)));

        // Adaptive sharpness boost clamped strictly within local neighborhood extrema (zero haloing)
        vec3 sharpened = clamp(color + detail * (0.48 * midWeight), minN, maxN);
        gl_FragColor = vec4(sharpened, 1.0);
    }
"""
