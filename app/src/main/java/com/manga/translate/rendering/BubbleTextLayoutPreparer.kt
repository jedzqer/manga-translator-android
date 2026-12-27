package com.manga.translate.rendering

import com.manga.translate.model.BubbleLayoutMode
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/** Stateless preparation shared by View caches and one-shot export rendering. */
internal object BubbleTextLayoutPreparer {
    sealed interface Prepared { val paint: TextPaint }
    data class Horizontal(val layout: StaticLayout, override val paint: TextPaint) : Prepared
    data class Vertical(val layout: VerticalTextLayout, override val paint: TextPaint) : Prepared

    fun prepare(
        mode: BubbleLayoutMode, text: String, width: Int, height: Int,
        fillPercent: Int, paint: TextPaint, alignment: Layout.Alignment, lineSpacing: Float = 0f
    ): Prepared {
        val typography = BubbleTypography.forText(text)
        val content = BubbleTextScaling.prepareTextForLayout(text, typography)
        fun rows(fill: Int) = horizontal(content, width, height, fill, paint, alignment, lineSpacing, typography)
        fun columns(fill: Int) = vertical(content, width, height, fill, paint)

        if (typography != BubbleTypography.IDEOGRAPHIC) return rows(fillPercent)

        // Compare before applying density so the fill slider cannot change direction.
        val horizontal = rows(100)
        val horizontalFits = BubbleTextScaling.layoutFits(horizontal.layout, width, height)
        val lines = horizontal.layout.lineCount
        val cramped = horizontal.paint.textSize < BubbleTextScaling.READABLE_TEXT_SIZE_PX
        val fragmented = BubbleTypography.isTall(width, height) &&
            lines >= 3 && content.codePointCount(0, content.length) <= 2.5f * lines
        if (mode == BubbleLayoutMode.VERTICAL || cramped || fragmented || !horizontalFits) {
            val vertical = columns(100)
            val rowSize = horizontal.paint.textSize
            val columnSize = vertical.paint.textSize
            val preferColumns = when {
                !horizontalFits -> true
                mode == BubbleLayoutMode.VERTICAL -> {
                    val crampedColumns = columnSize < BubbleTextScaling.READABLE_TEXT_SIZE_PX
                    val wideAndFragmented = BubbleTypography.isTall(height, width) && vertical.layout.columns >= 3
                    !(crampedColumns && rowSize > columnSize || wideAndFragmented && rowSize >= columnSize)
                }
                cramped -> columnSize > rowSize
                else -> vertical.layout.columns == 1 && columnSize >= BubbleTextScaling.READABLE_TEXT_SIZE_PX &&
                    columnSize >= rowSize * (if (mode == BubbleLayoutMode.HORIZONTAL) 1f else BubbleTypography.SINGLE_COLUMN_SIZE_RATIO)
            }
            if (vertical.layout.fits && preferColumns) {
                return if (fillPercent == 100) vertical else columns(fillPercent)
            }
        }
        return if (fillPercent == 100) horizontal else rows(fillPercent)
    }

    private fun horizontal(
        preparedText: String,
        width: Int,
        height: Int,
        fillPercent: Int,
        basePaint: TextPaint,
        alignment: Layout.Alignment,
        lineSpacing: Float,
        typography: BubbleTypography
    ): Horizontal {
        // Search layouts are temporary; only the final layout retains this dedicated paint.
        val paint = TextPaint(basePaint)
        fun buildLayout(content: String, availableWidth: Int, size: Float): StaticLayout {
            paint.textSize = size
            return StaticLayout.Builder.obtain(content, 0, content.length, paint, availableWidth)
                .setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED)
                .setHyphenationFrequency(typography.hyphenation)
                .setAlignment(alignment)
                .setIncludePad(false)
                .setLineSpacing(lineSpacing, 1f)
                .build()
        }
        val textSize = BubbleTextScaling.findAutoHorizontalTextSize(
            text = preparedText,
            maxWidth = width,
            maxHeight = height,
            buildLayout = ::buildLayout,
            textFillPercent = fillPercent,
            layoutFits = BubbleTextScaling::layoutFits
        )
        return Horizontal(buildLayout(preparedText, width, textSize), paint)
    }

    private fun vertical(
        preparedText: String,
        width: Int,
        height: Int,
        fillPercent: Int,
        basePaint: TextPaint
    ): Vertical {
        val paint = TextPaint(basePaint)
        val textSize = BubbleTextScaling.findAutoVerticalTextSize(width, height, fillPercent) { size ->
            VerticalTextLayoutCalculator.build(paint, preparedText, width, height, size)
        }
        val layout = VerticalTextLayoutCalculator.build(paint, preparedText, width, height, textSize)
        return Vertical(layout, paint)
    }
}
