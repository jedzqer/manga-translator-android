package com.manga.translate

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.app.MainActivity
import com.manga.translate.di.appContainer
import com.manga.translate.library.confirmOcrRoute
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.ReadingTranslationSaveCoordinator
import com.manga.translate.storage.AppBackupManager
import com.manga.translate.storage.BackupLimitExceeded
import com.manga.translate.storage.TranslationTaskPersistence
import com.manga.translate.translation.FolderTranslationTask
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupSafetyDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val app = context.appContainer

    @Test fun restorePrefixCompareContentAndRejectOversizeBeforeOpeningOutput() = runBlocking {
        check(context.packageName.endsWith(".qa"))
        val repo = app.libraryRepository
        val folder = requireNotNull(repo.createFolder(".import-staging-" + java.util.UUID.randomUUID()))
        val image = File(folder, "1.png")
        val store = app.translationStore
        val editor = ReadingTranslationSaveCoordinator(store)
        val archive = File(context.cacheDir, "safe-backup.zip")
        val uri = Uri.fromFile(archive)
        val backup = AppBackupManager(context)
        val options = AppBackupManager.ExportOptions(true, false)
        try {
            image.writeText("before")
            val page = TranslationResult(image.name, 100, 100,
                listOf(BubbleTranslation.translated(1, RectF(0f, 0f, 40f, 40f), "edited")))
            editor.submit(image, page).await().getOrThrow()
            val id = store.revisions(listOf(image)).getValue(image)
            editor.submit(image, page).await().getOrThrow()
            assertFalse(store.saveResponse(image, page.copy(bubbles = emptyList()), id))
            backup.exportTo(uri, options)
            assertTrue(repo.deleteFolder(folder))
            assertTrue(folder.mkdirs())
            image.writeText("change")
            assertEquals(1, backup.importFrom(uri).conflicts)
            assertEquals("change", image.readText())
            assertFalse(store.contains(image))
            image.writeText("before")
            assertEquals(0, backup.importFrom(uri).conflicts)
            assertEquals("edited", store.load(image)?.bubbles?.single()?.translatedText)
            val size = archive.length()
            val oversized = File(folder, "large.png")
            RandomAccessFile(oversized, "rw").use { it.setLength(8L * 1024 * 1024 * 1024) }
            assertTrue(runCatching { backup.exportTo(uri, options) }.exceptionOrNull() is BackupLimitExceeded)
            assertEquals(size, archive.length())
        } finally {
            editor.closeAfterPending()
            archive.delete()
            repo.deleteFolder(folder)
        }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun missingUploadSourcesAreListedOnReentryAndNeverSubmitted() {
        check(context.packageName.endsWith(".qa"))
        val folder = requireNotNull(app.libraryRepository.createFolder("missing-" + System.nanoTime()))
        val files = (1..24).map { File(folder, "missing-page-with-long-name-$it.png") }
        val task = FolderTranslationTask(folder, files, false, false, false, true, TranslationLanguage.JA_TO_ZH)
        val descriptor = TranslationTaskPersistence.fromFolder(task)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                repeat(2) {
                    scenario.onActivity { activity ->
                        confirmOcrRoute(activity, listOf(descriptor)) { error("Submitted missing files") }
                    }
                    var clicked = false
                    val deadline = System.nanoTime() + 10_000_000_000L
                    while (!clicked && System.nanoTime() < deadline) {
                        Thread.sleep(100)
                        instrumentation.runOnMainSync {
                            for (view in WindowInspector.getGlobalWindowViews().asReversed()) {
                                val message = view.findViewById<TextView>(android.R.id.message) ?: continue
                                if (!message.text.contains(files.last().name)) continue
                                assertTrue(message.text.contains(files.first().name))
                                val ok = view.findViewById<Button>(android.R.id.button1)
                                if (!ok.isShown || ok.width == 0) continue
                                assertTrue(ok.isEnabled)
                                clicked = ok.performClick()
                                break
                            }
                        }
                    }
                    assertTrue(clicked)
                    instrumentation.waitForIdleSync()
                }
            }
        } finally {
            app.libraryRepository.deleteFolder(folder)
        }
    }
}
