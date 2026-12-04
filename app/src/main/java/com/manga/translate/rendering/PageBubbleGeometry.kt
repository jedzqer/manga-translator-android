package com.manga.translate.rendering

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withSave
import com.manga.translate.model.BubbleTranslation

/** Reader and export measure the same full-page geometry, including the off-page part of a spill. */
internal class PageBubbleGeometry(
    bubble: BubbleTranslation,
    sourceWidth: Int,
    sourceHeight: Int,
    displayPage: RectF,
    shrinkPercent: Int,
    offsetX: Float = 0f,
    offsetY: Float = 0f
) {
    // A common page width also keeps the two halves of a spill at the same layout scale
    // when the original images have different resolutions.
    private val layoutScale = REFERENCE_WIDTH / (if (sourceWidth > 0) sourceWidth.toFloat() else displayPage.width().coerceAtLeast(1f))
    private val layoutPath = Path().also {
        BubbleShapePaths.buildPath(it, bubble, sourceWidth, sourceHeight, 0f, 0f,
            layoutScale, layoutScale, offsetX, offsetY, shrinkPercent)
    }
    val layoutPage = RectF(0f, 0f, REFERENCE_WIDTH,
        (if (sourceHeight > 0) sourceHeight.toFloat() else displayPage.height()) * layoutScale)
    private val toDisplay = Matrix().apply {
        setRectToRect(layoutPage, displayPage, Matrix.ScaleToFit.FILL)
    }
    val displayPath = Path().also { layoutPath.transform(toDisplay, it) }
    val textRect by lazy(LazyThreadSafetyMode.NONE) { BubbleTextScaling.resolveTextRect(layoutPath) }

    inline fun drawInLayoutCoordinates(canvas: Canvas, draw: Canvas.() -> Unit) {
        canvas.withSave {
            concat(toDisplay)
            draw()
        }
    }

    private companion object {
        const val REFERENCE_WIDTH = 1080f
    }
}
