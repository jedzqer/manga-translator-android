package com.manga.translate.library

import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.bubbleCounts
import com.manga.translate.storage.PageProgressEntry
import com.manga.translate.storage.PageProgressStatus
import com.manga.translate.storage.TranslationProgressStore
import com.manga.translate.storage.TranslationStore
import com.manga.translate.storage.TranslationTaskDescriptor
import com.manga.translate.translation.Recovery
import com.manga.translate.translation.shouldRecover
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class TranslationCategory { COMPLETE, PARTIAL, FAILED, SKIPPED, MISSING, UNREADABLE }

internal data class StatusPage(
    val image: File,
    val number: Int,
    val category: TranslationCategory,
    val translated: Int = 0,
    val pending: Int = 0,
    val error: String? = null,
    val retryFailed: Boolean = false,
    val sourceChanged: Boolean = false,
    val failedCandidate: Boolean = false,
    val missingCandidate: Boolean = false
)

internal data class ChapterSummary(
    val folder: File,
    val total: Int,
    val completed: Int?,
    val actions: Set<Recovery> = emptySet(),
    val checked: Boolean = total == completed
)

internal sealed interface TranslationReport {
    val actions: Set<Recovery> get() = emptySet()
    data class Checking(val checked: Int, val total: Int) : TranslationReport
    data class Pages(val groups: Map<TranslationCategory, List<StatusPage>>) : TranslationReport {
        override val actions = buildSet {
            for (group in groups.values) for (page in group) {
                if (page.failedCandidate) add(Recovery.FAILED)
                else if (page.missingCandidate) add(Recovery.MISSING)
            }
        }
        val total = groups.values.sumOf { it.size }
        val completed = groups[TranslationCategory.COMPLETE].orEmpty().size
    }
    data class Collection(val chapters: List<ChapterSummary>) : TranslationReport {
        override val actions = chapters.flatMapTo(mutableSetOf()) { it.actions }
    }
    data object Error : TranslationReport
}

internal class TranslationStatusScanner(
    private val repository: LibraryRepository,
    private val store: TranslationStore,
    private val progress: TranslationProgressStore
) {
    suspend fun scan(
        folder: File, checkCandidates: Boolean = false, report: suspend (TranslationReport.Checking) -> Unit
    ): TranslationReport {
        if (repository.isCollectionFolder(folder)) {
            val chapters = repository.listChildFolders(folder)
            val snapshot = store.shelf.snapshot()
            return TranslationReport.Collection(chapters.mapIndexed { index, chapter ->
                currentCoroutineContext().ensureActive()
                if (index % 32 == 0) report(TranslationReport.Checking(index, chapters.size))
                val modified = chapter.lastModified()
                val stats = snapshot[chapter]?.takeIf { modified > 0 && it.modified == modified }
                    ?: store.shelf.rebuild(chapter, modified, repository.imageNames(chapter) ?: error("Cannot list chapter"))
                    ?: error("Chapter changed")
                if (checkCandidates && stats.completed < stats.images) {
                    val pages = scanPages(chapter) {}
                    ChapterSummary(chapter, pages.total, pages.completed, pages.actions, checked = true)
                } else ChapterSummary(chapter, stats.images, stats.completed)
            })
        }
        return scanPages(folder, report)
    }

    private suspend fun scanPages(
        folder: File, report: suspend (TranslationReport.Checking) -> Unit
    ): TranslationReport.Pages {
        val images = repository.listImages(folder)
        val summaries = store.summaries(folder)
        val records = progress.load(folder)
        val pages = images.mapIndexed { index, image ->
            currentCoroutineContext().ensureActive()
            if (index % 32 == 0) report(TranslationReport.Checking(index, images.size))
            inspect(image, index + 1, summaries[image.name], records[image.name])
        }
        return TranslationReport.Pages(pages.groupBy { it.category })
    }

    private fun inspect(
        image: File,
        number: Int,
        summary: TranslationStore.Summary?,
        record: PageProgressEntry?
    ): StatusPage {
        if (!image.isFile || !image.canRead()) return StatusPage(image, number, TranslationCategory.UNREADABLE)
        val failed = record?.status == PageProgressStatus.FAILED
        val skipped = record?.status == PageProgressStatus.SKIPPED
        val error = record?.lastError?.takeIf { failed && it.isNotBlank() }
        if (summary == null) {
            val category = when {
                failed -> TranslationCategory.FAILED
                skipped -> TranslationCategory.SKIPPED
                else -> TranslationCategory.MISSING
            }
            return StatusPage(image, number, category, error = error, failedCandidate = failed,
                missingCandidate = shouldRecover(record?.status, null, Recovery.MISSING))
        }
        val result = if (summary.readable) store.inspect(image) else null
        if (result == null) return StatusPage(image, number, TranslationCategory.UNREADABLE)
        val metadata = result.metadata
        val (translated, pending) = result.bubbleCounts()
        val category = when {
            translated == 0 && metadata.status == PageTranslationStatus.SKIPPED -> TranslationCategory.SKIPPED
            translated == 0 && metadata.status == PageTranslationStatus.FAILED -> TranslationCategory.FAILED
            pending == 0 -> TranslationCategory.COMPLETE
            translated == 0 && failed -> TranslationCategory.FAILED
            translated == 0 && skipped -> TranslationCategory.SKIPPED
            else -> TranslationCategory.PARTIAL
        }
        val changed = (metadata.sourceLastModified > 0 && metadata.sourceLastModified != image.lastModified()) ||
            (metadata.sourceFileSize > 0 && metadata.sourceFileSize != image.length())
        return StatusPage(image, number, category, translated, pending, error,
            retryFailed = category == TranslationCategory.COMPLETE && failed && record.updatedAt >= summary.updatedAt,
            sourceChanged = changed, failedCandidate = shouldRecover(record?.status, result, Recovery.FAILED),
            missingCandidate = shouldRecover(record?.status, result, Recovery.MISSING))
    }
}

/** Restrict both the approval and the queued work to current, readable candidates. */
internal suspend fun TranslationTaskDescriptor.candidates(
    store: TranslationStore, progress: TranslationProgressStore, mode: Recovery
): TranslationTaskDescriptor? {
    if (mode == Recovery.NORMAL) return this
    val filtered = tasks.mapNotNull { task ->
        val folder = File(task.folderPath)
        val records = progress.load(folder)
        val summaries = store.summaries(folder)
        val paths = task.imagePaths.filter { path ->
            currentCoroutineContext().ensureActive()
            val image = File(path)
            val status = records[image.name]?.status
            if (image.parentFile != folder || !image.isFile || !image.canRead()) return@filter false
            if (mode == Recovery.FAILED && status != PageProgressStatus.FAILED) return@filter false
            val result = if (image.name in summaries) store.inspect(image) ?: return@filter false else null
            shouldRecover(status, result, mode)
        }
        if (paths.isEmpty()) null else task.copy(force = false, imagePaths = paths)
    }
    return if (filtered.isEmpty()) null else copy(tasks = filtered, recovery = mode)
}
