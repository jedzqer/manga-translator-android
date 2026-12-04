package com.manga.translate.rendering

import android.graphics.RectF
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult

/**
 * Projects a previous-page union bubble into the current page's coordinate system so both
 * overlays can draw the same top-origin layout. Each overlay clips to its own page bounds.
 */
internal fun projectPreviousSpillBubbles(
    previous: TranslationResult?,
    previousImageName: String,
    currentWidth: Int,
    currentHeight: Int,
    offsets: Map<Int, Pair<Float, Float>> = emptyMap()
): List<BubbleTranslation> {
    val previousTranslation = previous ?: return emptyList()
    if (previousTranslation.height <= 0 || currentHeight <= 0) return emptyList()
    val previousWidth = previousTranslation.width.toFloat()
    val targetWidth = currentWidth.toFloat()
    if (previousWidth <= 0f || targetWidth <= 0f) return emptyList()
    val fitWidthScale = targetWidth / previousWidth
    val previousHeight = previousTranslation.height.toFloat()
    return previousTranslation.bubbles.mapNotNull { bubble ->
        if (bubble.resolvedOwnerImageName(previousImageName) != previousImageName) {
            return@mapNotNull null
        }
        val offset = offsets[bubble.id]
        val dx = offset?.first ?: 0f
        val dy = offset?.second ?: 0f
        if (bubble.rect.bottom + dy <= previousHeight) return@mapNotNull null
        val projected = RectF(
            (bubble.rect.left + dx) * fitWidthScale,
            (bubble.rect.top + dy - previousHeight) * fitWidthScale,
            (bubble.rect.right + dx) * fitWidthScale,
            (bubble.rect.bottom + dy - previousHeight) * fitWidthScale
        )
        if (projected.bottom <= 0f || projected.top >= currentHeight.toFloat()) {
            return@mapNotNull null
        }
        bubble.copy(
            rect = projected,
            // Contours are normalized to their page, unlike the pixel-based rectangle.
            // Keep overflow coordinates so both page overlays clip the same full shape.
            maskContour = bubble.maskContour?.mapIndexed { index, coordinate ->
                if (index % 2 == 0) coordinate + dx / previousWidth
                else (coordinate * previousHeight + dy - previousHeight) * fitWidthScale / currentHeight
            }?.toFloatArray(),
            ownerImageName = previousImageName
        )
    }
}
