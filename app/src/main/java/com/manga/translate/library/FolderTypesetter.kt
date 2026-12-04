package com.manga.translate.library

import com.manga.translate.rendering.TypesetOverlays
import com.manga.translate.storage.TranslationStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class FolderTypesetter(
    private val repository: LibraryRepository,
    private val translations: TranslationStore,
    private val overlays: TypesetOverlays
) {
    suspend fun prepare(folder: File, progress: suspend (Int, Int) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            val pages = repository.listImages(folder)
            var prepared = false
            for ((index, file) in pages.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress(index + 1, pages.size)
                val page = translations.load(file) ?: continue
                if (page.width <= 0 || page.height <= 0) continue
                for (bubble in page.bubbles) {
                    if (!bubble.source.supportsTypesetting || !bubble.hasDisplayText()) continue
                    val region = TypesetOverlays.region(bubble.rect, page.width, page.height)
                    val patch = overlays.patch(file, region) ?: continue
                    patch.bitmap.recycle()
                    prepared = true
                }
            }
            prepared
        }
}
