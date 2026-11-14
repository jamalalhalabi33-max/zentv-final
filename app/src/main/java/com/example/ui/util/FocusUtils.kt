package com.example.ui.util

import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

object FocusUtils {

    /**
     * Applies zero-allocation TV focus handling when scale == 1.0f (selector drawables handle the crisp gold highlight
     * with zero GPU elevation/shadow churn), and optional scaling when requested.
     */
    fun applyFocusHighlight(
        view: View,
        scale: Float = 1.0f,
        elevationDp: Float = 0f,
        duration: Long = 140L
    ) {
        if (scale == 1.0f && elevationDp == 0f) {
            view.onFocusChangeListener = null
            return
        }

        val density = view.resources.displayMetrics.density
        val elevationPx = elevationDp * density

        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                val anim = v.animate().translationZ(elevationPx).setDuration(duration)
                if (scale != 1.0f) {
                    anim.scaleX(scale).scaleY(scale).setInterpolator(OvershootInterpolator(1.1f))
                } else {
                    anim.setInterpolator(DecelerateInterpolator())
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
     * Joyful spring burst animation when a channel or category is starred/favorited.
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
