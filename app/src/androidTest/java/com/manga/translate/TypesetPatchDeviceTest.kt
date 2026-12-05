package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.manga.translate.rendering.TypesetInk
import com.manga.translate.rendering.TypesetOverlays
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.rendering.TypesetRegion
import org.junit.Assert.assertEquals
import com.manga.translate.model.TranslationResult
import com.manga.translate.rendering.SeamTypesetGeometry
import com.manga.translate.rendering.projectPreviousSpillBubbles
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TypesetPatchDeviceTest {
    @Test
    fun plainBubbleLoadsWithoutNativeInferenceAndCanBeReadFromCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("typeset-plain-", ".png", context.cacheDir)
        val source = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val overlays = TypesetOverlays(context)
        try {
            source.eraseColor(Color.WHITE)
            Canvas(source).drawText("HI", 80f, 125f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 80f
            })
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val region = TypesetRegion(RectF(0.1f, 0.1f, 0.9f, 0.9f),
                listOf(0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f))
            // This suite also runs in the graphics-only QA APK, which has no model JNI libraries.
            val patch = requireNotNull(overlays.patch(file, region))
            val cached = requireNotNull(TypesetOverlays(context).patch(file, region))
            assertNull(patch.bitmap)
            assertNull(patch.ink)
            assertNull(cached.bitmap)
            assertNull(cached.ink)
            assertEquals(patch.bounds, cached.bounds)
        } finally {
            overlays.releaseModel()
            source.recycle()
            file.delete()
        }
    }

    @Test
    fun editedSpillUsesSameCropAndPatchOnDifferentWidthPages() {
        val upper = File("upper.png")
        val lower = File("lower.png")
        val settings = InstrumentationRegistry.getInstrumentation().targetContext.appContainer.settingsStore
            .loadNormalBubbleRenderSettings().copy(shrinkPercent = 10)
        val bubble = BubbleTranslation.translated(1, RectF(20f, 910f, 210f, 1080f), "text",
            BubbleSource.BUBBLE_DETECTOR).copy(maskContour = floatArrayOf(
                0.02f, 0.91f, 0.21f, 0.91f, 0.21f, 1.08f, 0.02f, 1.08f))
        val page = TranslationResult(upper.name, 1000, 1000, listOf(bubble))
        val spill = projectPreviousSpillBubbles(page, upper.name, 500, 750, mapOf(1 to (8f to 10f))).single()
        val top = requireNotNull(TypesetRegion.from(bubble, 1000, 1000, settings, 8f, 10f, next = lower))
        val bottom = requireNotNull(TypesetRegion.from(spill, 500, 750, settings, previous = upper))
        val ownerGeometry = SeamTypesetGeometry(1000, 1000, 2500, 500, 750, top.seam!!.onLowerPage)
        val spillGeometry = SeamTypesetGeometry(1000, 1000, 2500, 500, 750, bottom.seam!!.onLowerPage)
        val target = ownerGeometry.stripRegion(top)
        assertEquals(target, spillGeometry.stripRegion(bottom))
        val owner = ownerGeometry.pageBounds(target.bounds)
        val projected = spillGeometry.pageBounds(target.bounds)
        assertEquals((owner.bottom * 1000 - 1000) / 2, projected.bottom * 750, 0.001f)
        assertEquals((owner.top * 1000 - 1000) / 2, projected.top * 750, 0.001f)
    }

    @Test
    fun legacySeamRectUsesFreeTextRepairOnBothPages() {
        val upper = File("upper.png")
        val lower = File("lower.png")
        val settings = InstrumentationRegistry.getInstrumentation().targetContext.appContainer.settingsStore
            .loadNormalBubbleRenderSettings().copy(freeBubbleSizeAdjustPercent = 20, shrinkPercent = 10)
        val bubble = BubbleTranslation.translated(1, RectF(20f, 80f, 70f, 120f), "a", BubbleSource.BUBBLE_DETECTOR)
        val owner = TranslationResult(upper.name, 100, 100, listOf(bubble))
        val top = requireNotNull(TypesetRegion.from(bubble, 100, 100, settings, next = lower))
        assertEquals(TypesetRegion.from(bubble.copy(source = BubbleSource.TEXT_DETECTOR), 100, 100, settings,
            next = lower), top)
        val spill = projectPreviousSpillBubbles(owner, upper.name, 50, 75).single()
        val bottom = requireNotNull(TypesetRegion.from(spill, 50, 75, settings, previous = upper))
        assertEquals(SeamTypesetGeometry(100, 100, 250, 50, 75, false).stripRegion(top),
            SeamTypesetGeometry(100, 100, 250, 50, 75, true).stripRegion(bottom))
    }

    @Test
    fun freeBoxExpandsWhileNormalContourShrinksAroundItsOwnCenter() {
        val settings = InstrumentationRegistry.getInstrumentation().targetContext.appContainer.settingsStore
            .loadNormalBubbleRenderSettings().copy(freeBubbleSizeAdjustPercent = 20, shrinkPercent = 20)
        val rect = RectF(20f, 20f, 80f, 80f)
        val free = BubbleTranslation.translated(1, rect, "a", BubbleSource.TEXT_DETECTOR)
        val expanded = requireNotNull(TypesetRegion.from(free, 100, 100, settings))
        assertEquals(0.14f, expanded.bounds.left, 0.0001f)
        assertEquals(0.86f, expanded.bounds.bottom, 0.0001f)

        val normal = free.copy(source = BubbleSource.BUBBLE_DETECTOR)
        assertNull(TypesetRegion.from(normal, 100, 100, settings))
        val diamond = floatArrayOf(0.5f, 0.1f, 0.9f, 0.5f, 0.5f, 0.9f, 0.1f, 0.5f)
        val interior = requireNotNull(TypesetRegion.from(normal.copy(maskContour = diamond), 100, 100, settings, dx = 5f))
        assertEquals(0.23f, interior.bounds.left, 0.0001f)
        assertEquals(0.55f, interior.bubbleContour[0], 0.0001f)
        assertEquals(0.18f, interior.bubbleContour[1], 0.0001f)
    }

    @Test
    fun patchDrawsOnlyInsideScaledPageRegion() {
        val bounds = TypesetOverlays.region(RectF(20f, 10f, 60f, 30f), 100, 50)
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val frame = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            frame.eraseColor(Color.WHITE)
            val patch = TypesetOverlays.Patch(bitmap, bounds, TypesetInk(Color.BLACK))
            patch.draw(Canvas(frame), RectF(10f, 5f, 60f, 30f))
            for (y in 0 until frame.height) {
                for (x in 0 until frame.width) {
                    val expected = if (x in 20 until 40 && y in 10 until 20) Color.BLUE else Color.WHITE
                    assertEquals("pixel ($x, $y)", expected, frame.getPixel(x, y))
                }
            }
        } finally {
            bitmap.recycle()
            frame.recycle()
        }
    }
}
