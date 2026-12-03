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

    private val edgePaddingPx = (14 * context.resources.displayMetrics.density).toInt()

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
        return TvFocusScrollHelper.scrollChildIntoViewSync(
            layoutManager = this,
            parent = parent,
            child = child,
            edgePaddingPx = edgePaddingPx
        )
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
        if (next != null) {
            val nextItem = findContainingItemView(next)
            if (nextItem != null && (next.isFocusable || hasFocusableChild(nextItem))) {
                return next
            }
        }

        // Scan further ahead/behind when unfocusable headers or disabled match cards block the next row
        if (pos != RecyclerView.NO_POSITION && (focusDirection == View.FOCUS_DOWN || focusDirection == View.FOCUS_UP)) {
            val currentGroup = spanSizeLookup.getSpanGroupIndex(pos, spanCount)
            val currentSpanIndex = spanSizeLookup.getSpanIndex(pos, spanCount)
            val step = if (focusDirection == View.FOCUS_DOWN) 1 else -1
            val limit = minOf(spanCount * 12, itemCount)
            var offset = 1
            var targetGroup = -1
            var bestCandidate: View? = null
            while (offset <= limit) {
                val scan = pos + offset * step
                if (scan !in 0 until itemCount) break
                val g = spanSizeLookup.getSpanGroupIndex(scan, spanCount)
                if ((step > 0 && g > currentGroup) || (step < 0 && g < currentGroup)) {
                    if (targetGroup != -1 && g != targetGroup) break
                    val candidate = findViewByPosition(scan)
                    val focusTarget = candidate?.let { findFocusableInItem(it) }
                    if (focusTarget != null) {
                        if (targetGroup == -1) {
                            targetGroup = g
                        }
                        bestCandidate = focusTarget
                        val candidateSpan = spanSizeLookup.getSpanIndex(scan, spanCount)
                        if (candidateSpan == currentSpanIndex) {
                            return focusTarget
                        }
                    }
                }
                offset++
            }
            if (bestCandidate != null) {
                return bestCandidate
            }
        }

        // Never allow UP / DOWN / RIGHT to escape outside the RecyclerView into the sidebar or search bar
        return focused
    }

    private fun hasFocusableChild(root: View): Boolean = findFocusableInItem(root) != null

    private fun findFocusableInItem(item: View): View? {
        if (item.visibility != View.VISIBLE) return null
        if (item.isFocusable) return item
        if (item is android.view.ViewGroup) {
            for (i in 0 until item.childCount) {
                val found = findFocusableInItem(item.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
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
 * Keeps UP/DOWN/RIGHT inside the list, maps LEFT directly to the active sidebar tab,
 * and scrolls synchronously so fast DPAD presses never drift focus off-screen.
 */
class TvLinearLayoutManager(
    context: Context,
    private val sidebarTargetProvider: () -> View?
) : LinearLayoutManager(context) {

    private val edgePaddingPx = (14 * context.resources.displayMetrics.density).toInt()

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        return TvFocusScrollHelper.scrollChildIntoViewSync(
            layoutManager = this,
            parent = parent,
            child = child,
            edgePaddingPx = edgePaddingPx
        )
    }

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

internal object TvFocusScrollHelper {
    fun scrollChildIntoViewSync(
        layoutManager: RecyclerView.LayoutManager,
        parent: RecyclerView,
        child: View,
        edgePaddingPx: Int
    ): Boolean {
        val parentWidth = parent.width
        val parentHeight = parent.height
        if (parentWidth <= 0 || parentHeight <= 0) return false

        val parentTop = parent.paddingTop
        val parentBottom = parentHeight - parent.paddingBottom
        val parentLeft = parent.paddingLeft
        val parentRight = parentWidth - parent.paddingRight
        val availHeight = (parentBottom - parentTop).coerceAtLeast(1)
        val availWidth = (parentRight - parentLeft).coerceAtLeast(1)

        val hasRvLp = child.layoutParams is RecyclerView.LayoutParams
        val childTop = if (hasRvLp) layoutManager.getDecoratedTop(child) else child.top
        val childBottom = if (hasRvLp) layoutManager.getDecoratedBottom(child) else child.bottom
        val childLeft = if (hasRvLp) layoutManager.getDecoratedLeft(child) else child.left
        val childRight = if (hasRvLp) layoutManager.getDecoratedRight(child) else child.right

        val dy = if (layoutManager.canScrollVertically()) {
            val childHeight = (childBottom - childTop).coerceAtLeast(0)
            val safePad = if (childHeight < availHeight) {
                edgePaddingPx.coerceAtMost(((availHeight - childHeight) / 2).coerceAtLeast(0))
            } else {
                0
            }
            val offScreenAbove = childTop - safePad - parentTop
            val offScreenBelow = childBottom + safePad - parentBottom
            when {
                childHeight >= availHeight -> {
                    if (offScreenAbove < 0) offScreenAbove else if (offScreenBelow > 0) offScreenBelow else 0
                }
                offScreenBelow > 0 -> offScreenBelow
                offScreenAbove < 0 -> offScreenAbove
                else -> 0
            }
        } else {
            0
        }

        val dx = if (layoutManager.canScrollHorizontally()) {
            val childWidth = (childRight - childLeft).coerceAtLeast(0)
            val safePad = if (childWidth < availWidth) {
                edgePaddingPx.coerceAtMost(((availWidth - childWidth) / 2).coerceAtLeast(0))
            } else {
                0
            }
            val offScreenLeft = childLeft - safePad - parentLeft
            val offScreenRight = childRight + safePad - parentRight
            when {
                childWidth >= availWidth -> {
                    if (offScreenLeft < 0) offScreenLeft else if (offScreenRight > 0) offScreenRight else 0
                }
                offScreenRight > 0 -> offScreenRight
                offScreenLeft < 0 -> offScreenLeft
                else -> 0
            }
        } else {
            0
        }

        if (dx != 0 || dy != 0) {
            if (!parent.isComputingLayout) {
                parent.stopScroll()
                parent.scrollBy(dx, dy)
            } else {
                parent.post {
                    if (parent.isAttachedToWindow) {
                        parent.stopScroll()
                        parent.scrollBy(dx, dy)
                    }
                }
            }
            return true
        }
        return false
    }
}
