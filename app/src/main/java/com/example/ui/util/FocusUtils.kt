package com.example.ui.util

import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

object FocusUtils {

    /**
     * Applies tactile TV card focus without overflowing container boundaries.
     * When scale is 1.0f, the card relies on the gold border state and elevation.
     */
    fun applyFocusHighlight(
        view: View,
        scale: Float = 1.0f,
        elevationDp: Float = 4f,
        duration: Long = 140L
    ) {
        val density = view.resources.displayMetrics.density
        val elevationPx = elevationDp * density

        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                val anim = v.animate().translationZ(elevationPx).setDuration(duration)
                if (scale != 1.0f) {
                    anim.scaleX(scale).scaleY(scale).setInterpolator(OvershootInterpolator(1.1f))
                } else {
                    anim.scaleX(1.0f).scaleY(1.0f).setInterpolator(DecelerateInterpolator())
                }
                anim.start()
            } else {
                v.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .translationZ(0f)
                    .setDuration(100L)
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
                        .scaleX(0.98f)
                        .scaleY(0.98f)
                        .setDuration(70L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(100L)
                        .setInterpolator(DecelerateInterpolator())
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
