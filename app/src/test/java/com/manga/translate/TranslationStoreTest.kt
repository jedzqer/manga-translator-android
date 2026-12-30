package com.manga.translate

import com.manga.translate.storage.importFixture
import android.database.sqlite.SQLiteException
import android.graphics.RectF
import com.manga.translate.di.appContainer
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import com.manga.translate.storage.TranslationStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

internal data class SavedPageSnapshot(val result: TranslationResult, val updatedAt: Long)

internal fun TranslationStore.isTranslatedForDisplay(image: File): Boolean =
    summaries(image.absoluteFile.parentFile!!)[image.name]?.translated == true

internal fun TranslationStore.savedPageSnapshot(image: File): SavedPageSnapshot {
    val summary = summaries(requireNotNull(image.parentFile)).getValue(image.name)
    return SavedPageSnapshot(requireNotNull(load(image)), summary.updatedAt)
}

@RunWith(RobolectricTestRunner::class)
class TranslationStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val store = context.appContainer.translationStore

    @Test
    fun `display metadata agrees with full loading for current and legacy results`() {
        val cases = listOf(
            """{"metadata":{"mode":"standard","status":"success"},"bubbles":[]}""",
            """{"metadata":{"mode":"standard","status":"partial"},"bubbles":[]}""",
            """{"metadata":{"mode":"manual","status":"partial"},"bubbles":[]}""",
            """{"bubbles":[{"text":"legacy"}]}""",
            """{"bubbles":[{"originalText":"pending","translationState":"pending"}]}""",
            """{"metadata":null,"bubbles":[]}"""
        )
        val images = cases.mapIndexed { index, json ->
            folder.newFile("$index.json").writeText(json)
            folder.newFile("$index.jpg")
        }
        store.importFixture(folder.root)
        images.forEachIndexed { index, image ->
            val result = requireNotNull(store.load(image))
            assertEquals(cases[index],
                result.metadata.isManual() || result.metadata.status == PageTranslationStatus.SUCCESS,
                store.isTranslatedForDisplay(image))
        }
        assertEquals("legacy", store.load(images[3])!!.bubbles.single().translatedText)
    }

    @Test
    fun `repeated imports preserve user edits and never read back stale sidecars`() {
        val image = folder.newFile("001.jpg")
        val json = folder.newFile("001.json")
        val original = """{"bubbles":[{"id":4,"left":1,"top":2,"right":10,"bottom":20,"text":"旧译"}]}"""
        json.writeText(original)
        store.importFixture(folder.root)
        val migrated = requireNotNull(store.load(image))
        assertEquals("旧译", migrated.bubbles.single().translatedText)
        val edited = migrated.copy(bubbles = listOf(migrated.bubbles.single().withManualText("新译")))
        store.save(image, edited)
        assertEquals(original, json.readText())
        val saved = store.savedPageSnapshot(image)
        TranslationStore(context).use { reopened ->
            reopened.importFixture(folder.root)
            assertEquals(saved, reopened.savedPageSnapshot(image))
            assertEquals("新译", saved.result.bubbles.single().translatedText)
            assertFalse(reopened.saveIfAbsent(image, migrated))
            assertEquals(saved, reopened.savedPageSnapshot(image))
        }
    }

    @Test
    fun `pages with the same stem and different extensions stay independent`() {
        val jpg = folder.newFile("page.jpg")
        val png = folder.newFile("page.png")
        store.save(jpg, TranslationResult(jpg.name, 100, 100, emptyList()))
        store.save(png, TranslationResult(png.name, 200, 200, emptyList()))
        assertEquals(setOf(jpg.name, png.name), store.summaries(folder.root).keys)
        assertEquals(100, store.load(jpg)?.width)
        assertTrue(store.delete(jpg))
        assertFalse(store.contains(jpg))
        assertEquals(200, store.load(png)?.width)
        assertFalse(File(folder.root, "page.json").exists())
    }

    @Test
    fun `concurrent saveIfAbsent calls insert a page exactly once`() {
        val image = folder.newFile("concurrent.png")
        val start = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val writes = listOf(100, 200).associateWith { width ->
                workers.submit<Boolean> {
                    start.await()
                    store.saveIfAbsent(image, TranslationResult(image.name, width, 100, emptyList()))
                }
            }
            start.countDown()
            val winner = writes.filterValues { it.get(10, TimeUnit.SECONDS) }.keys.single()
            assertEquals(winner, store.load(image)?.width)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun `failed bubble insert rolls back the entire page replacement`() {
        withPendingPage { image, base ->
            val original = store.savedPageSnapshot(image)
            val edited = base.copy(width = 200, bubbles = base.bubbles.map { it.withManualText("新译") })
            store.database.execSQL("""
                CREATE TRIGGER fail_bubble BEFORE INSERT ON bubbles WHEN NEW.position=1
                BEGIN SELECT RAISE(ABORT, 'injected save failure'); END
            """)
            try {
                assertThrows(SQLiteException::class.java) { store.save(image, edited) }
            } finally {
                store.database.execSQL("DROP TRIGGER fail_bubble")
            }
            assertEquals(original, store.savedPageSnapshot(image))
        }
    }

    @Test
    fun `empty translations remove all pending bubbles from disk`() {
        withPendingPage { image, _ ->
            val merged = store.mergePending(image, emptyMap(), setOf(1, 2))!!
            assertTrue(merged.bubbles.isEmpty())
            assertTrue(store.load(image)!!.bubbles.isEmpty())
            assertEquals(PageTranslationStatus.SUCCESS, store.load(image)!!.metadata.status)
            assertTrue(store.isTranslatedForDisplay(image))
        }
    }

    @Test
    fun `refilling one bubble preserves partial status while another remains pending`() {
        withPendingPage { image, base ->
            store.mergePending(image, mapOf(1 to base.bubbles.first().withTranslationResult("译文")))
            assertEquals(PageTranslationStatus.PARTIAL, store.load(image)!!.metadata.status)
            assertFalse(store.isTranslatedForDisplay(image))
        }
    }

    @Test
    fun `partial empty response removes only its pending bubble`() {
        withPendingPage { image, base ->
            val addition = base.bubbles[1].withTranslationResult("译文")
            val merged = store.mergePending(image, mapOf(2 to addition), setOf(1))!!
            assertEquals(listOf(addition), merged.bubbles)
            assertEquals(merged.bubbles, store.load(image)!!.bubbles)
        }
    }

    @Test
    fun `late empty response preserves concurrent manual translation and deletion`() {
        withPendingPage { image, base ->
            val edited = base.bubbles[0].withTranslationResult("人工译文")
            store.save(image, base.copy(
                bubbles = listOf(edited),
                metadata = base.metadata.copy(status = PageTranslationStatus.PARTIAL)
            ))
            val merged = store.mergePending(
                image, mapOf(2 to base.bubbles[1].withTranslationResult("迟到译文")), setOf(1)
            )!!
            assertEquals(listOf(edited), merged.bubbles)
            val reloaded = store.load(image)!!
            assertEquals(listOf(edited), reloaded.bubbles)
            assertEquals(PageTranslationStatus.SUCCESS, reloaded.metadata.status)
        }
    }

    private fun withPendingPage(block: (File, TranslationResult) -> Unit) {
        val image = folder.newFile("pending.jpg")
        val base = TranslationResult(
            image.name, 100, 100,
            (1..2).map { BubbleTranslation.pending(it, RectF(0f, 0f, 10f, 10f), "source") },
            TranslationMetadata(mode = TranslationMetadata.MODE_STANDARD)
        )
        store.save(image, base)
        block(image, base)
    }

    @Test
    fun `saved translation remains readable after source change`() {
        val (image, original) = saveTranslatedPage()
        image.writeText("changed source image")
        assertFalse(original.result.metadata.matchesSource(image))
        assertEquals(original, store.savedPageSnapshot(image))
    }

    @Test
    fun `switching provider api format keeps existing translation usable`() {
        val (image, original) = saveTranslatedPage()
        val settings = context.appContainer.settingsStore
        for (format in listOf(ApiFormat.OPENAI_RESPONSES, ApiFormat.GEMINI, ApiFormat.OPENAI_COMPATIBLE)) {
            settings.save(settings.load().copy(apiFormat = format))
            assertEquals(format, settings.load().apiFormat)
            assertEquals(original, store.savedPageSnapshot(image))
        }
    }

    private fun saveTranslatedPage(): Pair<File, SavedPageSnapshot> {
        val image = folder.newFile("page.jpg").apply { writeText("source") }
        val metadata = TranslationMetadata(
            mode = TranslationMetadata.MODE_STANDARD,
            language = TranslationLanguage.JA_TO_ZH.name,
            promptAsset = "prompts/llm_prompts.json",
            apiFormat = ApiFormat.OPENAI_COMPATIBLE.prefValue,
            ocrCacheMode = "local|bubbles_and_text",
            status = PageTranslationStatus.SUCCESS
        ).withSourceFingerprint(image)
        val result = TranslationResult(
            image.name, 100, 100,
            listOf(BubbleTranslation.translated(0, RectF(0f, 0f, 10f, 10f), "译文", originalText = "source")),
            metadata
        )
        store.save(image, result)
        val page = store.savedPageSnapshot(image)
        assertEquals(result, page.result)
        return image to page
    }
}
