package com.manga.translate.library

import com.manga.translate.model.FolderReadingMode
import com.manga.translate.platform.AppLogger
import com.manga.translate.rendering.TypesetOverlays
import com.manga.translate.rendering.TypesetRegion
import com.manga.translate.rendering.TypesetStrategy
import com.manga.translate.settings.NormalBubbleRenderSettings
import com.manga.translate.settings.SettingsStore
import com.manga.translate.storage.TranslationStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class TypesetOptions(
    val page: File? = null,
    val rebuild: TypesetStrategy? = null,
    // A queued rebuild must never apply an old selection to a newly assigned ID.
    val originals: Set<TypesetCandidate> = emptySet()
)

internal data class FolderTypesetResult(
    val prepared: Int = 0,
    val failures: Set<Int> = emptySet(),
    val missing: String? = null
)

internal data class TypesetCandidate(val owner: File, val id: Int, val text: String, val region: TypesetRegion)

internal class FolderTypesetter(
    private val repository: LibraryRepository,
    private val translations: TranslationStore,
    private val settings: SettingsStore,
    private val overlays: TypesetOverlays,
    private val preferences: LibraryPreferencesGateway
) {

    /** Seam bubbles are stored on the upper page only. Include just its spilling regions. */
    private fun candidates(pages: List<File>, index: Int, webtoon: Boolean, selected: File?,
                           settings: NormalBubbleRenderSettings): List<TypesetCandidate> {
        val file = pages[index]
        val next = if (webtoon) pages.getOrNull(index + 1) else null
        if (!translations.contains(file)) return emptyList()
        val page = translations.inspect(file) ?: throw java.io.IOException("Unreadable translation for ${file.name}")
        return page.bubbles.mapNotNull { bubble ->
            val region = TypesetRegion.from(bubble, page.width, page.height, settings, next = next)
                ?: return@mapNotNull null
            if (selected != null && file != selected && region.seam?.neighbor != selected) return@mapNotNull null
            TypesetCandidate(file, bubble.id, bubble.text, region)
        }
    }

    suspend fun preview(folder: File, selected: File): List<TypesetCandidate> = withContext(Dispatchers.IO) {
        val pages = repository.listImages(folder)
        val webtoon = preferences.getReadingMode(folder) == FolderReadingMode.WEBTOON_SCROLL
        val render = settings.loadNormalBubbleRenderSettings()
        indices(pages, selected, webtoon).flatMap { candidates(pages, it, webtoon, selected, render) }
    }

    private fun indices(pages: List<File>, selected: File?, webtoon: Boolean): IntRange {
        if (selected == null) return pages.indices
        val index = pages.indexOf(selected)
        return (if (webtoon) index - 1 else index).coerceAtLeast(0)..index
    }

    suspend fun prepare(folder: File, options: TypesetOptions = TypesetOptions(),
                        progress: suspend (Int, Int) -> Unit): FolderTypesetResult = withContext(Dispatchers.IO) {
        val render = settings.loadNormalBubbleRenderSettings()
        val pages = repository.listImages(folder)
        val webtoon = preferences.getReadingMode(folder) == FolderReadingMode.WEBTOON_SCROLL
        val range = indices(pages, options.page, webtoon)
        if (!folder.isDirectory || options.page != null && range.isEmpty()) {
            return@withContext FolderTypesetResult(missing = options.page?.name ?: folder.name)
        }
        var prepared = 0
        var repaired = 0
        var styled = 0
        var missing = if (options.page == null) translations.missingSourceName(folder, pages) else null
        options.originals.firstOrNull { it.owner !in pages }?.let { return@withContext FolderTypesetResult(missing = it.owner.name) }
        val failures = sortedSetOf<Int>()
        for ((position, index) in range.withIndex()) {
            currentCoroutineContext().ensureActive()
            progress(position + 1, range.last - range.first + 1)
            val file = pages[index]
            if (!file.isFile) {
                missing = file.name
                continue
            }
            val items = try {
                candidates(pages, index, webtoon, options.page, render)
            } catch (e: java.io.IOException) {
                AppLogger.log("Typesetting", "Could not read page ${index + 1}", e)
                failures.add(index + 1)
                continue
            }
            if (options.originals.any { it.owner == file && it !in items }) {
                // A preceding queued translation or a manual edit changed the candidate.
                // Leave this page untouched so the user can review the new regions.
                failures.add(index + 1)
                continue
            }
            for (item in items) {
                currentCoroutineContext().ensureActive()
                val neighbor = item.region.seam?.neighbor
                if (neighbor != null && !neighbor.isFile) {
                    missing = neighbor.name
                    continue
                }
                val strategy = if (item in options.originals) TypesetStrategy.ORIGINAL else options.rebuild
                val patch = try {
                    overlays.patch(file, item.region, strategy)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.log("Typesetting", "Repair failed on page ${index + 1}", e)
                    null
                } catch (e: LinkageError) {
                    AppLogger.log("Typesetting", "Native repair unavailable", e)
                    null
                }
                if (patch == null) {
                    failures.add(index + 1)
                    if (neighbor != null) failures.add(index + 2)
                    continue
                }
                prepared++
                if (patch.bitmap != null) repaired++ else if (patch.ink != null) styled++
                patch.bitmap?.recycle()
            }
        }
        AppLogger.log("Typesetting", "prepare ${folder.name}: strategy=${options.rebuild} prepared=$prepared repaired=$repaired styleOnly=$styled failedPages=$failures")
        FolderTypesetResult(prepared, failures, missing)
    }
}
