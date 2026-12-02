package com.example.player

import android.app.Activity
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import kotlin.math.abs

class AutoFrameRateHelper(private val activity: Activity) {
    private val tag = "AutoFrameRateHelper"
    private var originalModeId: Int = 0
    private var lastAppliedFps: Float = -1f
    private var lastAppliedModeId: Int = -1

    init {
        originalModeId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            activity.window.attributes.preferredDisplayModeId
        } else {
            0
        }
    }

    fun applyFrameRate(frameRate: Float, surface: Surface? = null) {
        if (frameRate <= 0f) return

        // Avoid redundant surface/display mode switching on chunk refreshes when FPS hasn't changed
        if (lastAppliedFps > 0f && abs(frameRate - lastAppliedFps) < 0.1f) {
            return
        }
        lastAppliedFps = frameRate

        Log.d(tag, "Applying Auto Frame Rate for video fps: $frameRate")

        // API 30+ Surface-level frame rate hint aligned with MediaCodecVideoRenderer FIXED_SOURCE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface != null && surface.isValid) {
            try {
                surface.setFrameRate(
                    frameRate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                )
            } catch (e: Exception) {
                Log.w(tag, "Failed to set surface frame rate: ${e.message}")
            }
        }

        // Display Mode switching (for Android TV / Mi TV Stick on Android 6+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    activity.display
                } else {
                    @Suppress("DEPRECATION")
                    activity.windowManager.defaultDisplay
                } ?: return

                val currentMode = display.mode
                val supportedModes = display.supportedModes
                if (supportedModes.size <= 1) return

                val targetRefreshRates = when {
                    isClose(frameRate, 24f) || isClose(frameRate, 23.976f) -> listOf(24f, 23.976f, 48f, 120f)
                    isClose(frameRate, 25f) || isClose(frameRate, 50f) -> listOf(50f, 25f, 100f)
                    isClose(frameRate, 30f) || isClose(frameRate, 29.97f) || isClose(frameRate, 60f) || isClose(frameRate, 59.94f) -> listOf(60f, 59.94f, 120f)
                    else -> listOf(frameRate, frameRate * 2)
                }

                var bestMatch: Display.Mode? = null
                var minDiff = Float.MAX_VALUE

                for (targetRate in targetRefreshRates) {
                    for (mode in supportedModes) {
                        if (mode.physicalWidth == currentMode.physicalWidth &&
                            mode.physicalHeight == currentMode.physicalHeight
                        ) {
                            val diff = abs(mode.refreshRate - targetRate)
                            if (diff < 0.2f && diff < minDiff) {
                                minDiff = diff
                                bestMatch = mode
                            }
                        }
                    }
                    if (bestMatch != null) break
                }

                if (bestMatch != null &&
                    bestMatch.modeId != currentMode.modeId &&
                    bestMatch.modeId != lastAppliedModeId
                ) {
                    lastAppliedModeId = bestMatch.modeId
                    Log.d(tag, "Switching display mode to ${bestMatch.modeId} (${bestMatch.refreshRate}Hz)")
                    val params = activity.window.attributes
                    params.preferredDisplayModeId = bestMatch.modeId
                    activity.window.attributes = params
                }
            } catch (e: Exception) {
                Log.w(tag, "Error applying display mode: ${e.message}")
            }
        }
    }

    fun restore() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && lastAppliedModeId != -1) {
            try {
                val params = activity.window.attributes
                if (params.preferredDisplayModeId != originalModeId) {
                    params.preferredDisplayModeId = originalModeId
                    activity.window.attributes = params
                }
            } catch (e: Exception) {
                Log.w(tag, "Error restoring display mode: ${e.message}")
            }
        }
    }

    private fun isClose(a: Float, b: Float): Boolean {
        return abs(a - b) < 0.25f
    }
}
