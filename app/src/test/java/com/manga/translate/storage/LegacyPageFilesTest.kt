package com.manga.translate.storage

import com.manga.translate.di.appContainer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LegacyPageFilesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = context.appContainer.translationStore
    private val repository = context.appContainer.libraryRepository

    @Test fun openingAndReadingLeaveLegacyFilesAlone() {
        val book = requireNotNull(repository.createFolder("book"))
        val image = legacyPage(book, "old")
        TranslationStore(context).use { reopened ->
            assertFalse(reopened.contains(image))
            assertTrue(reopened.summaries(book).isEmpty())
        }
        assertTrue(File(book, "001.json").isFile)
    }

    private fun legacyPage(folder: File, text: String, stem: String = "001"): File {
        File(folder, "$stem.json").writeText("""{"bubbles":[{"id":5,"text":"$text"}]}""")
        return File(folder, "$stem.jpg").apply { createNewFile() }
    }

    private fun translation(image: File) = store.load(image)?.bubbles?.single()?.translatedText

    @Test
    fun sameStemAndReservedNamesDoNotMixPagesWithChapterDataOrOcr() {
        val folder = requireNotNull(repository.createFolder("book"))
        val jpg = File(folder, "001.jpg").apply { writeText("jpg") }
        val png = File(folder, "001.png").apply { writeText("png") }
        val synopsis = File(folder, "synopsis.jpg").apply { createNewFile() }
        File(folder, "synopsis.json").writeText("""{"synopsis":"plot"}""")
        File(folder, "001.json").writeText("""{"image":"001.png","bubbles":[{"translatedText":"translated"}]}""")
        File(folder, "001.ocr.json").writeText("""{"image":"001.jpg","metadata":{"cacheMode":"local"},"bubbles":[]}""")
        store.importFixture(folder)
        assertFalse(store.contains(jpg))
        assertFalse(store.contains(synopsis))
        assertEquals("translated", translation(png))
        val ocr = context.appContainer.ocrStore
        assertTrue(ocr.ocrFileFor(jpg).isFile)
        assertFalse(ocr.ocrFileFor(png).exists())
        assertEquals("local", ocr.load(jpg)?.cacheMode)
        assertTrue(store.delete(synopsis, deleteImage = true))
        assertEquals("plot", SynopsisStore().load(folder))
        assertTrue(store.delete(jpg, deleteImage = true))
        assertTrue(File(folder, "001.json").isFile)
        assertEquals("translated", translation(png))
    }

    @Test
    fun movingRenamingAndDeletingACollectionOnlyAffectsItsOwnPages() {
        val book = requireNotNull(repository.createFolder("book"))
        val series = requireNotNull(repository.createCollection("series_%"))
        val neighbor = requireNotNull(repository.createCollection("series_%2"))
        val other = legacyPage(requireNotNull(repository.createChildFolder(neighbor, "book")), "相邻合集")
        val original = legacyPage(book, "本章")
        store.importFixture(book)
        store.importFixture(other.parentFile!!)

        val moved = requireNotNull(repository.moveFolderToCollection(book, series))
        val movedImage = File(moved, original.name)
        assertFalse(store.contains(original))
        assertEquals("本章", translation(movedImage))

        val renamed = requireNotNull(repository.renameFolder(series, "series"))
        val renamedImage = File(renamed, "book/001.jpg")
        assertFalse(store.contains(movedImage))
        assertEquals("本章", translation(renamedImage))
        assertEquals("相邻合集", translation(other))

        assertTrue(repository.deleteFolder(renamed))
        assertFalse(store.contains(renamedImage))
        assertEquals("相邻合集", translation(other))
    }
}

internal fun TranslationStore.importFixture(folder: File) {
    val key = LibraryPaths(RuntimeEnvironment.getApplication()).key(folder)
    for ((name, page) in LegacyPageFiles.legacyPages(folder)) database.writePage(key, name, page, replace = false)
}
