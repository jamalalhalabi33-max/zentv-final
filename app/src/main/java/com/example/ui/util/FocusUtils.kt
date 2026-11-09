package com.example.ui.util

import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

object FocusUtils {

    /**
     * Applies tactile TV card focus with spring overshoot physics,
     * simulating physical weight and lift off the glass.
     */
    fun applyFocusHighlight(
        view: View,
        scale: Float = 1.04f,
        elevationDp: Float = 10f,
        duration: Long = 180L
    ) {
        val density = view.resources.displayMetrics.density
        val elevationPx = elevationDp * density

        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                v.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .translationZ(elevationPx)
                    .setDuration(duration)
                    .setInterpolator(OvershootInterpolator(1.35f))
                    .start()
            } else {
                v.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .translationZ(0f)
                    .setDuration(140L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    /**
     * Tactile touch/click squish effect for buttons and cards.
     */
    fun applyPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(0.97f)
                        .scaleY(0.97f)
                        .setDuration(80L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val targetScale = if (v.isFocused) 1.04f else 1.0f
                    v.animate()
                        .scaleX(targetScale)
                        .scaleY(targetScale)
                        .setDuration(140L)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
            }
            false
        }
    }

    /**
     * Joyful spring burst animation when a channel is starred/favorited.
     * Brings instant dopamine, character, and tactile celebration.
     */
    fun animateFavoriteStar(view: View) {
        view.scaleX = 0.4f
        view.scaleY = 0.4f
        view.rotation = -30f
        view.animate()
            .scaleX(1.4f)
            .scaleY(1.4f)
            .rotation(12f)
            .setDuration(160L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                view.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .rotation(0f)
                    .setDuration(180L)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .start()
            }
            .start()
    }
}
