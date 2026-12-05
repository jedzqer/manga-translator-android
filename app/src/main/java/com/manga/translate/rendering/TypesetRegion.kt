package com.manga.translate.rendering

import android.graphics.RectF
import java.io.File
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.settings.NormalBubbleRenderSettings

/** Page-normalized geometry is shared by preparation, reader segments and export. */
internal data class TypesetSeam(val neighbor: File, val onLowerPage: Boolean)

internal data class TypesetRegion(val bounds: RectF, val bubbleContour: List<Float> = emptyList(), val seam: TypesetSeam? = null) {
    companion object {
        fun from(bubble: BubbleTranslation, width: Int, height: Int, settings: NormalBubbleRenderSettings,
                 dx: Float = 0f, dy: Float = 0f, previous: File? = null, next: File? = null): TypesetRegion? {
            if (width <= 0 || height <= 0 || !bubble.hasDisplayText()) return null
            val seam = when {
                previous != null && bubble.ownerImageName == previous.name -> TypesetSeam(previous, true)
                next != null && bubble.rect.bottom + dy > height -> TypesetSeam(next, false)
                else -> null
            }
            val contour = bubble.maskContour
            val points = when (bubble.source) {
                BubbleSource.BUBBLE_DETECTOR -> contour?.takeIf {
                    it.size >= 6 && it.size % 2 == 0 && it.all(Float::isFinite)
                }
                BubbleSource.TEXT_DETECTOR -> null
                else -> return null
            }
            if (points == null && bubble.source == BubbleSource.BUBBLE_DETECTOR && seam == null) return null
            val shrink = if (points == null) -settings.freeBubbleSizeAdjustPercent else settings.shrinkPercent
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
            return TypesetRegion(bounds, scaled, seam)
        }
    }
}
