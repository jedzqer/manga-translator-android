package com.manga.translate

import com.manga.translate.storage.importFixture
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.manga.translate.di.appContainer
import com.manga.translate.library.TypesetOptions
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.FolderReadingMode
import com.manga.translate.model.TranslationResult
import com.manga.translate.rendering.BubbleRenderer
import com.manga.translate.rendering.TypesetStrategy
import com.manga.translate.rendering.uniformBubbleColors
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TypesetRebuildTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val app = context.appContainer
    private val folder = File(context.cacheDir, "rebuild-${System.nanoTime()}").apply { mkdirs() }
    private val paper = 0xffffe090.toInt()

    @Test fun fastFillRejectsDotsGradientsOutlinesAndDirtyEdges() {
        val mask = ByteArray(400) { 1 }
        val pixels = IntArray(400) { paper }
        fun classify() = uniformBubbleColors(pixels, mask, 20)
        assertNull(classify())
        for (i in 0 until 400 step 3) pixels[i] = Color.BLACK
        assertNull(classify())
        pixels.fill(paper)
        for (x in 4..8) for (y in 4..12) pixels[y * 20 + x] = Color.BLACK
        assertEquals(Color.BLACK, classify()?.ink)
        pixels[5] = Color.BLACK
        assertNull(classify())
        pixels[5] = paper
        pixels[83] = Color.WHITE
        assertNull(classify())
        pixels[83] = paper
        for (i in 300..399) pixels[i] = paper - 12
        assertNull(classify())
    }

    private fun image(name: String): File {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(paper)
        for (x in 40..48) for (y in 30..60) bitmap.setPixel(x, y, Color.BLACK)
        return File(folder, name).also { file ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test fun offlineRebuildUsesOnlySavedEditsAndOriginalAndExportRespectsOptOut() = runBlocking {
        val file = image("1.png")
        val bubble = BubbleTranslation.translated(3, RectF(10f, 10f, 90f, 90f), "Edited", BubbleSource.BUBBLE_DETECTOR,
            maskContour = floatArrayOf(.1f, .1f, .9f, .1f, .9f, .9f, .1f, .9f))
        val result = TranslationResult(file.name, 100, 100, listOf(bubble))
        app.translationStore.save(file, result)
        val before = app.translationStore.summaries(folder).getValue(file.name)
        val typesetter = app.folderTypesetter
        val item = typesetter.preview(folder, file).single()
        val region = item.region
        val keep = TypesetOptions(file, TypesetStrategy.FAST, setOf(item))
        assertEquals(1, typesetter.prepare(folder, keep) { _, _ -> }.prepared)
        assertTrue(app.typesetOverlays.patch(file, region)!!.keepOriginal)
        app.libraryPreferencesGateway.setTypesettingEnabled(folder, true)
        val bitmap = android.graphics.BitmapFactory.decodeFile(file.path)
        val rendered = BubbleRenderer(context).render(bitmap, result, BubbleLayoutMode.AUTO, file)
        assertEquals(Color.BLACK, rendered.getPixel(43, 45))
        assertEquals(1, typesetter.prepare(folder, TypesetOptions(rebuild = TypesetStrategy.FAST)) { _, _ -> }.prepared)
        val cached = app.typesetOverlays.patch(file, region)!!
        assertFalse(cached.keepOriginal)
        assertEquals(Color.BLACK, cached.ink?.fill)
        assertNotNull(cached.bitmap)
        assertEquals(before, app.translationStore.summaries(folder).getValue(file.name))
        val persisted = app.translationStore.load(file)!!.bubbles.single()
        assertEquals(bubble.copy(maskContour = null), persisted.copy(maskContour = null))
        assertArrayEquals(bubble.maskContour, persisted.maskContour, 0f)
        assertFalse(folder.listFiles().orEmpty().any { it.name.endsWith(".ocr.json") })
    }

    @Test fun staleSelectionAndDamagedTranslationAreReportedWithoutWriting() = runBlocking {
        val file = image("1.png")
        val bubble = BubbleTranslation.translated(1, RectF(10f, 10f, 90f, 90f), "First", BubbleSource.MANUAL)
        val page = TranslationResult(file.name, 100, 100, listOf(bubble))
        app.translationStore.save(file, page)
        val typesetter = app.folderTypesetter
        val options = TypesetOptions(file, TypesetStrategy.SMART, typesetter.preview(folder, file).toSet())
        app.translationStore.save(file, page.copy(bubbles = listOf(bubble.copy(rect = RectF(5f, 5f, 70f, 70f)))))
        val changed = app.translationStore.savedPageSnapshot(file)
        assertEquals(setOf(1), typesetter.prepare(folder, options) { _, _ -> }.failures)
        assertEquals(changed, app.translationStore.savedPageSnapshot(file))
        app.translationStore.delete(file)
        val json = File(folder, "1.json").apply { writeText("[") }
        app.translationStore.importFixture(folder)
        assertEquals(setOf(1), typesetter.prepare(folder) { _, _ -> }.failures)
        assertEquals("[", json.readText())
    }

    @Test fun failedRebuildPreservesCachedPatchAndReportsPageNumber() = runBlocking {
        val file = image("1.png")
        val bubble = BubbleTranslation.translated(1, RectF(10f, 10f, 90f, 90f), "Edited", BubbleSource.TEXT_DETECTOR)
        app.translationStore.save(file, TranslationResult(file.name, 100, 100, listOf(bubble)))
        val region = app.folderTypesetter.preview(folder, file).single().region
        app.typesetOverlays.patch(file, region, TypesetStrategy.ORIGINAL)
        val original = file.readBytes()
        val timestamp = file.lastModified()
        try {
            // Keep cache identity unchanged while the decoder fails. No native model is needed.
            file.writeBytes(ByteArray(original.size))
            assertTrue(file.setLastModified(timestamp))
            val result = app.folderTypesetter.prepare(folder, TypesetOptions(file, TypesetStrategy.SMART)) { _, _ -> }
            assertEquals(setOf(1), result.failures)
            assertEquals(0, result.prepared)
        } finally {
            file.writeBytes(original)
            file.setLastModified(timestamp)
        }
        assertTrue(app.typesetOverlays.patch(file, region)!!.keepOriginal)
    }

    @Test fun publishNotifiesOpenReaderEvenWhenAlreadyEnabled() {
        val prefs = app.libraryPreferencesGateway
        prefs.setTypesettingEnabled(folder, true)
        var notified: File? = null
        val unsubscribe = prefs.observeTypesettingChanges { notified = it }
        prefs.publishTypesetting(folder)
        assertEquals(folder, notified)
        unsubscribe()
        notified = null
        prefs.publishTypesetting(folder)
        assertNull(notified)
    }

    @Test fun singlePageIncludesUpperSeamOnlyAndReportsMissingImage() = runBlocking {
        val top = image("1.png")
        val bottom = image("2.png")
        app.libraryPreferencesGateway.setReadingMode(folder, FolderReadingMode.WEBTOON_SCROLL)
        val seam = BubbleTranslation.translated(1, RectF(5f, 70f, 95f, 130f), "Seam", BubbleSource.BUBBLE_DETECTOR)
        val local = BubbleTranslation.translated(2, RectF(5f, 10f, 95f, 30f), "Local", BubbleSource.TEXT_DETECTOR)
        app.translationStore.save(top, TranslationResult(top.name, 100, 100, listOf(seam, local)))
        val typesetter = app.folderTypesetter
        val candidate = typesetter.preview(folder, bottom).single()
        assertEquals(1, candidate.id)
        assertEquals(bottom, candidate.region.seam?.neighbor)
        assertFalse(candidate.region.allowFastFill)
        val missing = File(folder, "3.png")
        assertEquals(missing.name, typesetter.prepare(folder, TypesetOptions(missing)) { _, _ -> }.missing)
        app.translationStore.save(missing, TranslationResult(missing.name, 100, 100, listOf(local)))
        val before = app.translationStore.savedPageSnapshot(missing)
        assertEquals(missing.name, typesetter.prepare(folder, TypesetOptions(
            rebuild = TypesetStrategy.ORIGINAL)) { _, _ -> }.missing)
        assertEquals(before, app.translationStore.savedPageSnapshot(missing))
    }
}
