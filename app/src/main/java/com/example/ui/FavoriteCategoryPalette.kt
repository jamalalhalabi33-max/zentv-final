package com.example.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.StateSet
import androidx.annotation.ColorInt
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Curated Obsidian-Gold-harmonized palette for Favorite Category bars:
 * Default (`null`) + 16 saturation-matched colors (17 options total), each pairing
 * balanced background fills, focus strokes, adapted high-contrast title ink,
 * matching icon/star tint, and badge colors.
 */
object FavoriteCategoryPalette {

    data class CategoryColorPreset(
        val key: String?,
        val label: String,
        val isDarkText: Boolean,
        @ColorInt val cardFillColor: Int,
        @ColorInt val cardFocusedFillColor: Int,
        @ColorInt val cardStrokeColor: Int,
        @ColorInt val cardFocusBorderColor: Int,
        @ColorInt val titleTextColor: Int,
        @ColorInt val iconTintColor: Int,
        @ColorInt val badgeBgColor: Int,
        @ColorInt val badgeBorderColor: Int,
        @ColorInt val badgeTextColor: Int
    ) {
        val isDefault: Boolean get() = key == null
    }

    val DEFAULT = CategoryColorPreset(
        key = null,
        label = "Default",
        isDarkText = false,
        cardFillColor = 0xFF1E1E1E.toInt(),
        cardFocusedFillColor = 0xFF38311A.toInt(),
        cardStrokeColor = 0xFF5C4A21.toInt(),
        cardFocusBorderColor = 0xFFFFE074.toInt(),
        titleTextColor = 0xFFF4F1EA.toInt(),
        iconTintColor = 0xFFD4AF37.toInt(),
        badgeBgColor = 0xFF262215.toInt(),
        badgeBorderColor = 0xFF5C4A21.toInt(),
        badgeTextColor = 0xFFD4AF37.toInt()
    )

    val CUSTOM_PRESETS: List<CategoryColorPreset> = listOf(
        CategoryColorPreset(
            key = "antique_gold",
            label = "Antique Gold",
            isDarkText = false,
            cardFillColor = 0xFF1F1D17.toInt(),
            cardFocusedFillColor = 0xFF362F1A.toInt(),
            cardStrokeColor = 0xFF8F7018.toInt(),
            cardFocusBorderColor = 0xFFFFD700.toInt(),
            titleTextColor = 0xFFFFF2B8.toInt(),
            iconTintColor = 0xFFFFD700.toInt(),
            badgeBgColor = 0xFF282312.toInt(),
            badgeBorderColor = 0xFF8F7018.toInt(),
            badgeTextColor = 0xFFFFD700.toInt()
        ),
        CategoryColorPreset(
            key = "warm_amber",
            label = "Warm Amber",
            isDarkText = false,
            cardFillColor = 0xFF201B17.toInt(),
            cardFocusedFillColor = 0xFF372719.toInt(),
            cardStrokeColor = 0xFF9E4B07.toInt(),
            cardFocusBorderColor = 0xFFF59E0B.toInt(),
            titleTextColor = 0xFFFEE685.toInt(),
            iconTintColor = 0xFFF59E0B.toInt(),
            badgeBgColor = 0xFF291E12.toInt(),
            badgeBorderColor = 0xFF9E4B07.toInt(),
            badgeTextColor = 0xFFF59E0B.toInt()
        ),
        CategoryColorPreset(
            key = "burnt_copper",
            label = "Burnt Copper",
            isDarkText = false,
            cardFillColor = 0xFF201916.toInt(),
            cardFocusedFillColor = 0xFF38231B.toInt(),
            cardStrokeColor = 0xFFA83F15.toInt(),
            cardFocusBorderColor = 0xFFFB923C.toInt(),
            titleTextColor = 0xFFFFE0CC.toInt(),
            iconTintColor = 0xFFFB923C.toInt(),
            badgeBgColor = 0xFF291B14.toInt(),
            badgeBorderColor = 0xFFA83F15.toInt(),
            badgeTextColor = 0xFFFB923C.toInt()
        ),
        CategoryColorPreset(
            key = "terracotta",
            label = "Terracotta",
            isDarkText = false,
            cardFillColor = 0xFF201817.toInt(),
            cardFocusedFillColor = 0xFF371E1C.toInt(),
            cardStrokeColor = 0xFFA82B1E.toInt(),
            cardFocusBorderColor = 0xFFF87171.toInt(),
            titleTextColor = 0xFFFFDFDC.toInt(),
            iconTintColor = 0xFFF87171.toInt(),
            badgeBgColor = 0xFF281817.toInt(),
            badgeBorderColor = 0xFFA82B1E.toInt(),
            badgeTextColor = 0xFFF87171.toInt()
        ),
        CategoryColorPreset(
            key = "crimson",
            label = "Crimson",
            isDarkText = false,
            cardFillColor = 0xFF201719.toInt(),
            cardFocusedFillColor = 0xFF381B20.toInt(),
            cardStrokeColor = 0xFFA31A2B.toInt(),
            cardFocusBorderColor = 0xFFF43F5E.toInt(),
            titleTextColor = 0xFFFFE0E5.toInt(),
            iconTintColor = 0xFFF43F5E.toInt(),
            badgeBgColor = 0xFF29161B.toInt(),
            badgeBorderColor = 0xFFA31A2B.toInt(),
            badgeTextColor = 0xFFF43F5E.toInt()
        ),
        CategoryColorPreset(
            key = "dusty_rose",
            label = "Dusty Rose",
            isDarkText = false,
            cardFillColor = 0xFF20191B.toInt(),
            cardFocusedFillColor = 0xFF351F27.toInt(),
            cardStrokeColor = 0xFFA33A58.toInt(),
            cardFocusBorderColor = 0xFFFF7597.toInt(),
            titleTextColor = 0xFFFFD9E2.toInt(),
            iconTintColor = 0xFFFF7597.toInt(),
            badgeBgColor = 0xFF2A1721.toInt(),
            badgeBorderColor = 0xFFA33A58.toInt(),
            badgeTextColor = 0xFFFF7597.toInt()
        ),
        CategoryColorPreset(
            key = "royal_plum",
            label = "Royal Plum",
            isDarkText = false,
            cardFillColor = 0xFF1E1720.toInt(),
            cardFocusedFillColor = 0xFF311B38.toInt(),
            cardStrokeColor = 0xFF732085.toInt(),
            cardFocusBorderColor = 0xFFC084FC.toInt(),
            titleTextColor = 0xFFF5E0FF.toInt(),
            iconTintColor = 0xFFC084FC.toInt(),
            badgeBgColor = 0xFF25142B.toInt(),
            badgeBorderColor = 0xFF732085.toInt(),
            badgeTextColor = 0xFFC084FC.toInt()
        ),
        CategoryColorPreset(
            key = "soft_orchid",
            label = "Soft Orchid",
            isDarkText = false,
            cardFillColor = 0xFF1E1821.toInt(),
            cardFocusedFillColor = 0xFF2E1C38.toInt(),
            cardStrokeColor = 0xFF8042B0.toInt(),
            cardFocusBorderColor = 0xFFD8B4FE.toInt(),
            titleTextColor = 0xFFF7ECFF.toInt(),
            iconTintColor = 0xFFD8B4FE.toInt(),
            badgeBgColor = 0xFF24162D.toInt(),
            badgeBorderColor = 0xFF8042B0.toInt(),
            badgeTextColor = 0xFFD8B4FE.toInt()
        ),
        CategoryColorPreset(
            key = "midnight_indigo",
            label = "Indigo",
            isDarkText = false,
            cardFillColor = 0xFF171A22.toInt(),
            cardFocusedFillColor = 0xFF1B2238.toInt(),
            cardStrokeColor = 0xFF3A4B8F.toInt(),
            cardFocusBorderColor = 0xFF818CF8.toInt(),
            titleTextColor = 0xFFE2E7FF.toInt(),
            iconTintColor = 0xFF818CF8.toInt(),
            badgeBgColor = 0xFF14192E.toInt(),
            badgeBorderColor = 0xFF3A4B8F.toInt(),
            badgeTextColor = 0xFF818CF8.toInt()
        ),
        CategoryColorPreset(
            key = "steel_cobalt",
            label = "Cobalt Blue",
            isDarkText = false,
            cardFillColor = 0xFF161B22.toInt(),
            cardFocusedFillColor = 0xFF182738.toInt(),
            cardStrokeColor = 0xFF245B94.toInt(),
            cardFocusBorderColor = 0xFF60A5FA.toInt(),
            titleTextColor = 0xFFDFEFFF.toInt(),
            iconTintColor = 0xFF60A5FA.toInt(),
            badgeBgColor = 0xFF131E2C.toInt(),
            badgeBorderColor = 0xFF245B94.toInt(),
            badgeTextColor = 0xFF60A5FA.toInt()
        ),
        CategoryColorPreset(
            key = "glacier_slate",
            label = "Glacier Blue",
            isDarkText = false,
            cardFillColor = 0xFF161C21.toInt(),
            cardFocusedFillColor = 0xFF172C38.toInt(),
            cardStrokeColor = 0xFF1C7199.toInt(),
            cardFocusBorderColor = 0xFF38BDF8.toInt(),
            titleTextColor = 0xFFDCF3FF.toInt(),
            iconTintColor = 0xFF38BDF8.toInt(),
            badgeBgColor = 0xFF12212B.toInt(),
            badgeBorderColor = 0xFF1C7199.toInt(),
            badgeTextColor = 0xFF38BDF8.toInt()
        ),
        CategoryColorPreset(
            key = "deep_teal",
            label = "Deep Teal",
            isDarkText = false,
            cardFillColor = 0xFF161E1E.toInt(),
            cardFocusedFillColor = 0xFF172E2E.toInt(),
            cardStrokeColor = 0xFF166B66.toInt(),
            cardFocusBorderColor = 0xFF2DD4BF.toInt(),
            titleTextColor = 0xFFD6FAF7.toInt(),
            iconTintColor = 0xFF2DD4BF.toInt(),
            badgeBgColor = 0xFF112525.toInt(),
            badgeBorderColor = 0xFF166B66.toInt(),
            badgeTextColor = 0xFF2DD4BF.toInt()
        ),
        CategoryColorPreset(
            key = "jade_emerald",
            label = "Jade",
            isDarkText = false,
            cardFillColor = 0xFF161F19.toInt(),
            cardFocusedFillColor = 0xFF183021.toInt(),
            cardStrokeColor = 0xFF1E7044.toInt(),
            cardFocusBorderColor = 0xFF34D399.toInt(),
            titleTextColor = 0xFFD9FBE8.toInt(),
            iconTintColor = 0xFF34D399.toInt(),
            badgeBgColor = 0xFF11261B.toInt(),
            badgeBorderColor = 0xFF1E7044.toInt(),
            badgeTextColor = 0xFF34D399.toInt()
        ),
        CategoryColorPreset(
            key = "soft_sage",
            label = "Sage",
            isDarkText = false,
            cardFillColor = 0xFF171F18.toInt(),
            cardFocusedFillColor = 0xFF1A301D.toInt(),
            cardStrokeColor = 0xFF377D42.toInt(),
            cardFocusBorderColor = 0xFF4ADE80.toInt(),
            titleTextColor = 0xFFE0FCE6.toInt(),
            iconTintColor = 0xFF4ADE80.toInt(),
            badgeBgColor = 0xFF122716.toInt(),
            badgeBorderColor = 0xFF377D42.toInt(),
            badgeTextColor = 0xFF4ADE80.toInt()
        ),
        CategoryColorPreset(
            key = "olive_gold",
            label = "Olive Gold",
            isDarkText = false,
            cardFillColor = 0xFF1B1E16.toInt(),
            cardFocusedFillColor = 0xFF293019.toInt(),
            cardStrokeColor = 0xFF65781E.toInt(),
            cardFocusBorderColor = 0xFFA3E635.toInt(),
            titleTextColor = 0xFFF0FAD4.toInt(),
            iconTintColor = 0xFFA3E635.toInt(),
            badgeBgColor = 0xFF1E2613.toInt(),
            badgeBorderColor = 0xFF65781E.toInt(),
            badgeTextColor = 0xFFA3E635.toInt()
        ),
        CategoryColorPreset(
            key = "warm_sand",
            label = "Warm Sand",
            isDarkText = false,
            cardFillColor = 0xFF1F1D1A.toInt(),
            cardFocusedFillColor = 0xFF332D24.toInt(),
            cardStrokeColor = 0xFF7D6B4E.toInt(),
            cardFocusBorderColor = 0xFFE2D9C8.toInt(),
            titleTextColor = 0xFFF7F3EB.toInt(),
            iconTintColor = 0xFFE2D9C8.toInt(),
            badgeBgColor = 0xFF27231D.toInt(),
            badgeBorderColor = 0xFF7D6B4E.toInt(),
            badgeTextColor = 0xFFE2D9C8.toInt()
        )
    )

    val ALL_OPTIONS: List<CategoryColorPreset> = listOf(DEFAULT) + CUSTOM_PRESETS

    private val byKey: Map<String, CategoryColorPreset> = CUSTOM_PRESETS.associateBy { it.key!! }
    private val cardStatesCache = ConcurrentHashMap<String, Drawable.ConstantState>()
    private val badgeStatesCache = ConcurrentHashMap<String, Drawable.ConstantState>()

    fun resolve(colorKey: String?): CategoryColorPreset {
        val clean = colorKey?.trim()?.lowercase()
        if (clean.isNullOrEmpty()) return DEFAULT
        return byKey[clean] ?: DEFAULT
    }

    fun createCardBackground(context: Context, preset: CategoryColorPreset): Drawable {
        val density = context.resources.displayMetrics.density
        val cacheKey = "${preset.key ?: "default"}:${(density * 100).toInt()}"
        val cachedState = cardStatesCache[cacheKey]
        if (cachedState != null) {
            return cachedState.newDrawable(context.resources)
        }
        val radiusPx = 11f * density
        val focusStrokePx = (2.5f * density).toInt().coerceAtLeast(2)
        val selStrokePx = (2f * density).toInt().coerceAtLeast(2)
        val normStrokePx = (1.2f * density).toInt().coerceAtLeast(1)

        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(preset.cardFocusedFillColor)
            setStroke(focusStrokePx, preset.cardFocusBorderColor)
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(preset.cardFocusedFillColor)
            setStroke(focusStrokePx, preset.cardFocusBorderColor)
        }
        val selected = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(preset.cardFocusedFillColor)
            setStroke(selStrokePx, preset.cardFocusBorderColor)
        }
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(preset.cardFillColor)
            setStroke(normStrokePx, preset.cardStrokeColor)
        }

        val sld = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(android.R.attr.state_selected), selected)
            addState(StateSet.WILD_CARD, normal)
        }
        sld.constantState?.let { cardStatesCache.putIfAbsent(cacheKey, it) }
        return sld
    }

    fun createBadgeBackground(context: Context, preset: CategoryColorPreset): Drawable {
        val density = context.resources.displayMetrics.density
        val cacheKey = "${preset.key ?: "default"}:${(density * 100).toInt()}"
        val cachedState = badgeStatesCache[cacheKey]
        if (cachedState != null) {
            return cachedState.newDrawable(context.resources)
        }
        val radiusPx = 12f * density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val gd = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(preset.badgeBgColor)
            setStroke(strokePx, preset.badgeBorderColor)
        }
        gd.constantState?.let { badgeStatesCache.putIfAbsent(cacheKey, it) }
        return gd
    }

    fun relativeLuminance(@ColorInt color: Int): Double {
        fun linearize(channel: Int): Double {
            val v = channel / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(Color.red(color)) +
            0.7152 * linearize(Color.green(color)) +
            0.0722 * linearize(Color.blue(color))
    }

    fun contrastRatio(@ColorInt fg: Int, @ColorInt bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
