package com.example.ui.util

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * TV-hardened GridLayoutManager:
 * - Allows natural vertical/horizontal scrolling inside the RecyclerView (even across 40k items).
 * - Blocks UP / DOWN / RIGHT from ever escaping to the sidebar or search bar.
 * - Pressing LEFT from the leftmost column (spanIndex == 0) always returns focus to the active sidebar tab.
 * - Pads focus scroll rects so adjacent row borders do not peek as hairline slivers at viewport edges.
 */
class TvGridLayoutManager(
    context: Context,
    spanCount: Int,
    private val sidebarTargetProvider: () -> View?,
    private val topBarTargetProvider: (() -> View?)? = null
) : GridLayoutManager(context, spanCount) {

    private val edgePaddingPx = (8 * context.resources.displayMetrics.density).toInt()

    init {
        isItemPrefetchEnabled = true
        initialPrefetchItemCount = 6
    }

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        val padded = Rect(
            rect.left,
            rect.top - edgePaddingPx,
            rect.right,
            rect.bottom + edgePaddingPx
        )
        return super.requestChildRectangleOnScreen(parent, child, padded, immediate, focusedChildVisible)
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val itemView = findContainingItemView(focused) ?: return super.onInterceptFocusSearch(focused, direction)
        val pos = getPosition(itemView)
        if (pos == RecyclerView.NO_POSITION) return focused

        val spanIndex = spanSizeLookup.getSpanIndex(pos, spanCount)

        when (direction) {
            View.FOCUS_UP -> {
                val currentGroup = spanSizeLookup.getSpanGroupIndex(pos, spanCount)
                if (currentGroup == 0) {
                    val topTarget = topBarTargetProvider?.invoke()
                    if (topTarget != null && topTarget.visibility == View.VISIBLE && topTarget.isFocusable) {
                        return topTarget
                    }
                }
                return null
            }

            View.FOCUS_LEFT -> {
                // If an inner child button (like Delete on a Playlist card) is focused, return to the card first.
                if (focused !== itemView) {
                    return itemView
                }
                if (spanIndex == 0) {
                    return sidebarTargetProvider() ?: focused
                }
                // Let FocusFinder / GridLayoutManager move left within the same row
                return null
            }

            View.FOCUS_RIGHT -> {
                if (focused === itemView) {
                    val currentGroup = spanSizeLookup.getSpanGroupIndex(pos, spanCount)
                    val nextPos = pos + 1
                    val hasNextInSameRow = nextPos < itemCount &&
                        spanSizeLookup.getSpanGroupIndex(nextPos, spanCount) == currentGroup
                    if (!hasNextInSameRow) {
                        // On rightmost edge of row: allow moving to an inner child (e.g. Delete button) if one exists,
                        // otherwise keep focus trapped inside the grid.
                        val innerNext = findNextFocusableChildRight(itemView, focused)
                        return innerNext ?: focused
                    }
                    return null
                }
                return focused
            }
        }
        return null
    }

    override fun onFocusSearchFailed(
        focused: View,
        focusDirection: Int,
        recycler: RecyclerView.Recycler,
        state: RecyclerView.State
    ): View? {
        val itemView = findContainingItemView(focused) ?: return focused
        val pos = getPosition(itemView)

        if (focusDirection == View.FOCUS_LEFT) {
            if (pos != RecyclerView.NO_POSITION && spanSizeLookup.getSpanIndex(pos, spanCount) == 0) {
                return sidebarTargetProvider() ?: focused
            }
            return focused
        }

        if (focusDirection == View.FOCUS_UP &&
            (pos == RecyclerView.NO_POSITION || spanSizeLookup.getSpanGroupIndex(pos, spanCount) == 0)
        ) {
            val topTarget = topBarTargetProvider?.invoke()
            if (topTarget != null && topTarget.visibility == View.VISIBLE && topTarget.isFocusable) {
                return topTarget
            }
            return focused
        }

        val next = super.onFocusSearchFailed(focused, focusDirection, recycler, state)
        if (next != null && findContainingItemView(next) != null) {
            return next
        }

        // Handle partial last row (e.g., pressing DOWN from col 2 when last row only has col 0)
        if (focusDirection == View.FOCUS_DOWN && pos != RecyclerView.NO_POSITION) {
            val currentGroup = spanSizeLookup.getSpanGroupIndex(pos, spanCount)
            var scan = pos + 1
            val maxScan = minOf(itemCount, pos + spanCount * 2 + 2)
            var lastFocusableInNextGroup: View? = null
            while (scan < maxScan) {
                val g = spanSizeLookup.getSpanGroupIndex(scan, spanCount)
                if (g > currentGroup + 1) {
                    break
                }
                if (g == currentGroup + 1) {
                    val candidate = findViewByPosition(scan)
                    if (candidate != null && candidate.isFocusable) {
                        lastFocusableInNextGroup = candidate
                    }
                }
                scan++
            }
            if (lastFocusableInNextGroup != null) {
                return lastFocusableInNextGroup
            }
        }

        // Never allow UP / DOWN / RIGHT to escape outside the RecyclerView into the sidebar or search bar
        return focused
    }

    private fun findNextFocusableChildRight(root: View, current: View): View? {
        if (root !is android.view.ViewGroup) return null
        val list = ArrayList<View>(4)
        root.addFocusables(list, View.FOCUS_RIGHT)
        for (v in list) {
            if (v !== current && v !== root && v.isFocusable && v.visibility == View.VISIBLE) {
                return v
            }
        }
        return null
    }
}

/**
 * TV-hardened single-column LinearLayoutManager for player list:
 * Keeps UP/DOWN/RIGHT inside the list and maps LEFT directly to the active sidebar tab.
 */
class TvLinearLayoutManager(
    context: Context,
    private val sidebarTargetProvider: () -> View?
) : LinearLayoutManager(context) {

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        findContainingItemView(focused) ?: return super.onInterceptFocusSearch(focused, direction)
        return when (direction) {
            View.FOCUS_LEFT -> sidebarTargetProvider() ?: focused
            View.FOCUS_RIGHT -> focused
            else -> null
        }
    }

    override fun onFocusSearchFailed(
        focused: View,
        focusDirection: Int,
        recycler: RecyclerView.Recycler,
        state: RecyclerView.State
    ): View? {
        if (focusDirection == View.FOCUS_LEFT) {
            return sidebarTargetProvider() ?: focused
        }
        val next = super.onFocusSearchFailed(focused, focusDirection, recycler, state)
        if (next != null && findContainingItemView(next) != null) {
            return next
        }
        return focused
    }
}
