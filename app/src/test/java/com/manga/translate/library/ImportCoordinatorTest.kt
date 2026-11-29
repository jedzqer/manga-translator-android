package com.manga.translate.library

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.R
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ImportCoordinatorTest {
    @Test
    fun failedCollectionMoveClearsImportedFolderAndReportsFailureWhileRegularImportSucceeds() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = LibraryRepository(context)
        val preferences = LibraryPreferencesGateway(
            context,
            context.getSharedPreferences("library_prefs", Context.MODE_PRIVATE),
            repository
        )
        val ui = RecordingUi()
        val coordinator = ImportCoordinator(repository, preferences, LibraryDialogs(), ui)
        val collection = requireNotNull(repository.createCollection("Collection"))
        val marker = collection.listFiles()!!.single()
        // Simulate a collection becoming unavailable while its archive is being imported.
        ui.onShowProgress = { assertTrue(marker.delete()) }

        val archive = File(context.cacheDir, "chapter.cbz")
        val imageBytes = byteArrayOf(1, 2, 3, 4)
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("page.jpg"))
            zip.write(imageBytes)
            zip.closeEntry()
        }

        val scope = CoroutineScope(Job())
        try {
            suspend fun import(target: File?) {
                var finished = false
                coordinator.importFromArchiveOrPdf(
                    uiContext = context,
                    uri = Uri.fromFile(archive),
                    scope = scope,
                    riskAlreadyAccepted = true,
                    onConfirmMemoryRisk = { true },
                    onShowFolderList = {},
                    targetCollection = target,
                    onImportFinished = { finished = true }
                )
                withTimeout(10_000) {
                    while (!finished) {
                        shadowOf(Looper.getMainLooper()).idle()
                        delay(10)
                    }
                }
            }

            import(collection)
            assertEquals(listOf(R.string.import_failed), ui.errors)
            assertTrue(ui.successes.isEmpty())
            assertTrue(repository.listChildFolders(collection).isEmpty())
            assertEquals(listOf(collection), repository.listFolders())

            assertTrue(marker.createNewFile())
            ui.onShowProgress = {}
            import(null)
            assertEquals(listOf(R.string.import_failed), ui.errors)
            assertEquals(listOf(context.getString(R.string.cbz_import_done, 1)), ui.successes)
            val folder = repository.listFolders().single { it != collection }
            assertArrayEquals(imageBytes, repository.listImages(folder).single().readBytes())
        } finally {
            scope.cancel()
        }
    }

    private class RecordingUi : LibraryUiCallbacks {
        val errors = mutableListOf<Int>()
        val successes = mutableListOf<String>()
        var onShowProgress: () -> Unit = {}

        override fun showToast(resId: Int) { errors.add(resId) }
        override fun showToastMessage(message: String) { successes.add(message) }
        override fun showImportProgress(messageRes: Int) = onShowProgress()
        override fun setFolderStatus(left: String, right: String) = Unit
        override fun clearFolderStatus() = Unit
        override fun setTranslationActionsEnabled(enabled: Boolean) = Unit
        override fun showApiError(code: String, detail: String?) = Unit
        override fun showModelError(
            content: String,
            useSystemOverlay: Boolean,
            onRetry: (() -> Unit)?,
            onSkip: (() -> Unit)?
        ) = Unit
        override fun refreshFolders() = Unit
        override fun refreshImages(folder: File) = Unit
        override fun isUiAttached() = true
        override fun isFragmentActive() = true
        override fun isAppInForeground() = true
        override fun isLibraryInForeground() = true
        override fun canShowSystemOverlay() = false
    }
}
