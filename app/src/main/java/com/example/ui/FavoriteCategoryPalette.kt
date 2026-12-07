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
            isDarkText = true,
            cardFillColor = 0xFFC6A232.toInt(),
            cardFocusedFillColor = 0xFFD4B245.toInt(),
            cardStrokeColor = 0xFF8C6D1A.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF161206.toInt(),
            iconTintColor = 0xFF281F06.toInt(),
            badgeBgColor = 0xFF1D1708.toInt(),
            badgeBorderColor = 0xFF5B4712.toInt(),
            badgeTextColor = 0xFFF6E39A.toInt()
        ),
        CategoryColorPreset(
            key = "warm_amber",
            label = "Warm Amber",
            isDarkText = true,
            cardFillColor = 0xFFC47F2A.toInt(),
            cardFocusedFillColor = 0xFFD18C38.toInt(),
            cardStrokeColor = 0xFF8A5413.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF181006.toInt(),
            iconTintColor = 0xFF2A1A07.toInt(),
            badgeBgColor = 0xFF1F1408.toInt(),
            badgeBorderColor = 0xFF694112.toInt(),
            badgeTextColor = 0xFFF7CF92.toInt()
        ),
        CategoryColorPreset(
            key = "burnt_copper",
            label = "Burnt Copper",
            isDarkText = false,
            cardFillColor = 0xFF5E2F1B.toInt(),
            cardFocusedFillColor = 0xFF703821.toInt(),
            cardStrokeColor = 0xFFA45B3B.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFFCEBDD.toInt(),
            iconTintColor = 0xFFF5B98C.toInt(),
            badgeBgColor = 0xFF3B1B0E.toInt(),
            badgeBorderColor = 0xFF914E30.toInt(),
            badgeTextColor = 0xFFF9C9A3.toInt()
        ),
        CategoryColorPreset(
            key = "terracotta",
            label = "Terracotta",
            isDarkText = false,
            cardFillColor = 0xFF7C3323.toInt(),
            cardFocusedFillColor = 0xFF8E3D2B.toInt(),
            cardStrokeColor = 0xFFB85C47.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFFDEBE6.toInt(),
            iconTintColor = 0xFFF7AC99.toInt(),
            badgeBgColor = 0xFF4A1B11.toInt(),
            badgeBorderColor = 0xFFA34B37.toInt(),
            badgeTextColor = 0xFFFBC2B3.toInt()
        ),
        CategoryColorPreset(
            key = "crimson",
            label = "Crimson",
            isDarkText = false,
            cardFillColor = 0xFF73222B.toInt(),
            cardFocusedFillColor = 0xFF862A34.toInt(),
            cardStrokeColor = 0xFFB54A56.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFFDE8EA.toInt(),
            iconTintColor = 0xFFF59CA7.toInt(),
            badgeBgColor = 0xFF491219.toInt(),
            badgeBorderColor = 0xFF993944.toInt(),
            badgeTextColor = 0xFFFFB8C1.toInt()
        ),
        CategoryColorPreset(
            key = "dusty_rose",
            label = "Dusty Rose",
            isDarkText = true,
            cardFillColor = 0xFFBE7E86.toInt(),
            cardFocusedFillColor = 0xFFCC8D95.toInt(),
            cardStrokeColor = 0xFF874E56.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF1E0E11.toInt(),
            iconTintColor = 0xFF33171D.toInt(),
            badgeBgColor = 0xFF2B1419.toInt(),
            badgeBorderColor = 0xFF6B3941.toInt(),
            badgeTextColor = 0xFFF7CAD0.toInt()
        ),
        CategoryColorPreset(
            key = "royal_plum",
            label = "Royal Plum",
            isDarkText = false,
            cardFillColor = 0xFF572C5C.toInt(),
            cardFocusedFillColor = 0xFF69366F.toInt(),
            cardStrokeColor = 0xFF935799.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFF7EAFA.toInt(),
            iconTintColor = 0xFFDFA9EB.toInt(),
            badgeBgColor = 0xFF341738.toInt(),
            badgeBorderColor = 0xFF7D4585.toInt(),
            badgeTextColor = 0xFFECC6F5.toInt()
        ),
        CategoryColorPreset(
            key = "soft_orchid",
            label = "Soft Orchid",
            isDarkText = true,
            cardFillColor = 0xFFAE8AC4.toInt(),
            cardFocusedFillColor = 0xFFBC99D1.toInt(),
            cardStrokeColor = 0xFF77568C.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF160E1F.toInt(),
            iconTintColor = 0xFF2B1B3B.toInt(),
            badgeBgColor = 0xFF241731.toInt(),
            badgeBorderColor = 0xFF5F4173.toInt(),
            badgeTextColor = 0xFFE7D3F5.toInt()
        ),
        CategoryColorPreset(
            key = "midnight_indigo",
            label = "Indigo",
            isDarkText = false,
            cardFillColor = 0xFF2E3A6B.toInt(),
            cardFocusedFillColor = 0xFF394882.toInt(),
            cardStrokeColor = 0xFF5B6DB0.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFEAEFFE.toInt(),
            iconTintColor = 0xFF9EB5FF.toInt(),
            badgeBgColor = 0xFF1B2345.toInt(),
            badgeBorderColor = 0xFF475791.toInt(),
            badgeTextColor = 0xFFBDCEFF.toInt()
        ),
        CategoryColorPreset(
            key = "steel_cobalt",
            label = "Cobalt Blue",
            isDarkText = false,
            cardFillColor = 0xFF254F73.toInt(),
            cardFocusedFillColor = 0xFF2E608B.toInt(),
            cardStrokeColor = 0xFF4D84B3.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFE8F4FD.toInt(),
            iconTintColor = 0xFF8EC8F7.toInt(),
            badgeBgColor = 0xFF143047.toInt(),
            badgeBorderColor = 0xFF3C6E99.toInt(),
            badgeTextColor = 0xFFB8DFFA.toInt()
        ),
        CategoryColorPreset(
            key = "glacier_slate",
            label = "Glacier Blue",
            isDarkText = true,
            cardFillColor = 0xFF6DA0BE.toInt(),
            cardFocusedFillColor = 0xFF7DAEC9.toInt(),
            cardStrokeColor = 0xFF416B85.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF0D1922.toInt(),
            iconTintColor = 0xFF152836.toInt(),
            badgeBgColor = 0xFF142533.toInt(),
            badgeBorderColor = 0xFF375C75.toInt(),
            badgeTextColor = 0xFFC8E6F7.toInt()
        ),
        CategoryColorPreset(
            key = "deep_teal",
            label = "Deep Teal",
            isDarkText = false,
            cardFillColor = 0xFF19504F.toInt(),
            cardFocusedFillColor = 0xFF216362.toInt(),
            cardStrokeColor = 0xFF3B8C8A.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFE5FAF9.toInt(),
            iconTintColor = 0xFF8CE2DF.toInt(),
            badgeBgColor = 0xFF0E3130.toInt(),
            badgeBorderColor = 0xFF2B706F.toInt(),
            badgeTextColor = 0xFFB8EFEA.toInt()
        ),
        CategoryColorPreset(
            key = "jade_emerald",
            label = "Jade",
            isDarkText = false,
            cardFillColor = 0xFF1F5237.toInt(),
            cardFocusedFillColor = 0xFF276444.toInt(),
            cardStrokeColor = 0xFF428A64.toInt(),
            cardFocusBorderColor = 0xFFFFE074.toInt(),
            titleTextColor = 0xFFE8FAEE.toInt(),
            iconTintColor = 0xFF91E2B4.toInt(),
            badgeBgColor = 0xFF113020.toInt(),
            badgeBorderColor = 0xFF32704F.toInt(),
            badgeTextColor = 0xFFBAEFCE.toInt()
        ),
        CategoryColorPreset(
            key = "soft_sage",
            label = "Sage",
            isDarkText = true,
            cardFillColor = 0xFF7CA680.toInt(),
            cardFocusedFillColor = 0xFF8AB38E.toInt(),
            cardStrokeColor = 0xFF4E7351.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF0F1B10.toInt(),
            iconTintColor = 0xFF192E1B.toInt(),
            badgeBgColor = 0xFF152717.toInt(),
            badgeBorderColor = 0xFF3F6143.toInt(),
            badgeTextColor = 0xFFCBE8CE.toInt()
        ),
        CategoryColorPreset(
            key = "olive_gold",
            label = "Olive Gold",
            isDarkText = true,
            cardFillColor = 0xFFA6AB53.toInt(),
            cardFocusedFillColor = 0xFFB3B861.toInt(),
            cardStrokeColor = 0xFF6E732D.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF18190A.toInt(),
            iconTintColor = 0xFF27290F.toInt(),
            badgeBgColor = 0xFF22240E.toInt(),
            badgeBorderColor = 0xFF5A5E24.toInt(),
            badgeTextColor = 0xFFECEFA8.toInt()
        ),
        CategoryColorPreset(
            key = "warm_sand",
            label = "Warm Sand",
            isDarkText = true,
            cardFillColor = 0xFFB8A27A.toInt(),
            cardFocusedFillColor = 0xFFC4AE87.toInt(),
            cardStrokeColor = 0xFF7D6B4B.toInt(),
            cardFocusBorderColor = 0xFFFFFFFF.toInt(),
            titleTextColor = 0xFF1B160D.toInt(),
            iconTintColor = 0xFF2E2516.toInt(),
            badgeBgColor = 0xFF241D11.toInt(),
            badgeBorderColor = 0xFF66563A.toInt(),
            badgeTextColor = 0xFFEFE2C8.toInt()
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
