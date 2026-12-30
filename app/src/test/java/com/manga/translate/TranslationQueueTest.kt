package com.manga.translate

import com.manga.translate.background.QueueItem
import com.manga.translate.background.QueuePhase
import com.manga.translate.background.QueueResult
import com.manga.translate.background.TranslationQueue
import com.manga.translate.storage.TranslationTaskDescriptor
import com.manga.translate.settings.ApiSettings
import com.manga.translate.settings.destinationLabel
import com.manga.translate.settings.OcrApiSettings
import com.manga.translate.translation.ImageUploadApproval
import com.manga.translate.translation.Recovery
import com.manga.translate.translation.TranslationPause
import com.manga.translate.translation.translationUnit
import com.manga.translate.translation.forEachPreparedPageWindow
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class TranslationQueueTest {
    @Test fun backupTimeoutBlocksBothOperationsAndLeavesWaitingItemsHeld() = runBlocking {
        val queue = TranslationQueue()
        queue.append(item("running"))
        val run = requireNotNull(queue.claim())
        val cleanup = kotlinx.coroutines.Job()
        queue.trackWriter(cleanup)
        queue.append(item("waiting"))
        for (operation in listOf("import", "export")) {
            assertFalse(queue.withBackupPaused(25, { queue.finish(it, QueueResult.CANCELED) }) { error(operation) })
            assertNull(queue.claim())
        }
        cleanup.complete()
        assertTrue(queue.withBackupPaused(500, { error(run.taskId) }) {
            queue.hold(false)
            assertNull(queue.claim())
        })
        assertNull(queue.claim())
        queue.hold(false)
        assertEquals("waiting", queue.claim()?.item?.id)
    }

    @Test fun deploymentLabelsSeparatePathsWithoutDisplayingSecrets() {
        val api = ApiSettings("https://user@example.org/a/token?key=secret#fragment", "hidden", "m")
        val label = api.destinationLabel()
        assertNotEquals(label, api.copy(apiUrl = "https://example.org/b").destinationLabel())
        assertTrue(listOf("user", "private", "token", "secret", "hidden", "fragment").none { it in label })
    }

    private fun item(id: String) = QueueItem(id, TranslationTaskDescriptor("single", tasks = emptyList()))

    @Test fun waitingTaskCannotStartUploadingImagesOrChangeTheirDestinationWithoutApproval() {
        val local = OcrApiSettings(true, "https://example.test", "key", "model", 30)
        val api = local.copy(useLocalOcr = false)
        val supplement = local.copy(apiSupplementEnabled = true)
        val vision = ApiSettings("https://vision.test", "key", "vl")
        val offline = ImageUploadApproval.capture(local, null)
        assertTrue(offline.allows(local))
        assertFalse(offline.allowsUpload(local))
        assertFalse(offline.allows(api))
        assertFalse(offline.allows(supplement))
        assertFalse(offline.allows(vision))
        val online = ImageUploadApproval.capture(supplement, vision)
        assertTrue(online.allowsUpload(supplement))
        assertFalse(online.allows(api))
        assertFalse(online.allows(supplement.copy(apiUrl = "https://different.test")))
        assertTrue(online.allows(vision))
        assertFalse(online.allows(vision.copy(modelName = "other")))
    }

    @Test fun onlyMatchingExecutionCanReleaseQueueAndWaitingOrderIsEditable() {
        val queue = TranslationQueue()
        queue.append(item("a"))
        val first = requireNotNull(queue.claim())
        assertNotEquals(first.item.id, first.taskId)
        listOf("b", "c", "d").forEach { queue.append(item(it)) }
        queue.promote("d")
        queue.remove("c")
        queue.remove("a")
        queue.phase(first.taskId, QueuePhase.PAUSED)
        assertNull(queue.claim())
        queue.phase(first.taskId, QueuePhase.AWAITING_ACK)
        assertNull(queue.claim())
        queue.hold(true)
        queue.finish(first.taskId, QueueResult.FAILED)
        assertNull(queue.claim())
        queue.hold(false)
        val second = requireNotNull(queue.claim())
        assertEquals("d", second.item.id)
        queue.finish(first.taskId, QueueResult.CANCELED)
        queue.phase(first.taskId, QueuePhase.PAUSED)
        assertEquals(second, queue.state.value.active)
        assertEquals("b", queue.state.value.waiting.single().id)
        queue.clearWaiting()
        assertEquals(second, queue.state.value.active)
        queue.finish(second.taskId, QueueResult.CANCELED)
        assertNull(queue.claim())
        assertEquals(QueueResult.FAILED, queue.state.value.history.last().second)
        assertTrue(TranslationQueue().state.value.history.isEmpty())
    }

    @Test fun pauseWaitsForOcrAndBatchCommitThenFlushesOnceAndResumesWithoutRepeating() = runBlocking {
        withTimeout(5000) {
            val events = mutableListOf<String>()
            val gate = TranslationPause(Recovery.NORMAL) { events.add("flush") }
            val ocr = CompletableDeferred<Unit>()
            val batch = CompletableDeferred<Unit>()
            fun worker(name: String, finish: CompletableDeferred<Unit>) = launch(gate, start = CoroutineStart.UNDISPATCHED) {
                translationUnit { finish.await(); events.add(name) }
                translationUnit { events.add("next-" + name) }
            }
            val a = worker("ocr", ocr)
            val b = worker("batch", batch)
            gate.pause()
            batch.complete(Unit)
            yield()
            assertEquals(listOf("batch"), events)
            ocr.complete(Unit)
            while (events.size < 3) yield()
            assertEquals(listOf("batch", "ocr", "flush"), events)
            gate.resume()
            a.join()
            b.join()
            assertEquals(listOf("next-batch", "next-ocr"), events.drop(3).sorted())
        }
    }

    @Test fun pauseBetweenFullWindowsPreservesWebtoonLookaheadAndNeverReplaysCommittedPages() = runBlocking {
        withTimeout(5000) {
            val files = List(6) { File("$it.jpg") }
            val prepared = mutableListOf<File>()
            val committed = mutableListOf<File?>()
            val paused = CompletableDeferred<Unit>()
            val gate = TranslationPause(Recovery.NORMAL) { paused.complete(Unit) }
            val worker = launch(gate) {
                forEachPreparedPageWindow(files, windowSize = 2, lookAhead = true,
                    prepare = { pages, _ -> prepared.addAll(pages); pages },
                    process = { pages, offset ->
                        committed.addAll(pages)
                        if (offset == 0) gate.pause()
                    })
            }
            paused.await()
            assertEquals(files.take(3), prepared)
            assertEquals(files.take(2), committed)
            gate.resume()
            worker.join()
            assertEquals(files, prepared)
            assertEquals(files, committed)
        }
    }

    @Test fun firstFlushCannotMarkASecondPauseDrainedAfterAnInterveningResume() = runBlocking {
        withTimeout(5000) {
            val allowOldFlush = CompletableDeferred<Unit>()
            val published = mutableListOf<Int>()
            var flushes = 0
            val gate = TranslationPause(Recovery.NORMAL) { isCurrentPause ->
                val generation = ++flushes
                if (generation == 1) allowOldFlush.await()
                if (isCurrentPause()) published.add(generation)
            }
            gate.pause()
            val blocked = launch(gate, start = CoroutineStart.UNDISPATCHED) { translationUnit { } }
            assertEquals(1, flushes)
            gate.resume()
            gate.enter()
            gate.pause()
            allowOldFlush.complete(Unit)
            yield()
            assertTrue(published.isEmpty())
            gate.leave()
            while (published.isEmpty()) yield()
            assertEquals(listOf(2), published)
            gate.resume()
            blocked.join()
        }
    }

    @Test fun pausedWorkerCanBeCanceledWithoutResuming() = runBlocking {
        val gate = TranslationPause(Recovery.NORMAL) { }
        gate.pause()
        val worker = launch(gate, start = CoroutineStart.UNDISPATCHED) { translationUnit { fail() } }
        assertTrue(worker.isActive)
        worker.cancelAndJoin()
        assertTrue(worker.isCancelled)
    }
}
