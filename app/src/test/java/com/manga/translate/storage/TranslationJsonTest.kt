package com.manga.translate.storage

import android.graphics.RectF
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.BubbleTranslationState
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TranslationJsonTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun migrationKeepsSourceFingerprintAndInfersMissingLegacyStatus() {
        val file = folder.newFile("001.json")
        val raw = """{
            "metadata":{"version":1,"sourceLastModified":1234,"sourceFileSize":5678,"language":"ja"},
            "bubbles":[{"text":"旧译"},{"text":""},{"id":5,"originalText":"原文","translatedText":"译文",
              "translationState":"translated","source":"manual","ownerImageName":"000.jpg",
              "left":-10,"top":20,"right":80,"bottom":140,"maskContour":[0,0.2,0.1,0.5,0.8,1]}]
        }"""
        file.writeText(raw)
        val (result, updatedAt, readable) = TranslationJson.legacy(file, "001.jpg")
        assertTrue(readable)
        assertEquals(file.lastModified(), updatedAt)
        assertEquals(raw, file.readText())
        assertEquals("001.jpg", result.imageName)
        assertEquals(TranslationMetadata(1234L, 5678L, language = "ja", version = 1, status = PageTranslationStatus.PARTIAL),
            result.metadata)
        val (first, second, third) = result.bubbles
        assertEquals(BubbleTranslation.translated(0, RectF(), "旧译"), first)
        assertEquals(BubbleTranslationState.PENDING, second.translationState)
        assertEquals("000.jpg", third.ownerImageName)
        assertEquals(RectF(-10f, 20f, 80f, 140f), third.rect)
        assertEquals("原文", third.originalText)
        assertEquals("译文", third.translatedText)
        assertEquals(BubbleSource.MANUAL, third.source)
        assertArrayEquals(floatArrayOf(0f, .2f, .1f, .5f, .8f, 1f), third.maskContour, 0f)
    }

    @Test fun damagedInputRetainsDisplayableBubblesAndIoFailureAbortsImport() {
        val file = folder.newFile("page.json")
        for (raw in listOf("broken", "{}", """{"bubbles":false}""")) {
            file.writeText(raw)
            val page = TranslationJson.legacy(file, "page.png")
            assertFalse(page.readable)
            assertTrue(page.result.bubbles.isEmpty())
        }
        file.writeText("""{"bubbles":[false,{"text":"显示"},null]}""")
        val page = TranslationJson.legacy(file, "page.png")
        assertFalse(page.readable)
        assertEquals(BubbleTranslation.translated(1, RectF(), "显示"), page.result.bubbles.single())
        assertThrows(IOException::class.java) { TranslationJson.legacy(File(folder.root, "gone.json"), "gone.jpg") }
    }

    @Test fun backupRoundTripPreservesCrossPageGeometryEmptyTranslationsAndOriginalMetadata() {
        val contour = floatArrayOf(-.25f, 0f, .75f, .25f, 1f, 1.25f)
        val metadata = TranslationMetadata(
            sourceLastModified = 1_800_000_000_123L, sourceFileSize = 3_000_000_000L, mode = "manual",
            language = "ja", promptAsset = "old/prompt", apiFormat = "gemini", ocrCacheMode = "api",
            version = 1, status = PageTranslationStatus.PARTIAL, styleFingerprint = "style"
        )
        val first = BubbleTranslation(4, RectF(-2.5f, 52f, 102f, 133.25f), "改行\n原文", "译文\r\n第二行",
            BubbleTranslationState.TRANSLATED, BubbleSource.MANUAL, contour, "000.webp")
        val empty = BubbleTranslation(9, RectF(5f, 10f, 30f, 60f), "", "", BubbleTranslationState.TRANSLATED)
        val page = StoredPage(TranslationResult("", 100, 100, listOf(first, empty), metadata), 1_800_000_000_999L, false)
        val line = TranslationJson.encode("作品/第 1 章", "001.AVIF", page)
        assertFalse(line.contains('\n'))
        val (path, name, restored) = TranslationJson.decode(line)
        assertEquals("作品/第 1 章", path)
        assertEquals("001.AVIF", name)
        assertArrayEquals(contour, restored.result.bubbles.first().maskContour, 0f)
        assertEquals(line, TranslationJson.encode(path, name, restored))
    }

    @Test fun backupRejectsInvalidKeysTypesAndDamagedBubbles() {
        val bubble = BubbleTranslation.pending(1, RectF(0f, 0f, 1f, 1f), "hi")
        val page = StoredPage(TranslationResult("p.jpg", 50, 80, listOf(bubble)), 1L)
        val line = TranslationJson.encode("Book", "p.jpg", page)
        assertEquals(page, TranslationJson.decode(line).third)
        fun reject(update: (JSONObject) -> Unit) {
            val json = JSONObject(line).also(update)
            assertThrows(Exception::class.java) { TranslationJson.decode(json.toString()) }
        }
        listOf("/abs", "../outside", "Book/../Chapter", "Book\\Chapter").forEach { path ->
            reject { it.put("folder", path) }
        }
        listOf("/p.jpg", "../p.jpg", "dir/p.jpg", "dir\\p.jpg", "x.json", "a\u0000.jpg").forEach { name ->
            reject { it.put("name", name) }
        }
        reject { it.put("readable", "true") }
        reject { it.put("updatedAt", 1.1) }
        reject { it.remove("metadata") }
        reject { it.getJSONObject("metadata").put("status", "unknown status") }
        reject { it.getJSONArray("bubbles").put(false) }
        reject { it.getJSONArray("bubbles").getJSONObject(0).put("id", 0.1) }
        reject { it.getJSONArray("bubbles").getJSONObject(0).put("left", 1e60) }
        reject { it.getJSONArray("bubbles").getJSONObject(0).remove("translatedText") }
        assertThrows(Exception::class.java) { TranslationJson.decode(line + line) }
    }
}
