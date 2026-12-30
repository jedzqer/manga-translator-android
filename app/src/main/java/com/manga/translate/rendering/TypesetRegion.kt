package com.manga.translate.rendering

import android.graphics.RectF
import java.io.File
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.settings.NormalBubbleRenderSettings

/** Page-normalized geometry is shared by preparation, reader segments and export. */
internal data class TypesetSeam(val neighbor: File, val onLowerPage: Boolean)

internal data class TypesetRegion(val bounds: RectF, val bubbleContour: List<Float> = emptyList(), val seam: TypesetSeam? = null,
                                 val allowFastFill: Boolean = false) {
    companion object {
        fun from(bubble: BubbleTranslation, width: Int, height: Int, settings: NormalBubbleRenderSettings,
                 dx: Float = 0f, dy: Float = 0f, previous: File? = null, next: File? = null): TypesetRegion? {
            if (width <= 0 || height <= 0 || !bubble.hasDisplayText()) return null
            // Manual boxes belong to the page they were drawn on: the reader never supplies
            // neighbouring files, so keeping them seam-free keeps the seam decision identical
            // between preview and export.
            val seam = if (bubble.source == BubbleSource.MANUAL) null else when {
                previous != null && bubble.ownerImageName == previous.name -> TypesetSeam(previous, true)
                next != null && bubble.rect.bottom + dy > height -> TypesetSeam(next, false)
                else -> null
            }
            val contour = bubble.maskContour
            val points = when (bubble.source) {
                // Manual bubbles are user-drawn boxes. Ellipse boxes carry a contour so the
                // repair area stays inside the drawn shape; rectangle boxes fall back to
                // their bounds like free text.
                BubbleSource.BUBBLE_DETECTOR, BubbleSource.MANUAL -> contour?.takeIf {
                    it.size >= 6 && it.size % 2 == 0 && it.all(Float::isFinite)
                }
                BubbleSource.TEXT_DETECTOR -> null
                else -> return null
            }
            if (points == null && bubble.source == BubbleSource.BUBBLE_DETECTOR && seam == null) return null
            // Manual boxes do not apply either inset: BubbleRenderer.resolveBubbleShrinkPercent
            // renders them with a zero inset, so the typeset region must match.
            val shrink = when {
                bubble.source == BubbleSource.MANUAL -> 0
                points != null -> settings.shrinkPercent
                else -> -settings.freeBubbleSizeAdjustPercent
            }
            val rect = TypesetOverlays.region(bubble.rect, width, height)
            val bounds = if (points == null) RectF(rect) else RectF(points[0], points[1], points[0], points[1]).apply {
                for (i in 2 until points.size step 2) union(points[i], points[i + 1])
            }
            if (bounds.isEmpty) return null
            val fraction = shrink.coerceIn(-95, 95) / 100f
            val cx = bounds.centerX()
            val cy = bounds.centerY()
            bounds.inset(bounds.width() * fraction / 2, bounds.height() * fraction / 2)
            val offsetX = dx / width
            val offsetY = dy / height
            bounds.offset(offsetX, offsetY)
            val scaled = points?.mapIndexed { i, value ->
                if (i % 2 == 0) cx + (value - cx) * (1 - fraction) + offsetX
                else cy + (value - cy) * (1 - fraction) + offsetY
            }.orEmpty()
            return TypesetRegion(bounds, scaled, seam, bubble.source == BubbleSource.BUBBLE_DETECTOR && points != null)
        }
    }
}
