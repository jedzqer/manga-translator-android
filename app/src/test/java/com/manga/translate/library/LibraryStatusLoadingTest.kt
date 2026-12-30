package com.manga.translate.library

import com.manga.translate.storage.importFixture
import android.content.Context
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.FolderStatus
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import com.manga.translate.storage.TranslationStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryStatusLoadingTest {
    @Test fun `preview stays pending until a chapter query checks edits and deletion`() = runBlocking {
        withLoader { folder, loader, store ->
            val image = File(folder, "1.jpg").apply { writeText("image") }
            val result = TranslationResult(image.name, 10, 10, emptyList(),
                TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD))
            store.save(image, result)
            val first = loader.loadContent(folder) as FolderContent.Images
            assertFalse(first.items.single().statusLoaded)
            var refreshed = first
            loader.refreshContent(folder, first) { refreshed = it as FolderContent.Images }
            assertTrue(refreshed.items.single().statusLoaded)
            assertTrue(refreshed.items.single().translated)
            loader.refreshShelf(loader.buildFolderPreviewItems(listOf(folder)))
            assertEquals(FolderStatus.TRANSLATED, loader.buildFolderPreviewItems(listOf(folder)).single().status)
            store.save(image, result.copy(bubbles = listOf(BubbleTranslation.pending(1, RectF(), "pending"))))
            assertNotNull(store.load(image))
            loader.refreshContent(folder, refreshed) { refreshed = it as FolderContent.Images }
            assertFalse(refreshed.items.single().translated)
            store.save(image, result)
            loader.refreshContent(folder, refreshed) { refreshed = it as FolderContent.Images }
            assertTrue(refreshed.items.single().translated)
            assertTrue(store.delete(image))
            loader.refreshContent(folder, refreshed) { refreshed = it as FolderContent.Images }
            assertFalse(refreshed.items.single().translated)
            assertEquals(FolderStatus.UNTRANSLATED, loader.buildFolderPreviewItems(listOf(folder)).single().status)
        }
    }

    @Test fun `truncated translations stay unreadable and the shelf excludes them`() = runBlocking {
        withLoader { folder, loader, store ->
            val modes = listOf("standard" to "success", "manual" to "partial")
            val originals = modes.map { (mode, status) ->
                val image = File(folder, "$mode.jpg").apply { writeText("image") }
                val bytes = """{"metadata":{"mode":"$mode","status":"$status"},"bubbles":[{"id":1}""".toByteArray()
                val file = File(folder, "$mode.json")
                file.writeBytes(bytes)
                assertTrue(file.setLastModified(1_600_000_000_000L))
                Triple(image, bytes, file.lastModified())
            }

            store.importFixture(folder)

            val preview = loader.loadContent(folder) as FolderContent.Images
            assertTrue(preview.items.none { it.statusLoaded })
            var cached = preview
            loader.refreshContent(folder, preview) { cached = it as FolderContent.Images }
            assertEquals(modes.size, cached.items.size)
            assertTrue(cached.items.all { it.statusLoaded && !it.translated })
            val item = loader.refreshShelf(loader.buildFolderPreviewItems(listOf(folder))).single()
            assertEquals(FolderStatus.UNTRANSLATED, item.status)
            assertTrue(item.statusLoaded)
            for ((image, bytes, modified) in originals) {
                assertNull(store.load(image))
                assertFalse(store.summaries(folder).getValue(image.name).readable)
                val file = File(folder, image.nameWithoutExtension + ".json")
                assertArrayEquals(bytes, file.readBytes())
                assertEquals(modified, file.lastModified())
            }
        }
    }

    @Test fun `large directory publishes one immutable snapshot for all migrated pages`() = runBlocking {
        withLoader { folder, loader, store ->
            repeat(300) { index ->
                File(folder, "$index.jpg").writeText("image")
                File(folder, "$index.json").writeText("""{"bubbles":[{"text":"legacy"}]}""")
            }
            store.importFixture(folder)
            val content = loader.loadContent(folder) as FolderContent.Images
            val snapshots = mutableListOf<FolderContent.Images>()
            loader.refreshContent(folder, content) { snapshots += it as FolderContent.Images }
            assertTrue(content.items.none { it.statusLoaded })
            assertEquals(300, snapshots.single().items.size)
            assertTrue(snapshots.single().items.all { it.statusLoaded && it.translated })
            assertEquals("legacy", store.load(File(folder, "299.jpg"))!!.bubbles.single().translatedText)
        }
    }

    @Test fun `full image names distinguish a missing page from a saved page with the same stem`() = runBlocking {
        withLoader { folder, loader, store ->
            val image = File(folder, "1.jpg").apply { writeText("first") }
            File(folder, "1.png").writeText("second")
            store.save(image, TranslationResult(image.name, 10, 10, emptyList()))
            val content = loader.loadContent(folder)
            var checked = emptyMap<String, Boolean>()
            loader.refreshContent(folder, content) { refreshed ->
                checked = (refreshed as FolderContent.Images).items.associate { it.file.name to it.translated }
            }
            assertEquals(mapOf("1.jpg" to true, "1.png" to false), checked)
        }
    }

    @Test fun `collection loads chapter hints without checking translation files`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = LibraryRepository(context)
        val folder = repository.createCollection("status-test-${System.nanoTime()}")!!
        val preferences = LibraryPreferencesGateway(context, context.getSharedPreferences("status-test", 0), repository)
        val loader = LibraryPageLoader(repository, preferences, context.appContainer.translationStore)
        try {
            val chapter = repository.createChildFolder(folder, "chapter")!!
            File(chapter, "1.jpg").writeText("image")
            File(chapter, "1.json").writeText("""{"metadata":{"status":"success"}}""")
            val content = loader.loadContent(folder) as FolderContent.Chapters
            assertFalse(content.items.single().statusLoaded)
            var refreshed = content
            loader.refreshContent(folder, content) { refreshed = it as FolderContent.Chapters }
            assertEquals(1, refreshed.items.single().imageCount)
            assertTrue(refreshed.items.single().statusLoaded)
            assertEquals(FolderStatus.UNTRANSLATED, refreshed.items.single().status)
        } finally { folder.deleteRecursively() }
    }

    @Test fun `shelf tracks replacement and deletion without opening the chapter`() = runBlocking {
        withLoader { folder, loader, store ->
            val image = File(folder, "1.jpg").apply { writeText("image") }
            val result = TranslationResult(image.name, 10, 10, emptyList(),
                TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD))
            store.save(File(folder, "1.png"), result.copy(imageName = "1.png"))
            val initial = loader.refreshShelf(loader.buildFolderPreviewItems(listOf(folder))).single()
            assertEquals(1, initial.imageCount)
            assertEquals(FolderStatus.UNTRANSLATED, initial.status)
            fun status() = loader.buildFolderPreviewItems(listOf(folder)).single().also {
                assertTrue(it.statsLoaded && it.statusLoaded)
            }.status
            repeat(2) { store.save(image, result) }
            assertEquals(FolderStatus.TRANSLATED, status())
            store.save(image, result.copy(bubbles = listOf(BubbleTranslation.pending(1, RectF(), "pending"))))
            assertEquals(FolderStatus.UNTRANSLATED, status())
            store.save(image, result.copy(metadata = TranslationMetadata(mode = TranslationMetadata.MODE_MANUAL)))
            assertEquals(FolderStatus.TRANSLATED, status())
            assertTrue(store.delete(image))
            assertEquals(FolderStatus.UNTRANSLATED, status())
            assertTrue(store.delete(image, deleteImage = true))
            assertFalse(loader.buildFolderPreviewItems(listOf(folder)).single().statsLoaded)
            val empty = loader.refreshShelf(loader.buildFolderPreviewItems(listOf(folder))).single()
            assertEquals(0, empty.imageCount)
            assertEquals(FolderStatus.UNTRANSLATED, empty.status)
        }
    }

    @Test fun `indexed chapter follows rename and move and is removed with collection`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().appContainer
        val repo = app.libraryRepository
        val store = app.translationStore
        val loader = LibraryPageLoader(repo, app.libraryPreferencesGateway, store)
        val book = repo.createFolder("book-" + System.nanoTime())!!
        val collection = repo.createCollection("collection-" + System.nanoTime())!!
        try {
            val image = File(book, "1.jpg").apply { writeText("image") }
            repo.indexImportedImages(book)
            val chapter = repo.moveFolderToCollection(book, collection)!!
            val renamed = repo.renameFolder(chapter, "new_%")!!
            assertFalse(store.shelf.snapshot().containsKey(book))
            assertEquals(1, store.shelf.snapshot()[renamed]?.images)
            store.save(File(renamed, image.name), TranslationResult(image.name, 10, 10, emptyList()))
            val item = loader.refreshShelf(loader.buildFolderPreviewItems(listOf(collection))).single()
            assertEquals(1, item.chapterCount)
            assertEquals(1, item.imageCount)
            assertEquals(FolderStatus.TRANSLATED, item.status)
            assertTrue(repo.deleteFolder(collection))
            assertFalse(store.shelf.snapshot().containsKey(renamed))
        } finally {
            if (collection.exists()) repo.deleteFolder(collection)
            if (book.exists()) repo.deleteFolder(book)
        }
    }

    private suspend fun withLoader(block: suspend (File, LibraryPageLoader, TranslationStore) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = LibraryRepository(context)
        val folder = repository.createFolder("status-test-${System.nanoTime()}")!!
        val preferences = LibraryPreferencesGateway(context, context.getSharedPreferences(folder.name, 0), repository)
        val store = context.appContainer.translationStore
        try { block(folder, LibraryPageLoader(repository, preferences, store), store) }
        finally { repository.deleteFolder(folder) }
    }
}
