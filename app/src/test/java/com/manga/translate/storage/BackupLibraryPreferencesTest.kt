package com.manga.translate.storage

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.library.LibraryPreferencesGateway
import com.manga.translate.library.LibraryRepository
import com.manga.translate.model.FolderReadingMode
import com.manga.translate.rendering.TypesetOverlays
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class BackupLibraryPreferencesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val migration = BackupLibraryPreferences

    @Test fun legacyPathsArePortableAndExistingValuesWinOnRetry() {
        val root = "/storage/emulated/0/Android/data/old.pkg/files/manga_library"
        val path = "$root/合集/manga_library"
        val windows = """D:\old\manga_library\合集\章"""
        val version = TypesetOverlays.CACHE_VERSION
        val upgraded = migration.library(mapOf(
            "folder_tags_$path" to setOf("标签"),
            "translation_style_$root/合集" to "",
            "translation_style_default" to "global",
            "folder_image_count_$windows" to 17,
            "folder_chapter_count_$windows" to 0,
            "folder_typeset_v${version}_$path" to true,
            "folder_typeset_v1_$windows" to true,
            "reading_horizontal_text_$path" to false,
            "reading_mode_$windows" to "standard",
            "folder:reading_mode/合集/章" to "webtoon_scroll",
            "export_as_cbz" to true
        ))
        assertEquals(mapOf(
            "folder:tags/合集/manga_library" to setOf("标签"),
            "folder:translation_style/合集" to "",
            "translation_style_default" to "global",
            "folder:image_count/合集/章" to 17,
            "folder:chapter_count/合集/章" to 0,
            "folder:typeset_v$version/合集/manga_library" to true,
            "folder:reading_mode/合集/章" to "webtoon_scroll",
            "export_format" to "CBZ"
        ), upgraded)
        migration.validateLibrary(upgraded)
        assertEquals(upgraded, migration.library(upgraded))
        assertEquals(mapOf("export_format" to "PDF"),
            migration.library(mapOf("export_format" to "PDF", "export_as_cbz" to true)))

        val progress = migration.progress(mapOf(path to 8, windows to 2, "page/合集/章" to 3))
        assertEquals(mapOf("page/合集/manga_library" to 8, "page/合集/章" to 3), progress)
        migration.validateProgress(progress)
        assertEquals(progress, migration.progress(progress))
    }

    @Test fun invalidKeysAndTypesAreRejectedBeforeImport() {
        for (path in listOf("../a", "a//b", "/outside", "C:/outside", "a\\b", "a/.", "")) {
            assertThrows(IllegalArgumentException::class.java) {
                migration.validateLibrary(mapOf("folder:tags/$path" to setOf("x")))
            }
            assertThrows(IllegalArgumentException::class.java) {
                migration.validateProgress(mapOf("page/$path" to 7))
            }
        }
        for ((key, value) in mapOf("folder:tags/book" to "x", "folder:image_count/book" to 3L,
            "folder:vl_direct/book" to 1, "export_format" to true)) {
            assertThrows(IllegalArgumentException::class.java) { migration.validateLibrary(mapOf(key to value)) }
        }
        for (value in listOf(-1, 3L, "7")) {
            assertThrows(IllegalArgumentException::class.java) { migration.validateProgress(mapOf("page/book" to value)) }
        }
    }

    @Test fun movingAndRenamingKeepChapterMetadataSeparateFromCollectionDefaults() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_move_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val progress = ReadingProgressStore(context)
        val collection = requireNotNull(repository.createCollection("合集"))
        val book = requireNotNull(repository.createFolder("book"))
        val other = requireNotNull(repository.createFolder("合集2"))
        val renamed = File(collection.parentFile, "新名")
        try {
            gateway.setTranslationStyle(book, "book style")
            gateway.setTranslationStyle(collection, "shared")
            gateway.setReadingMode(collection, FolderReadingMode.WEBTOON_SCROLL)
            gateway.setFolderTags(book, setOf("A"))
            gateway.setFolderTags(other, setOf("B"))
            progress.save(book, 9)
            progress.save(other, 2)
            val updates = mutableListOf<File>()
            val stop = gateway.observeTypesettingChanges { updates.add(it) }
            gateway.setTypesettingEnabled(book, true)
            shadowOf(Looper.getMainLooper()).idle()
            stop()
            assertEquals(listOf(book), updates)

            val chapter = requireNotNull(repository.moveFolderToCollection(book, collection))
            gateway.migrateFolderSettings(book, chapter)
            progress.migrateTree(book, chapter)
            assertNull(gateway.getTranslationStyle(book))
            assertEquals(0, progress.load(book))
            assertEquals("shared", gateway.getTranslationStyle(collection))
            assertEquals("shared", gateway.getTranslationStyle(chapter))
            assertEquals(FolderReadingMode.WEBTOON_SCROLL, gateway.getReadingMode(chapter))
            assertFalse(gateway.isTypesettingEnabled(collection))

            assertEquals(renamed, repository.renameFolder(collection, renamed.name))
            gateway.migrateFolderSettings(collection, renamed)
            progress.migrateTree(collection, renamed)
            val moved = File(renamed, chapter.name)
            assertEquals("shared", gateway.getTranslationStyle(moved))
            assertEquals(setOf("A"), gateway.getFolderTags(moved))
            assertTrue(gateway.isTypesettingEnabled(moved))
            assertEquals(9, progress.load(moved))
            gateway.clearFolderTreeSettings(renamed)
            progress.removeTree(renamed)
            assertTrue(gateway.getFolderTags(moved).isEmpty())
            assertEquals(0, progress.load(moved))
            assertEquals(setOf("B"), gateway.getFolderTags(other))
            assertEquals(2, progress.load(other))
        } finally {
            for (folder in listOf(book, collection, renamed, other)) folder.deleteRecursively()
        }
    }

    @Test fun metadataAndReadingProgressHaveDisjointKeys() {
        val prefs = context.getSharedPreferences(ReadingProgressStore.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt("__data_schema", 1).commit()
        val book = LibraryPaths(context).resolve("__data_schema")
        val progress = ReadingProgressStore(context)
        assertEquals(0, progress.load(book))
        progress.save(book, 19)
        assertEquals(19, progress.load(book))
        progress.removeTree(book)
        assertEquals(1, prefs.getInt("__data_schema", -1))
    }
}
