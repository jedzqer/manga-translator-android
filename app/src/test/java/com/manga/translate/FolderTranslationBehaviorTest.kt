package com.manga.translate

import com.manga.translate.storage.importFixture
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Looper
import com.manga.translate.di.appContainer
import com.manga.translate.library.LibraryUiCallbacks
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.AppLanguage
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.OcrBubble
import com.manga.translate.model.OcrMetadata
import com.manga.translate.model.PageOcrResult
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.platform.PromptAssetResolver
import com.manga.translate.platform.TranslationCancellationRegistry
import com.manga.translate.settings.ApiSettings
import com.manga.translate.storage.PageProgressStatus
import com.manga.translate.translation.buildDetectionStrategyTag
import com.manga.translate.translation.FolderOcrPreparation
import com.manga.translate.translation.FolderPageTranslationExecutor
import com.manga.translate.translation.FolderTranslationGlossary
import com.manga.translate.translation.FolderTranslationScheduler
import com.manga.translate.translation.PageResultCommitter
import com.manga.translate.translation.PageTranslationExecutionResult
import com.manga.translate.translation.PendingBubbleChanges
import com.manga.translate.translation.PreparedStandardPage
import com.manga.translate.translation.Recovery
import com.manga.translate.translation.RetranslationSnapshot
import com.manga.translate.translation.TranslationPause
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class FolderTranslationBehaviorTest {
    @Test
    fun `single and merged requests bound concurrency and merge independent glossary snapshots`() {
        for ((full, batchSize) in listOf(false to 1, false to 2, true to 2)) {
            withFixture(6, concurrency = 2, batchSize = batchSize) { f ->
                val entered = CountDownLatch(2)
                val release = CountDownLatch(1)
                val releaseSecond = CountDownLatch(1)
                val active = AtomicInteger()
                val peak = AtomicInteger()
                val requests = AtomicInteger()
                val blockedPage = AtomicInteger(-1)
                val secondPage = AtomicInteger(-1)
                val firstSnapshots = Collections.synchronizedList(mutableListOf<Set<String>>())
                f.dispatch { payload ->
                    if (payload.has("text")) return@dispatch f.response(JSONObject().put("synopsis", "").put("glossary_used", JSONObject()))
                    val inFlight = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, inFlight) }
                    try {
                        val request = requests.incrementAndGet()
                        if (request <= 2) {
                            val page = payload.getJSONArray("items").getJSONObject(0)
                                .getString("text").substringAfterLast('_').toInt()
                            (if (request == 1) blockedPage else secondPage).set(page)
                            firstSnapshots.add(payload.getJSONObject("glossary").keys().asSequence().toSet())
                            entered.countDown()
                            check((if (request == 1) release else releaseSecond).await(20, TimeUnit.SECONDS))
                        }
                        // Every already-saved page must have durable glossary additions.
                        // Observe pages before the glossary so concurrent commits cannot
                        // compare a newly saved page against an older glossary snapshot.
                        val savedPages = f.images.withIndex().filter {
                            f.container.translationStore.load(it.value) != null
                        }
                        val durable = f.container.glossaryStore.load(f.folder, f.targetKey)
                        savedPages.forEach { (index, _) ->
                            assertEquals("译名$index", durable["term_source_$index"])
                        }
                        f.translationResponse(payload)
                    } finally {
                        active.decrementAndGet()
                    }
                }
                try {
                    val task = f.start(full)
                    f.await { entered.count == 0L }
                    assertEquals(2, peak.get())
                    assertEquals(listOf(setOf("existing"), setOf("existing")), firstSnapshots.toList())
                    releaseSecond.countDown()
                    // Force the later request to be saved before the first completes.
                    f.await { f.container.translationStore.load(f.images[secondPage.get()]) != null }
                    assertNull(f.container.translationStore.load(f.images[blockedPage.get()]))
                    release.countDown()
                    f.finish(task)
                    assertTrue(peak.get() <= 2)
                    assertEquals(if (batchSize == 1) 6 else 3, requests.get())
                    assertEquals(mapOf("existing" to "保留") + (0..5).associate { "term_source_$it" to "译名$it" },
                        f.container.glossaryStore.load(f.folder, f.targetKey))
                    f.images.forEach { assertNotNull(f.container.translationStore.load(it)) }
                    assertEquals(f.context.getString(R.string.translation_done), com.manga.translate.platform.GlobalTaskProgressStore.state.value.detail)
                } finally {
                    release.countDown()
                    releaseSecond.countDown()
                }
            }
        }
    }

    @Test
    fun `user cancellation stops queued work preserves completed data and releases task ownership`() {
        withFixture(120, concurrency = 2) { f ->
            val existing = f.saveExisting()
            val entered = CountDownLatch(2)
            val release = CountDownLatch(1)
            f.dispatch { payload ->
                entered.countDown()
                check(release.await(20, TimeUnit.SECONDS))
                f.translationResponse(payload)
            }
            try {
                val task = f.start()
                f.await { entered.count == 0L }
                assertTrue(TranslationCancellationRegistry.requestCancel())
                f.finish(task)
                assertTrue(task.isCancelled)
                assertEquals(f.context.getString(R.string.translation_canceled), com.manga.translate.platform.GlobalTaskProgressStore.state.value.detail)
                assertTrue(f.ui.enabled.get())
                assertFalse(TranslationCancellationRegistry.requestCancel())
                assertEquals(2, f.server.requestCount)
                assertEquals(existing, f.container.translationStore.savedPageSnapshot(f.images.first()))
                f.images.drop(1).forEach { assertNull(f.container.translationStore.load(it)) }
                assertEquals(mapOf("existing" to "保留"), f.container.glossaryStore.load(f.folder, f.targetKey))
                assertTrue(f.container.translationProgressStore.fileFor(f.folder).exists())
                // The same coordinator accepts another task after cancellation cleanup.
                val next = f.start(images = f.images.take(1))
                f.finish(next)
                assertFalse(next.isCancelled)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `request failure keeps earlier success and prior translation and aborts later requests`() {
        withFixture(5) { f ->
            val existing = f.saveExisting()
            f.dispatch { payload ->
                val source = payload.getJSONArray("items").getJSONObject(0).getString("text")
                if (source == "source_2") MockResponse().setResponseCode(401).setBody("denied")
                else f.translationResponse(payload)
            }
            f.finish(f.start())
            assertEquals(2, f.server.requestCount)
            assertNotNull(f.ui.error.get())
            assertEquals(f.context.getString(R.string.translation_failed), com.manga.translate.platform.GlobalTaskProgressStore.state.value.detail)
            assertEquals(existing, f.container.translationStore.savedPageSnapshot(f.images.first()))
            assertEquals("translated:source_1", f.container.translationStore.load(f.images[1])?.bubbles?.single()?.translatedText)
            f.images.drop(2).forEach { assertNull(f.container.translationStore.load(it)) }
            assertEquals(mapOf("existing" to "保留", "term_source_1" to "译名1"),
                f.container.glossaryStore.load(f.folder, f.targetKey))
            val progress = runBlocking { f.container.translationProgressStore.load(f.folder) }
            assertEquals(com.manga.translate.storage.PageProgressStatus.SAVED, progress[f.images[1].name]?.status)
            f.images.drop(2).forEach { assertEquals(com.manga.translate.storage.PageProgressStatus.FAILED, progress[it.name]?.status) }
        }
    }

    @Test
    fun `invalid model response skips only its group and completes the tail`() {
        for ((full, batchSize) in listOf(false to 1, false to 2, true to 1, true to 2)) {
            withFixture(5, batchSize = batchSize) { f ->
                f.dispatch { payload ->
                    if (payload.has("text")) return@dispatch f.response(JSONObject().put("synopsis", "").put("glossary_used", JSONObject()))
                    val source = payload.getJSONArray("items").getJSONObject(0).getString("text")
                    if (source == "source_0") f.response(JSONObject().put("items", JSONArray()))
                    else f.translationResponse(payload)
                }
                val task = f.start(full)
                f.finish(task)
                assertFalse(task.isCancelled)
                assertNull(f.ui.error.get())
                assertEquals(1, f.ui.modelErrors.get())
                assertEquals(f.context.getString(R.string.translation_done), com.manga.translate.platform.GlobalTaskProgressStore.state.value.detail)
                val progress = runBlocking { f.container.translationProgressStore.load(f.folder) }
                f.images.forEachIndexed { index, image ->
                    val result = requireNotNull(f.container.translationStore.load(image))
                    if (index < batchSize) {
                        assertEquals(PageTranslationStatus.SKIPPED, result.metadata.status)
                        assertEquals(com.manga.translate.storage.PageProgressStatus.SKIPPED, progress[image.name]?.status)
                    } else {
                        assertEquals("translated:source_$index", result.bubbles.single().translatedText)
                        assertEquals(com.manga.translate.storage.PageProgressStatus.SAVED, progress[image.name]?.status)
                    }
                }
            }
        }
    }

    @Test
    fun `partial refill failure preserves completed bubbles and continues later pages`() {
        for (full in listOf(false, true)) {
            withFixture(3, batchSize = 2) { f ->
                val image = f.images.first()
                val partial = f.pipeline.buildBlankTranslationResult(
                    PageOcrResult(image, 100, 100, emptyList()), TranslationMetadata.MODE_STANDARD,
                    "prompts/llm_prompts.json", TranslationLanguage.JA_TO_ZH
                ).copy(bubbles = listOf(
                    BubbleTranslation(5, RectF(1f, 1f, 30f, 30f), "old", "preserved"),
                    BubbleTranslation.pending(6, RectF(40f, 40f, 90f, 90f), "pending")
                )).let { it.copy(metadata = it.metadata.copy(status = PageTranslationStatus.PARTIAL)) }
                runBlocking { f.pipeline.saveResult(image, partial) }
                val before = f.container.translationStore.savedPageSnapshot(image)
                val analysisText = StringBuffer()
                val refills = AtomicInteger()
                f.dispatch { payload ->
                    if (payload.has("text")) {
                        analysisText.append(payload.getString("text"))
                        return@dispatch f.response(JSONObject().put("synopsis", "").put("glossary_used", JSONObject()))
                    }
                    val items = payload.getJSONArray("items")
                    if (items.getJSONObject(0).getString("text") == "refill_source") {
                        refills.incrementAndGet()
                        assertEquals(1, items.length())
                        f.response(JSONObject().put("items", JSONArray()))
                    } else f.translationResponse(payload)
                }
                f.finish(f.start(full))
                assertEquals(full, analysisText.contains("source_0"))
                assertTrue(refills.get() > 0)
                assertEquals(before, f.container.translationStore.savedPageSnapshot(image))
                assertEquals(PageTranslationStatus.PARTIAL, f.container.translationStore.load(image)?.metadata?.status)
                f.images.drop(1).forEach { assertNotNull(f.container.translationStore.load(it)) }
                assertNull(f.ui.error.get())
                assertEquals(1, f.ui.modelErrors.get())
                assertEquals(f.context.getString(R.string.translation_done), com.manga.translate.platform.GlobalTaskProgressStore.state.value.detail)
            }
        }
    }

    @Test
    fun delayedSingleMergedAndFullResponsesPreserveReaderSaves() {
        for (full in listOf(false, true)) for (count in 1..2) withFixture(count, batchSize = count) { f ->
            val image = f.images.first()
            val store = f.container.translationStore
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            f.dispatch { payload ->
                if (payload.has("text")) return@dispatch f.response(JSONObject().put("synopsis", "").put("glossary_used", JSONObject()))
                entered.countDown()
                assertTrue(release.await(15, TimeUnit.SECONDS))
                f.translationResponse(payload)
            }
            val job = f.start(full)
            val edit = try {
                f.await { entered.count == 0L }
                val manual = f.pipeline.buildBlankTranslationResult(PageOcrResult(image, 100, 100, emptyList()),
                    TranslationMetadata.MODE_MANUAL, "", TranslationLanguage.JA_TO_ZH)
                val editor = com.manga.translate.reader.ReadingTranslationSaveCoordinator(store)
                try {
                    val bubble = BubbleTranslation.translated(8, RectF(1f, 1f, 9f, 9f), "reader")
                    runBlocking { editor.submit(image, manual.copy(bubbles = listOf(bubble))).await().getOrThrow() }
                } finally {
                    editor.closeAfterPending()
                }
                store.savedPageSnapshot(image)
            } finally {
                release.countDown()
            }
            f.finish(job)
            assertEquals(edit, store.savedPageSnapshot(image))
            if (count > 1) assertTrue(store.contains(f.images.last()))
        }
    }

    @Test
    fun `concurrent manual edits survive successful invalid and timed out refills`() {
        for (response in listOf("success", "invalid", "timeout")) {
            withFixture(1) { f ->
                val image = f.images.single()
                val store = f.container.translationStore
                val base = f.pipeline.buildBlankTranslationResult(
                    PageOcrResult(image, 100, 100, emptyList()), TranslationMetadata.MODE_STANDARD,
                    "prompts/llm_prompts.json", TranslationLanguage.JA_TO_ZH
                ).copy(
                    bubbles = listOf(
                        BubbleTranslation.translated(
                            5, RectF(1f, 1f, 30f, 30f), "preserved", originalText = "old"
                        ),
                        BubbleTranslation.pending(6, RectF(40f, 10f, 90f, 30f), "manual"),
                        BubbleTranslation.pending(7, RectF(40f, 35f, 90f, 60f), "move"),
                        BubbleTranslation.pending(8, RectF(40f, 65f, 90f, 90f), "delete")
                    )
                ).let { it.copy(metadata = it.metadata.copy(status = PageTranslationStatus.PARTIAL)) }
                store.save(image, base)
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                f.dispatch { payload ->
                    if (payload.has("text")) return@dispatch f.response(JSONObject().put("synopsis", "").put("glossary_used", JSONObject()))
                    val items = payload.getJSONArray("items")
                    assertEquals(listOf(6, 7, 8), (0 until items.length()).map { items.getJSONObject(it).getInt("id") })
                    entered.countDown()
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                    when (response) {
                        "success" -> f.translationResponse(payload)
                        "timeout" -> f.translationResponse(payload).setBodyDelay(31, TimeUnit.SECONDS)
                        else -> f.response(JSONObject().put("items", JSONArray()
                            .put(JSONObject().put("id", 6).put("translation", ""))
                            .put(JSONObject().put("id", 7).put("text", "refill_source"))
                            .put(JSONObject().put("id", 8).put("translation", "late"))))
                    }
                }

                val task = f.start(full = response == "success")
                val manual = base.bubbles[1].withTranslationResult("manual edit")
                val moved = base.bubbles[2].copy(rect = RectF(33f, 42f, 95f, 70f))
                val edited = base.copy(bubbles = listOf(base.bubbles.first(), manual, moved))
                val savedEdit = try {
                    f.await { entered.count == 0L }
                    store.save(image, edited)
                    store.savedPageSnapshot(image)
                } finally {
                    release.countDown()
                }
                f.finish(task, timeoutSeconds = 45)

                val reloaded = store.load(image)!!
                if (response == "success") {
                    assertEquals(PageTranslationStatus.SUCCESS, reloaded.metadata.status)
                    assertEquals(edited.bubbles.take(2), reloaded.bubbles.take(2))
                    val filled = reloaded.bubbles.last()
                    assertEquals(7, filled.id)
                    assertEquals(moved.rect, filled.rect)
                    assertEquals("translated:refill_source", filled.translatedText)
                    assertEquals(3, reloaded.bubbles.size)
                    assertTrue(store.isTranslatedForDisplay(image))
                    assertTrue(f.pipeline.hasValidTranslation(image))
                } else {
                    assertEquals(savedEdit, store.savedPageSnapshot(image))
                    assertEquals(edited.bubbles, reloaded.bubbles)
                    assertEquals(PageTranslationStatus.PARTIAL, reloaded.metadata.status)
                    assertFalse(store.isTranslatedForDisplay(image))
                    assertFalse(f.pipeline.hasValidTranslation(image))
                }

                if (response == "timeout") {
                    val progress = runBlocking { f.container.translationProgressStore.load(f.folder) }
                    assertEquals(PageProgressStatus.FAILED, progress[image.name]?.status)
                    assertNotNull(f.ui.error.get())
                    val retryRequests = AtomicInteger()
                    f.dispatch { payload ->
                        val item = payload.getJSONArray("items").let {
                            assertEquals(1, it.length())
                            it.getJSONObject(0)
                        }
                        assertEquals(7, item.getInt("id"))
                        assertEquals("refill_source", item.getString("text"))
                        retryRequests.incrementAndGet()
                        f.response(JSONObject().put("items", JSONArray()
                            .put(JSONObject().put("id", 7).put("translation", ""))))
                    }
                    f.finish(f.start())
                    assertEquals(1, retryRequests.get())
                    val completed = store.load(image)!!
                    assertEquals(edited.bubbles.take(2), completed.bubbles)
                    assertEquals(PageTranslationStatus.SUCCESS, completed.metadata.status)
                    assertTrue(store.isTranslatedForDisplay(image))
                    assertTrue(f.pipeline.hasValidTranslation(image))
                }
            }
        }
    }

    @Test
    fun `reader and background merge glossary additions from concurrent requests`() {
        withFixture(2) { f ->
            val (backgroundImage, readingImage) = f.images
            val store = f.container.translationStore
            val base = f.pipeline.buildBlankTranslationResult(
                PageOcrResult(readingImage, 100, 100, emptyList()), TranslationMetadata.MODE_STANDARD,
                "prompts/llm_prompts.json", TranslationLanguage.JA_TO_ZH
            ).let { blank ->
                blank.copy(
                    bubbles = listOf(BubbleTranslation.pending(1, RectF(10f, 10f, 90f, 90f), "reader")),
                    metadata = blank.metadata.copy(status = PageTranslationStatus.PARTIAL)
                )
            }
            store.save(readingImage, base)
            val glossary = f.container.glossaryStore
            val otherTarget = if (f.targetKey == "en") "ru" else "en"
            glossary.save(f.folder, mapOf("shared" to "其他语言"), otherTarget)
            val backgroundEntered = CountDownLatch(1)
            val releaseBackground = CountDownLatch(1)
            f.dispatch { payload ->
                val item = payload.getJSONArray("items").getJSONObject(0)
                assertEquals(setOf("existing"), payload.getJSONObject("glossary").keys().asSequence().toSet())
                val source = item.getString("text")
                val terms = if (source == "source_0") {
                    backgroundEntered.countDown()
                    assertTrue(releaseBackground.await(20, TimeUnit.SECONDS))
                    JSONObject().put("background", "后台").put("shared", "后台译名")
                } else {
                    assertEquals("refill_source", source)
                    JSONObject().put("reader", "阅读器").put("shared", "阅读器译名")
                }
                f.response(JSONObject()
                    .put("items", JSONArray().put(JSONObject().put("id", item.getInt("id")).put("translation", source)))
                    .put("glossary_used", terms))
            }

            val background = f.start(images = listOf(backgroundImage))
            try {
                f.await { backgroundEntered.count == 0L }
                val reading = f.scope.async {
                    f.container.createReadingEmptyBubbleCoordinator().process(readingImage, f.folder, base)
                }
                f.finish(reading)
                assertTrue(runBlocking { reading.await() }?.translatedByLlm == true)
                assertEquals("阅读器译名", glossary.load(f.folder, f.targetKey)["shared"])
            } finally {
                releaseBackground.countDown()
            }
            f.finish(background)
            assertEquals(
                mapOf("existing" to "保留", "reader" to "阅读器", "background" to "后台", "shared" to "阅读器译名"),
                glossary.load(f.folder, f.targetKey)
            )
            assertEquals(mapOf("shared" to "其他语言"), glossary.load(f.folder, otherTarget))
        }
    }

    @Test
    fun `refill commit reports failure when the page result was removed`() {
        withFixture(1) { f ->
            f.saveExisting()
            val image = f.images.single()
            assertTrue(f.container.translationStore.delete(image))
            val progress = f.container.translationProgressStore
            val committer = PageResultCommitter(f.pipeline, progress) {}
            runBlocking {
                val changes = PendingBubbleChanges(emptyMap(), setOf(1))
                assertTrue(committer.commit(f.folder, image, PageTranslationExecutionResult.Refill(changes), null))
                assertEquals(PageProgressStatus.FAILED, progress.load(f.folder)[image.name]?.status)
            }
            assertFalse(f.container.translationStore.contains(image))
        }
    }

    @Test
    fun `recovery leaves partially unreadable migrated translations untouched`() {
        withFixture(2) { f ->
            val (complete, image) = f.images
            val store = f.container.translationStore
            val file = File(f.folder, image.nameWithoutExtension + ".json")
            val pending = JSONObject()
                .put("id", 1).put("left", 0).put("top", 0).put("right", 10).put("bottom", 10)
                .put("originalText", "source").put("translationState", "pending")
            val json = JSONObject().put("bubbles", JSONArray().put(pending))
            File(f.folder, complete.nameWithoutExtension + ".json").writeText(json.toString())
            val unreadable = json.put("bubbles", JSONArray().put(pending).put("invalid bubble")).toString()
            file.writeText(unreadable)
            store.importFixture(f.folder)
            assertTrue(f.pipeline.canRecover(complete, PageProgressStatus.FAILED, Recovery.FAILED))
            // Retain displayable content without allowing automatic recovery to replace the page.
            val saved = store.savedPageSnapshot(image)
            assertNull(store.inspect(image))
            assertEquals(1, store.load(image)?.bubbles?.single()?.id)
            assertFalse(f.pipeline.canRecover(image, PageProgressStatus.FAILED, Recovery.FAILED))
            assertFalse(f.pipeline.canRecover(image, null, Recovery.MISSING))

            val progress = f.container.translationProgressStore
            val committer = PageResultCommitter(f.pipeline, progress) {}
            runBlocking(TranslationPause(Recovery.FAILED) {}) {
                val result = PageTranslationExecutionResult.Refill(PendingBubbleChanges(emptyMap(), setOf(1)))
                assertTrue(committer.commit(f.folder, image, result, null))
                assertEquals(PageProgressStatus.FAILED, progress.load(f.folder)[image.name]?.status)
            }
            assertEquals(saved, store.savedPageSnapshot(image))
            assertEquals(unreadable, file.readText())
        }
    }

    @Test
    fun `recovery stays retryable until all pending bubbles are resolved`() {
        withFixture(1) { f ->
            val image = f.images.single()
            val store = f.container.translationStore
            val progress = f.container.translationProgressStore
            val committer = PageResultCommitter(f.pipeline, progress) {}
            val completed = BubbleTranslation(1, RectF(0f, 0f, 10f, 10f), "translated source", "已有译文")
            val pending = BubbleTranslation.pending(2, RectF(10f, 10f, 20f, 20f), "pending source")
            val otherPending = pending.copy(id = 3)
            f.saveExisting()
            val base = requireNotNull(store.load(image)).copy(
                bubbles = listOf(completed, pending, otherPending),
                metadata = TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD, status = PageTranslationStatus.PARTIAL)
            )
            store.save(image, base)
            val original = store.savedPageSnapshot(image)

            runBlocking(TranslationPause(Recovery.FAILED) {}) {
                assertTrue(committer.commit(f.folder, image, PageTranslationExecutionResult.Preserve(), null))
                assertEquals(original, store.savedPageSnapshot(image))
                assertEquals(PageProgressStatus.FAILED, progress.load(f.folder)[image.name]?.status)

                val addition = pending.withTranslationResult("补填译文")
                val partlyFilled = PageTranslationExecutionResult.Refill(PendingBubbleChanges(mapOf(2 to addition), emptySet()))
                assertTrue(committer.commit(f.folder, image, partlyFilled, null))
                val status = progress.load(f.folder)[image.name]?.status
                assertEquals(PageProgressStatus.FAILED, status)
                assertTrue(f.pipeline.canRecover(image, status, Recovery.FAILED))

                val removed = PageTranslationExecutionResult.Refill(PendingBubbleChanges(emptyMap(), setOf(3)))
                assertFalse(committer.commit(f.folder, image, removed, null))
                assertEquals(PageProgressStatus.SAVED, progress.load(f.folder)[image.name]?.status)
                assertEquals(listOf(completed, addition), store.load(image)?.bubbles)
            }
        }
    }

    @Test
    fun `forced prepared batch replaces complete and partial results with new page geometry`() {
        for (editDuringRequest in listOf(false, true)) withFixture(2, batchSize = 2) { f ->
            f.saveExisting()
            val existing = requireNotNull(f.container.translationStore.load(f.images.first()))
            runBlocking {
                f.pipeline.saveResult(f.images[1], existing.copy(
                    imageName = f.images[1].name,
                    bubbles = listOf(
                        BubbleTranslation(5, RectF(1f, 1f, 30f, 30f), "old", "preserved"),
                        BubbleTranslation.pending(6, RectF(40f, 40f, 90f, 90f), "pending")
                    ),
                    metadata = existing.metadata.copy(status = PageTranslationStatus.PARTIAL)
                ))
            }
            f.dispatch { payload ->
                val items = payload.getJSONArray("items")
                assertEquals(listOf("source_0", "source_1"),
                    (0 until items.length()).map { items.getJSONObject(it).getString("text") })
                if (editDuringRequest) f.container.translationStore.save(f.images.first(), existing.copy(
                    bubbles = listOf(BubbleTranslation.translated(7, RectF(0f, 0f, 10f, 10f), "late edit")),
                    metadata = existing.metadata.copy(mode = TranslationMetadata.MODE_MANUAL)))
                f.translationResponse(payload)
            }
            val glossary = FolderTranslationGlossary(
                f.container.glossaryStore, f.container.extractStateStore, f.container.llmClient
            ) { f.targetKey }
            val preparation = FolderOcrPreparation(f.context, f.pipeline, f.settings) { _, _ -> }
            val executor = FolderPageTranslationExecutor(
                f.pipeline, f.settings, f.container.libraryPreferencesGateway, f.ui,
                f.container.createPendingBubbleRetranslator(), glossary
            ) { message, _ -> error("Unexpected model error: $message") }
            val scheduler = FolderTranslationScheduler(
                f.pipeline, f.settings, f.container.translationProgressStore, preparation, executor, glossary
            )
            val counts = mutableListOf<Pair<Int, Int>>()
            // Feed newly prepared OCR at the extraction boundary, without invoking native detection.
            val summary = runBlocking(RetranslationSnapshot(f.container.translationStore.revisions(f.images))) {
                scheduler.executePreparedStandardPages(
                    pages = f.images,
                    preparedPages = f.images.mapIndexed { index, image ->
                        PreparedStandardPage(image, PageOcrResult(image, 100, 100,
                            listOf(OcrBubble(0, RectF(10f, 10f, 90f, 90f), "source_$index"))))
                    },
                    folder = f.folder,
                    force = true,
                    glossaryProcessingEnabled = true,
                    useVlDirectTranslate = false,
                    language = TranslationLanguage.JA_TO_ZH,
                    glossary = glossary.loadScopedGlossary(f.folder),
                    glossaryMutex = Mutex()
                ) { processed, failed -> counts.add(processed to failed) }
            }
            f.serverError.get()?.let { throw AssertionError("Request assertion failed", it) }
            assertFalse(summary.hasFailures)
            assertEquals(0, summary.failedCount)
            assertEquals(2 to 0, counts.last())
            assertEquals(1, f.server.requestCount)
            f.images.forEachIndexed { index, image ->
                val result = requireNotNull(f.container.translationStore.load(image))
                if (editDuringRequest && index == 0) {
                    assertEquals("late edit", result.bubbles.single().translatedText)
                    return@forEachIndexed
                }
                assertEquals(PageTranslationStatus.SUCCESS, result.metadata.status)
                val bubble = result.bubbles.single()
                assertEquals(0, bubble.id)
                assertEquals(RectF(10f, 10f, 90f, 90f), bubble.rect)
                assertEquals("translated:source_$index", bubble.translatedText)
            }
        }
    }

    private fun withFixture(count: Int, concurrency: Int = 1, batchSize: Int = 1, action: (Fixture) -> Unit) {
        Fixture(count, concurrency, batchSize).use(action)
    }

    private class Fixture(count: Int, concurrency: Int, batchSize: Int) : AutoCloseable {
        val context: Context = RuntimeEnvironment.getApplication()
        val container = context.appContainer
        val settings = container.settingsStore
        val server = MockWebServer()
        val folder: File
        val images: List<File>
        val pipeline = container.createTranslationPipeline()
        val targetKey: String
        val ui = TestUi()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val serverError = AtomicReference<Throwable?>()
        val coordinator by lazy { container.createFolderTranslationCoordinator(pipeline, ui,
                com.manga.translate.platform.GlobalTaskProgressStore.begin(java.util.UUID.randomUUID().toString(), "Translation", "Preparing")) }

        init {
            context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE).edit().clear().commit()
            settings.saveAppLanguage(AppLanguage.SIMPLIFIED_CHINESE)
            settings.saveApiTimeoutSeconds(30)
            settings.saveApiRetryCount(0)
            settings.saveMaxConcurrency(concurrency)
            settings.saveTranslationBatchPages(batchSize)
            server.start()
            settings.save(ApiSettings(server.url("/").toString(), "key", "model", ApiFormat.OPENAI_COMPATIBLE))
            settings.saveOcrApiSettings(settings.loadOcrApiSettings().copy(
                useLocalOcr = false, apiUrl = server.url("/").toString(), apiKey = "key", modelName = "ocr-test"
            ))
            targetKey = PromptAssetResolver.translationTargetKey(context)
            folder = requireNotNull(container.libraryRepository.createFolder("behavior_${System.nanoTime()}"))
            images = List(count) { File(folder, "%04d.png".format(it)) }
            val cacheMode = "api|${buildDetectionStrategyTag(100, 100)}|bubbles_and_text"
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                images.forEachIndexed { index, image ->
                    image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    container.ocrStore.save(image, PageOcrResult(image, 100, 100,
                        listOf(OcrBubble(0, RectF(10f, 10f, 90f, 90f), "source_$index")), cacheMode,
                        OcrMetadata(cacheMode = cacheMode, language = TranslationLanguage.JA_TO_ZH.name, engineModel = "api:${settings.loadResolvedOcrApiSettings().cacheIdentity()}|masked-tiles-v1")))
                }
            } finally { bitmap.recycle() }
            container.glossaryStore.save(folder, mapOf("existing" to "保留"), targetKey)
        }

        fun dispatch(handler: (JSONObject) -> MockResponse) {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = try {
                    val messages = JSONObject(request.body.readUtf8()).getJSONArray("messages")
                    val content = messages.getJSONObject(messages.length() - 1).get("content")
                    if (content is JSONArray) {
                        MockResponse().setBody(JSONObject().put("choices", JSONArray().put(
                            JSONObject().put("message", JSONObject().put("content", "refill_source")))).toString())
                    } else {
                        val text = content as String
                        handler(JSONObject(text.substring(text.indexOf('{'))))
                    }
                } catch (error: Throwable) {
                    serverError.compareAndSet(null, error)
                    MockResponse().setResponseCode(400)
                }
            }
        }

        fun response(content: JSONObject) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content.toString())))).toString())

        fun translationResponse(payload: JSONObject): MockResponse {
            val items = payload.getJSONArray("items")
            val output = JSONArray()
            val glossary = JSONObject()
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                val source = item.getString("text")
                output.put(JSONObject().put("id", item.getInt("id")).put("translation", "translated:$source"))
                glossary.put("term_$source", "译名${source.substringAfterLast('_')}")
            }
            return response(JSONObject().put("items", output).put("glossary_used", glossary))
        }

        fun saveExisting(): SavedPageSnapshot {
            pipeline.saveResult(images.first(), pipeline.buildBlankTranslationResult(
                PageOcrResult(images.first(), 100, 100, emptyList()), TranslationMetadata.MODE_STANDARD,
                "prompts/llm_prompts.json", TranslationLanguage.JA_TO_ZH))
            return container.translationStore.savedPageSnapshot(images.first())
        }

        fun start(full: Boolean = false, images: List<File> = this.images): Job = requireNotNull(coordinator.translateFolder(
            scope, folder, images, false, full, true, false, TranslationLanguage.JA_TO_ZH) { ui.enabled.set(it) })

        fun await(timeoutSeconds: Long = 30, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
            while (!condition() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            serverError.get()?.let { throw AssertionError("Request assertion failed", it) }
            assertTrue("Task timed out: ${ui.error.get()}", condition())
        }

        fun finish(task: Job, timeoutSeconds: Long = 30) = await(timeoutSeconds) { task.isCompleted }

        override fun close() {
            scope.cancel()
            server.shutdown()
            container.libraryPreferencesGateway.clearFolderSettings(folder)
            container.libraryRepository.deleteFolder(folder)
        }
    }

    private class TestUi : LibraryUiCallbacks {
        val error = AtomicReference<String?>()
        val enabled = AtomicReference(true)
        val modelErrors = AtomicInteger()
        override fun setFolderStatus(left: String, right: String) = Unit
        override fun clearFolderStatus() = Unit
        override fun setTranslationActionsEnabled(enabled: Boolean) = Unit
        override fun showToast(resId: Int) = Unit
        override fun showToastMessage(message: String) = Unit
        override fun showApiError(code: String, detail: String?) { error.set("$code: $detail") }
        override fun showModelError(content: String, useSystemOverlay: Boolean, onRetry: (() -> Unit)?, onSkip: (() -> Unit)?) {
            modelErrors.incrementAndGet()
            onSkip?.invoke()
        }
        override fun refreshFolders() = Unit
        override fun refreshImages(folder: File) = Unit
        override fun isUiAttached() = true
        override fun isFragmentActive() = true
        override fun isAppInForeground() = true
        override fun isLibraryInForeground() = true
        override fun canShowSystemOverlay() = false
    }
}
