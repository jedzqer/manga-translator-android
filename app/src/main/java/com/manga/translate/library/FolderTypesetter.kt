package com.manga.translate.library

import com.manga.translate.model.FolderReadingMode
import com.manga.translate.platform.AppLogger
import com.manga.translate.rendering.TypesetOverlays
import com.manga.translate.storage.TranslationStore
import com.manga.translate.rendering.TypesetRegion
import com.manga.translate.settings.SettingsStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class FolderTypesetResult {
    /** At least one bubble produced a patch. */
    READY,

    /** Bubbles were eligible, but no patch could be built (usually an empty text mask). */
    NO_RESULT,

    /** Nothing in the folder qualified for typesetting. */
    EMPTY
}

internal class FolderTypesetter(
    private val repository: LibraryRepository,
    private val translations: TranslationStore,
    private val settings: SettingsStore,
    private val overlays: TypesetOverlays,
    private val preferences: LibraryPreferencesGateway
) {
    suspend fun prepare(folder: File, progress: suspend (Int, Int) -> Unit): FolderTypesetResult =
        withContext(Dispatchers.IO) {
            val renderSettings = settings.loadNormalBubbleRenderSettings()
            val pages = repository.listImages(folder)
            val webtoon = preferences.getReadingMode(folder) == FolderReadingMode.WEBTOON_SCROLL
            var candidates = 0
            var patches = 0
            var repaired = 0
            for ((index, file) in pages.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress(index + 1, pages.size)
                val page = translations.load(file) ?: continue
                if (page.width <= 0 || page.height <= 0) continue
                for (bubble in page.bubbles) {
                    val region = TypesetRegion.from(bubble, page.width, page.height, renderSettings,
                        next = if (webtoon) pages.getOrNull(index + 1) else null) ?: continue
                    candidates++
                    val patch = overlays.patch(file, region) ?: continue
                    patches++
                    if (patch.bitmap != null) repaired++
                    patch.bitmap?.recycle()
                }
            }
            // "No candidate" and "patches all failed" need different messages in the UI.
            // An ink-only patch still counts: BubbleRenderer applies the sampled ink colour even
            // when no repair bitmap is needed.
            AppLogger.log("Typesetting",
                "prepare ${folder.name}: pages=${pages.size} candidates=$candidates patches=$patches repaired=$repaired")
            when {
                patches > 0 -> FolderTypesetResult.READY
                candidates > 0 -> FolderTypesetResult.NO_RESULT
                else -> FolderTypesetResult.EMPTY
            }
        }
}