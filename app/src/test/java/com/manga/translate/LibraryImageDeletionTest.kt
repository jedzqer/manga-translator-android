package com.manga.translate

import com.manga.translate.di.appContainer
import com.manga.translate.library.deleteImageAndSidecars
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class LibraryImageDeletionTest {
    private val store = org.robolectric.RuntimeEnvironment.getApplication().appContainer.translationStore

    @Test
    fun `deleting an image also deletes its translation and OCR sidecars`() {
        val directory = Files.createTempDirectory("library-image-delete").toFile()
        try {
            val image = File(directory, "page.jpg").apply { writeText("image") }
            val translation = File(directory, "page.json").apply { writeText("translation") }
            store.save(image, com.manga.translate.model.TranslationResult(image.name, 1, 1, emptyList()))
            val ocr = File(directory, "page.ocr.json").apply { writeText("ocr") }

            assertTrue(deleteImageAndSidecars(image, store, ocr))

            assertFalse(image.exists())
            assertFalse(store.contains(image))
            assertFalse(translation.exists())
            assertFalse(ocr.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `failing to delete an image retains its translation and OCR sidecars`() {
        val directory = Files.createTempDirectory("library-image-delete").toFile()
        try {
            val image = File(directory, "page.jpg").apply { mkdir() }
            File(image, "child").writeText("prevents deletion")
            val translation = File(directory, "page.json").apply { writeText("translation") }
            store.save(image, com.manga.translate.model.TranslationResult(image.name, 1, 1, emptyList()))
            val ocr = File(directory, "page.ocr.json").apply { writeText("ocr") }

            assertFalse(deleteImageAndSidecars(image, store, ocr))

            assertTrue(image.exists())
            assertTrue(store.contains(image))
            assertTrue(translation.exists())
            assertTrue(ocr.exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
