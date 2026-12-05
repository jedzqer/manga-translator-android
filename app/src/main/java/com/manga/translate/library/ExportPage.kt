package com.manga.translate.library

import com.manga.translate.model.TranslationResult
import com.manga.translate.platform.PipelineBitmapDecoder
import com.manga.translate.rendering.projectPreviousSpillBubbles
import com.manga.translate.storage.TranslationStore
import java.io.File

internal data class ExportPage(val image: File, val previousImage: File?, val nextImage: File? = null) {
    fun loadTranslation(store: TranslationStore): TranslationResult? {
        val current = store.load(image)
        val previous = previousImage?.let(store::load) ?: return current
        if (previous.bubbles.none { it.hasDisplayText() && it.rect.bottom > previous.height }) return current

        // Project into the same coordinate space used to render this page's own bubbles.
        val base = if (current != null && current.width > 0 && current.height > 0) current else {
            val size = requireNotNull(PipelineBitmapDecoder.readImageSize(image)) { "Cannot read image bounds: $image" }
            current?.copy(width = size.width, height = size.height)
                ?: TranslationResult(image.name, size.width, size.height, emptyList())
        }
        val spills = projectPreviousSpillBubbles(previous, previousImage.name, base.width, base.height)
        return if (spills.isEmpty()) current else base.copy(bubbles = base.bubbles + spills)
    }
}
