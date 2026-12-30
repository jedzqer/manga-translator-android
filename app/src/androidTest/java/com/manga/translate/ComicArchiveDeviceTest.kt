package com.manga.translate

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.appContainer
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicArchiveDeviceTest {
    @Test fun rejectUnsafeEncryptedSplitOversizedAndTruncatedWithoutLeavingPages() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        val repository = context.appContainer.libraryRepository
        val before = repository.listFolders().toSet()
        for (fixture in listOf("unsafe.rar", "encrypted.7z", "volume.rar", "huge.rar", "ratio.7z", "wrong.rar")) {
            val source = File.createTempFile("comic", "-$fixture", context.cacheDir)
            try {
                test.context.assets.open("workflow/$fixture").use { input ->
                    source.outputStream().use { input.copyTo(it) }
                }
                val result = repository.importCbz(Uri.fromFile(source), riskAlreadyAccepted = true)
                result?.folder?.let { repository.deleteFolder(it) }
                assertEquals(fixture, null, result?.folder)
                assertEquals(before, repository.listFolders().toSet())
            } finally {
                source.delete()
            }
        }
    }

    @Test fun storedRar4Rar5AndSolid7zipImportInNaturalOrder() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        val repository = context.appContainer.libraryRepository
        for (extension in listOf("rar", "cbr", "cb7")) {
            val source = File.createTempFile("comic", ".$extension", context.cacheDir)
            try {
                test.context.assets.open("workflow/test.$extension").use { input ->
                    source.outputStream().use { input.copyTo(it) }
                }
                val result = repository.importCbz(Uri.fromFile(source), riskAlreadyAccepted = true)
                val folder = requireNotNull(result?.folder) { "$extension $result" }
                try {
                    val pages = repository.listImages(folder)
                    assertEquals(listOf("2.png", "10.png"), pages.map { it.name })
                    assertEquals(listOf(68L, 68L), pages.map { it.length() })
                } finally {
                    repository.deleteFolder(folder)
                }
            } finally {
                source.delete()
            }
        }
    }
}
