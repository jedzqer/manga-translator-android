package com.manga.translate.rendering

import com.manga.translate.model.BubbleLayoutMode
import android.os.Build
import android.text.Layout
import android.text.TextPaint
import java.util.LinkedHashMap

/** View-owned, UI-thread-only reuse of text preparation and fitted layouts. */
internal class BubbleTextLayoutCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private data class Key(
        val text: String,
        val width: Int,
        val height: Int,
        val fillPercent: Int,
        val mode: BubbleLayoutMode,
        val alignment: Layout.Alignment?,
        val lineSpacing: Float,
        val typeface: android.graphics.Typeface?,
        val paintFlags: Int,
        val density: Float,
        val textScaleX: Float,
        val textSkewX: Float,
        val wordSpacing: Float,
        val baselineShift: Int,
        val letterSpacing: Float,
        val fontFeatureSettings: String?,
        val textLocales: android.os.LocaleList,
        val elegantTextHeight: Boolean
    )

    private val entries = object : LinkedHashMap<Key, BubbleTextLayoutPreparer.Prepared>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, BubbleTextLayoutPreparer.Prepared>?) =
            size > maxEntries
    }

    internal val size: Int get() = entries.size

    fun prepare(
        mode: BubbleLayoutMode, text: String, maxWidth: Int, maxHeight: Int, fillPercent: Int,
        basePaint: TextPaint, alignment: Layout.Alignment, lineSpacing: Float = 0f
    ): BubbleTextLayoutPreparer.Prepared {
        val width = maxWidth.coerceAtLeast(1)
        val height = maxHeight.coerceAtLeast(1)
        val key = key(text, width, height, fillPercent, mode, basePaint, alignment, lineSpacing)
        entries[key]?.let { cached ->
            cached.paint.color = basePaint.color
            return cached
        }
        return BubbleTextLayoutPreparer.prepare(mode, text, width, height, fillPercent,
            basePaint, alignment, lineSpacing).also { entries[key] = it }
    }

    fun clear() = entries.clear()

    @Suppress("DEPRECATION") // Still affects layout on supported Android versions.
    private fun key(
        text: String,
        width: Int,
        height: Int,
        fillPercent: Int,
        mode: BubbleLayoutMode,
        paint: TextPaint,
        alignment: Layout.Alignment?,
        lineSpacing: Float
    ) = Key(
        text = text,
        width = width,
        height = height,
        fillPercent = fillPercent.coerceIn(20, 100),
        mode = mode,
        alignment = alignment,
        lineSpacing = lineSpacing,
        typeface = paint.typeface,
        paintFlags = paint.flags,
        density = paint.density,
        textScaleX = paint.textScaleX,
        textSkewX = paint.textSkewX,
        wordSpacing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) paint.wordSpacing else 0f,
        baselineShift = paint.baselineShift,
        letterSpacing = paint.letterSpacing,
        fontFeatureSettings = paint.fontFeatureSettings,
        textLocales = paint.textLocales,
        elegantTextHeight = paint.isElegantTextHeight
    )

    private companion object {
        const val DEFAULT_MAX_ENTRIES = 96
    }
}
