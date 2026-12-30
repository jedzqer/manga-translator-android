package com.manga.translate.rendering

import android.graphics.RectF
import kotlin.math.round

/** Map either page to the same upper-width strip used by StitchedBitmapCropSource. */
internal class SeamTypesetGeometry(
    val width: Int, val seamY: Int, val height: Int, lowerWidth: Int, lowerHeight: Int,
    onLowerPage: Boolean
) {
    private val origin = if (onLowerPage) seamY.toFloat() else 0f
    private val span = if (onLowerPage) lowerHeight * (width.toFloat() / lowerWidth) else seamY.toFloat()

    // Snap after inverse projection so floating-point roundoff cannot split the patch cache by page.
    private fun pixelX(x: Float) = round(x * width)
    private fun pixelY(y: Float) = round(origin + y * span)

    private fun pixels(rect: RectF) = RectF(pixelX(rect.left), pixelY(rect.top), pixelX(rect.right), pixelY(rect.bottom))

    fun stripRegion(region: TypesetRegion): TypesetRegion {
        val rect = pixels(region.bounds)
        return TypesetRegion(TypesetOverlays.region(rect, width, height),
            region.bubbleContour.mapIndexed { i, value ->
                if (i % 2 == 0) pixelX(value) / width else pixelY(value) / height
            }, allowFastFill = region.allowFastFill)
    }

    fun pageBounds(strip: RectF) = RectF(strip.left, (strip.top * height - origin) / span,
        strip.right, (strip.bottom * height - origin) / span)
}
