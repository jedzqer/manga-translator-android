package com.manga.translate.library

import android.database.sqlite.SQLiteException
import com.manga.translate.model.FolderItem
import com.manga.translate.model.FolderStatus
import com.manga.translate.model.ImageItem
import com.manga.translate.platform.AppLogger
import com.manga.translate.storage.ShelfStats
import com.manga.translate.storage.TranslationStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface FolderContent {
    data class Chapters(val items: List<FolderItem>) : FolderContent
    data class Images(val items: List<ImageItem>) : FolderContent
}

internal sealed interface FolderFilter {
    data class Status(val status: FolderStatus) : FolderFilter
    data class CustomTag(val tag: String) : FolderFilter
}

/** Disk reads and badge computation shared by the page's list/detail loaders. */
internal class LibraryPageLoader(
    private val repository: LibraryRepository,
    private val preferencesGateway: LibraryPreferencesGateway,
    private val translationStore: TranslationStore
) {
    suspend fun loadContent(folder: File): FolderContent {
        if (repository.isCollectionFolder(folder)) {
            // Opening a collection must not load every chapter's pages.
            return FolderContent.Chapters(buildFolderPreviewItems(repository.listChildFolders(folder)))
        }
        val items = repository.listImages(folder).map { image ->
            ImageItem(image, translated = false, statusLoaded = false)
        }
        return FolderContent.Images(items)
    }

    suspend fun refreshContent(folder: File, content: FolderContent, publish: suspend (FolderContent) -> Unit) {
        when (content) {
            is FolderContent.Chapters -> {
                val items = refreshShelf(content.items)
                if (items != content.items) publish(FolderContent.Chapters(items))
            }
            is FolderContent.Images -> {
                val summaries = try {
                    translationStore.summaries(folder)
                } catch (error: Exception) {
                    if (error !is SQLiteException && error !is IOException) throw error
                    // Keep badges pending if the chapter could not be checked.
                    AppLogger.log("Library", "Unable to read chapter summaries", error)
                    return
                }
                val items = content.items.map { page ->
                    ImageItem(page.file, summaries[page.file.name]?.translated == true)
                }
                currentCoroutineContext().ensureActive()
                if (items != content.items) publish(FolderContent.Images(items))
            }
        }
    }

    fun buildFolderPreviewItems(folders: List<File>): List<FolderItem> {
        val index = readIndex().orEmpty()
        return folders.map { folder ->
            val item = FolderItem(
                folder = folder, imageCount = 0, chapterCount = 0,
                isCollection = repository.isCollectionFolder(folder),
                status = FolderStatus.UNTRANSLATED,
                customTags = preferencesGateway.getFolderTags(folder).sortedWith(String.CASE_INSENSITIVE_ORDER),
                statsLoaded = false, statusLoaded = false
            )
            if (item.isCollection) item else index[folder]?.takeIf { it.modified > 0 && it.modified == folder.lastModified() }
                ?.let { item.withStats(it.images, 0, it.translated) } ?: item
        }
    }

    private fun readIndex(): Map<File, ShelfStats>? = try {
        translationStore.shelf.snapshot()
    } catch (error: SQLiteException) {
        AppLogger.log("Library", "Unable to read shelf index", error)
        null
    }

    // List chapter directories only after publishing the root folders. Never enumerate unchanged pages.
    suspend fun refreshShelf(items: List<FolderItem>): List<FolderItem> {
        if (items.all { it.statsLoaded }) return items
        val index = readIndex() ?: return items
        return items.map { item ->
            currentCoroutineContext().ensureActive()
            if (item.statsLoaded) return@map item
            val chapters = if (item.isCollection) repository.listChildFolders(item.folder) else listOf(item.folder)
            var count = 0
            var translated = chapters.isNotEmpty()
            for (chapter in chapters) {
                currentCoroutineContext().ensureActive()
                val modified = chapter.lastModified()
                if (modified == 0L) return@map item
                val stats = index[chapter]?.takeIf { it.modified == modified } ?: try {
                    val names = repository.imageNames(chapter) ?: return@map item
                    translationStore.shelf.rebuild(chapter, modified, names) ?: return@map item
                } catch (error: SQLiteException) {
                    AppLogger.log("Library", "Unable to index chapter", error)
                    return@map item
                }
                count += stats.images
                if (!stats.translated) translated = false
            }
            item.withStats(count, if (item.isCollection) chapters.size else 0, translated)
        }
    }

    private fun FolderItem.withStats(images: Int, chapters: Int, translated: Boolean) = copy(
        imageCount = images, chapterCount = chapters, statsLoaded = true, statusLoaded = true,
        status = if (translated) FolderStatus.TRANSLATED else FolderStatus.UNTRANSLATED
    )
}
