package com.manga.translate.library

import com.manga.translate.storage.importFixture
import android.content.Context
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import com.manga.translate.storage.PageProgressStatus
import com.manga.translate.storage.TranslationProgressStore
import com.manga.translate.translation.Recovery
import com.manga.translate.translation.shouldTranslateNormally
import com.manga.translate.storage.TranslationTaskPersistence
import com.manga.translate.translation.FolderTranslationTask
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.translation.shouldRecover
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TranslationStatusScannerTest {
    private val container = ApplicationProvider.getApplicationContext<Context>().appContainer
    private val repository = container.libraryRepository
    private val store = container.translationStore
    private val folder = repository.createFolder("status-scan-${System.nanoTime()}")!!
    private val progress = TranslationProgressStore(clock = { Long.MAX_VALUE })
    private val scanner = TranslationStatusScanner(repository, store, progress)

    @After fun cleanUp() { repository.deleteFolder(folder) }

    @Test fun actionsIncludeOnlyDistinctRecoverablePageSets() = runBlocking {
        suspend fun actions() = scanner.scan(folder) {}.actions
        fun image(name: String) = File(folder, "$name.png").apply { createNewFile() }
        val broken = image("broken")
        File(folder, "broken.json").writeText("broken")
        store.importFixture(folder)
        progress.update(folder, broken.name, PageProgressStatus.FAILED)
        assertTrue(actions().isEmpty())
        val done = image("done")
        store.save(done, TranslationResult(done.name, 10, 10, emptyList(), TranslationMetadata()))
        progress.update(folder, done.name, PageProgressStatus.FAILED)
        progress.update(folder, image("skipped").name, PageProgressStatus.SKIPPED)
        val manual = image("manual")
        store.save(manual, TranslationResult(manual.name, 10, 10,
            listOf(BubbleTranslation(1, RectF(), originalText = "source")),
            TranslationMetadata(mode = TranslationMetadata.MODE_MANUAL, status = PageTranslationStatus.PARTIAL)))
        progress.update(folder, manual.name, PageProgressStatus.FAILED)
        assertTrue(actions().isEmpty())
        val failed = image("missing")
        assertEquals(setOf(Recovery.MISSING), actions())
        progress.update(folder, failed.name, PageProgressStatus.FAILED)
        assertEquals(setOf(Recovery.FAILED), actions())
        image("another")
        assertEquals(setOf(Recovery.MISSING, Recovery.FAILED), actions())
    }

    @Test fun skipSurvivesNewImagesAndOnlyExplicitRetranslationIncludesIt() = runBlocking {
        val skipped = File(folder, "01.png").apply { writeText("first") }
        progress.update(folder, skipped.name, PageProgressStatus.SKIPPED)
        progress.flushAll()
        val added = File(folder, "02.png").apply { writeText("new") }
        val task = FolderTranslationTask(folder, listOf(skipped, added), false, false, false, false, TranslationLanguage.JA_TO_ZH)
        val descriptor = TranslationTaskPersistence.fromFolder(task)
        val records = progress.load(folder)
        assertEquals(listOf(added), task.images.filter { shouldTranslateNormally(false, records[it.name]?.status, null) })
        assertTrue(shouldTranslateNormally(true, records[skipped.name]?.status, null))
        assertEquals(null, descriptor.candidates(store, progress, Recovery.FAILED))
        assertEquals(listOf(added.absolutePath), descriptor.candidates(store, progress, Recovery.MISSING)?.tasks?.single()?.imagePaths)
        progress.update(folder, added.name, PageProgressStatus.FAILED)
        assertEquals(listOf(added.absolutePath), descriptor.candidates(store, progress, Recovery.FAILED)?.tasks?.single()?.imagePaths)
        store.save(added, TranslationResult(added.name, 1, 1, emptyList(), TranslationMetadata()))
        assertEquals(null, descriptor.candidates(store, progress, Recovery.MISSING))
        store.save(skipped, TranslationResult(skipped.name, 1, 1, emptyList(), TranslationMetadata(status = PageTranslationStatus.SKIPPED)))
        assertTrue(!shouldTranslateNormally(false, null, store.summaries(folder)[skipped.name]))
    }

    @Test fun collectionKeepsUnknownChaptersAndUsesInspectedActions() {
        val empty = ChapterSummary(folder, 0, null)
        val complete = ChapterSummary(folder, 3, 3)
        val inspected = ChapterSummary(folder, 3, 1, emptySet())
        val known = listOf(empty, complete, inspected)
        assertTrue(TranslationReport.Collection(known).actions.isEmpty())
        val unknown = ChapterSummary(folder, 4, null)
        assertTrue(!unknown.checked)
        assertTrue(TranslationReport.Collection(known + unknown).actions.isEmpty())
    }

    @Test fun categoriesUseActualContentAndKeepTaskAndSourceWarnings() = runBlocking {
        fun image(i: Int) = File(folder, "$i.png").apply { writeText("image") }
        val done = BubbleTranslation(0, RectF(), translatedText = "edited")
        val pending = BubbleTranslation(1, RectF(), originalText = "source")
        fun save(i: Int, vararg bubbles: BubbleTranslation, status: PageTranslationStatus = PageTranslationStatus.SUCCESS) {
            store.save(image(i), TranslationResult("$i.png", 10, 10, bubbles.toList(), TranslationMetadata(status = status)))
        }
        image(6)
        File(folder, "6.json").writeText("broken")
        store.importFixture(folder)
        save(1)
        save(2, done, pending)
        progress.update(folder, image(3).name, PageProgressStatus.FAILED, "timeout")
        save(4, status = PageTranslationStatus.SKIPPED)
        image(5)
        save(10, done)
        progress.update(folder, "10.png", PageProgressStatus.FAILED)
        File(folder, "10.png").appendText("changed")
        progress.update(folder, image(11).name, PageProgressStatus.SKIPPED)
        val result = scanner.scan(folder) {} as TranslationReport.Pages
        assertEquals(8, result.total)
        assertEquals(6, result.groups.size)
        val completed = result.groups.getValue(TranslationCategory.COMPLETE)
        assertEquals(listOf(1, 7), completed.map { it.number })
        assertTrue(completed.last().retryFailed && completed.last().sourceChanged)
        val partial = result.groups.getValue(TranslationCategory.PARTIAL).single()
        assertEquals(1, partial.translated)
        assertEquals(1, partial.pending)
        assertTrue(result.groups.getValue(TranslationCategory.FAILED).single().failedCandidate)
        assertTrue(!completed.last().failedCandidate)
        assertEquals("timeout", result.groups.getValue(TranslationCategory.FAILED).single().error)
        assertEquals(2, result.groups.getValue(TranslationCategory.SKIPPED).size)
        assertEquals("broken", File(folder, "6.json").readText())
    }

    @Test fun failedRecordRequiresRefillablePendingContentWhenAResultExists() = runBlocking {
        val pending = BubbleTranslation(1, RectF(), originalText = "source")
        for (index in 1..2) {
            val file = File(folder, "$index.png").apply { createNewFile() }
            val bubbles = if (index == 1) emptyList() else listOf(pending)
            store.save(file, TranslationResult(file.name, 10, 10, bubbles,
                TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD, status = PageTranslationStatus.FAILED)))
            progress.update(folder, file.name, PageProgressStatus.FAILED)
        }
        val result = scanner.scan(folder) {} as TranslationReport.Pages
        val failed = result.groups.getValue(TranslationCategory.FAILED)
        assertEquals(listOf(false, true), failed.map { it.failedCandidate })
    }

    @Test fun recoveryRequiresExplicitFailureAndProtectsEditsAndLegitimateEmptyResults() {
        val pending = BubbleTranslation(1, RectF(), originalText = "source")
        val edited = BubbleTranslation(2, RectF(), translatedText = "edited")
        val result = TranslationResult("1.png", 10, 10, listOf(pending, edited),
            TranslationMetadata(status = PageTranslationStatus.PARTIAL))
        val failed = PageProgressStatus.FAILED
        assertTrue(shouldRecover(failed, result, Recovery.FAILED))
        assertTrue(shouldRecover(failed, null, Recovery.FAILED))
        assertTrue(!shouldRecover(null, null, Recovery.FAILED))
        assertTrue(!shouldRecover(PageProgressStatus.SKIPPED, null, Recovery.MISSING))
        assertTrue(shouldRecover(null, null, Recovery.MISSING))
        assertTrue(!shouldRecover(failed, result.copy(bubbles = emptyList()), Recovery.FAILED))
        assertTrue(!shouldRecover(failed, result.copy(bubbles = listOf(edited)), Recovery.FAILED))
        assertTrue(!shouldRecover(failed, result.copy(metadata = result.metadata.copy(
            mode = TranslationMetadata.MODE_MANUAL)), Recovery.FAILED))
        assertTrue(!shouldRecover(failed, result.copy(metadata = result.metadata.copy(
            status = PageTranslationStatus.SKIPPED)), Recovery.FAILED))
    }

    @Test fun refreshUsesDatabaseAndReportsBatchesAfterLegacyFileChanges() = runBlocking {
        repeat(65) { File(folder, "$it.png").createNewFile() }
        val image = File(folder, "0.png")
        val file = File(folder, "0.json")
        file.writeText("""{"bubbles":[]}""")
        val stamp = file.lastModified()
        store.importFixture(folder)
        file.writeText("""{"invalid":[]}""")
        file.setLastModified(stamp)
        val checkpoints = mutableListOf<Int>()
        val report = scanner.scan(folder) { checkpoints += it.checked } as TranslationReport.Pages
        assertEquals(listOf(0, 32, 64), checkpoints)
        assertEquals(image, report.groups.getValue(TranslationCategory.COMPLETE).single().image)
        assertEquals(64, report.groups.getValue(TranslationCategory.MISSING).size)
        assertEquals(0, store.load(image)?.bubbles?.size)
    }

    @Test fun ignoredRegionsAndOldErrorsDoNotOverrideSavedContent() = runBlocking {
        val image = File(folder, "1.png").apply { writeText("source") }
        val blank = BubbleTranslation(1, RectF())
        val metadata = TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD)
        store.save(image, TranslationResult(image.name, 10, 10, listOf(blank), metadata))
        TranslationProgressStore(clock = { 1L }).apply {
            update(folder, image.name, PageProgressStatus.FAILED)
            flush(folder)
        }
        val report = scanner.scan(folder) {} as TranslationReport.Pages
        val page = report.groups.getValue(TranslationCategory.COMPLETE).single()
        assertEquals(0, page.pending)
        assertEquals(false, page.retryFailed)
        assertEquals(false, page.sourceChanged)
    }

    @Test fun validIndexDoesNotEnumerateTwentyThousandImages() = runBlocking {
        File(folder, ".folder-collection").createNewFile()
        val chapters = List(500) { File(folder, "c$it").apply { mkdir() } }
        chapters.forEach { chapter -> repeat(40) { File(chapter, "$it.png").createNewFile() } }
        suspend fun total() = (scanner.scan(folder) {} as TranslationReport.Collection).chapters.sumOf { it.total }
        assertEquals(20000, total())
        // A sentinel change with an unchanged timestamp must remain invisible until invalidated.
        for (chapter in chapters) {
            val stamp = chapter.lastModified()
            File(chapter, "extra.png").createNewFile()
            assertTrue(chapter.setLastModified(stamp))
        }
        assertEquals(20000, total())
        store.shelf.invalidate(chapters.first())
        assertEquals(20001, total())
        assertEquals(41, (scanner.scan(chapters.last()) {} as TranslationReport.Pages).total)
    }

    @Test fun collectionUsesChapterSummariesAndIgnoresMissingSourceImages() = runBlocking {
        File(folder, ".folder-collection").createNewFile()
        val chapter = File(folder, "a").apply { mkdir() }
        val image = File(chapter, "page.png").apply { createNewFile() }
        val broken = File(chapter, "broken.png").apply { createNewFile() }
        File(chapter, "broken.json").writeText("broken")
        store.importFixture(chapter)
        suspend fun summary() = (scanner.scan(folder) {} as TranslationReport.Collection).chapters.single()
        assertEquals(0, summary().completed)
        assertTrue(summary().actions.isEmpty())
        assertEquals(setOf(Recovery.MISSING), scanner.scan(folder, true) {}.actions)
        // A manual page is a completed shelf entry even when it contains pending bubbles.
        store.save(image, TranslationResult(image.name, 10, 10,
            listOf(BubbleTranslation.pending(0, RectF(), "pending")),
            TranslationMetadata(mode = TranslationMetadata.MODE_MANUAL, status = PageTranslationStatus.PARTIAL)))
        val skipped = File(chapter, "skipped.png").apply { createNewFile() }
        store.save(skipped, TranslationResult(skipped.name, 10, 10, emptyList(),
            TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD, status = PageTranslationStatus.SKIPPED)))
        store.shelf.invalidate(chapter)
        assertEquals(ChapterSummary(chapter, 3, 1, emptySet()), summary())
        image.appendText("source changed")
        assertEquals(1, summary().completed)
        assertTrue(image.delete())
        store.shelf.invalidate(chapter)
        assertEquals(ChapterSummary(chapter, 2, 0, emptySet()), summary())
        assertTrue(broken.isFile)
    }
}
