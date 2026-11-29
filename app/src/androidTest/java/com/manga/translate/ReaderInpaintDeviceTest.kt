package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.FloatingTranslationView
import com.manga.translate.reader.ManualBubbleShape
import com.manga.translate.rendering.FreeTextInpaint
import com.manga.translate.settings.NormalBubbleRenderSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderInpaintDeviceTest {
    @Test
    fun previewFiltersFineLinesAndKeepsLocalBackgroundColors() {
        val source = Bitmap.createBitmap(192, 80, Bitmap.Config.ARGB_8888)
        for (x in 0 until source.width) for (y in 0 until source.height) {
            val level = if (x % 4 < 2) 200 else 40
            source.setPixel(x, y, if (x < 96) Color.rgb(level, level, 30) else Color.rgb(30, level, level))
        }
        val patch = requireNotNull(FreeTextInpaint.preview(source, null, RectF(0f, 0f, 1f, 1f)))
        try {
            val field = patch.samplingBitmap
            for (x in 0 until field.width) {
                val color = field.getPixel(x, field.height / 2)
                assertTrue("Residual stripe at $x", Color.green(color) in 116..124)
                if (x < field.width / 4) assertTrue(Color.red(color) > Color.blue(color) + 60)
                if (x >= 3 * field.width / 4) assertTrue(Color.blue(color) > Color.red(color) + 60)
            }
        } finally {
            patch.samplingBitmap.recycle()
            source.recycle()
        }
    }

    @Test
    fun repairsWhiteLetterCoresOnToneWithoutErasingNearbyArtwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val page = Bitmap.createBitmap(90, 90, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.drawColor(Color.rgb(170, 170, 170))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.GRAY
        for (y in 0 until 90 step 4) for (x in 0 until 90 step 4) {
            canvas.drawCircle(x.toFloat(), y.toFloat(), 1f, paint)
        }
        paint.color = Color.BLACK
        canvas.drawRect(0f, 65f, 90f, 69f, paint)
        paint.textSize = 34f
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f
        canvas.drawText("HI", 22f, 51f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawText("HI", 22f, 51f, paint)
        val patch = requireNotNull(FreeTextInpaint.create(context, page, null, RectF(.1f, .1f, .9f, .72f)))
        try {
            val repaired = page.copy(Bitmap.Config.ARGB_8888, true)
            patch.draw(Canvas(repaired), RectF(0f, 0f, 90f, 90f), 255)
            var brightBefore = 0
            var brightAfter = 0
            for (y in 22..56) for (x in 15..68) {
                if (Color.red(page.getPixel(x, y)) > 225) brightBefore++
                if (Color.red(repaired.getPixel(x, y)) > 225) brightAfter++
            }
            assertTrue("White core remaining: $brightAfter / $brightBefore",
                brightBefore > 100 && brightAfter < brightBefore / 8)
            for (x in 0 until 90) assertEquals(page.getPixel(x, 66), repaired.getPixel(x, 66))
            repaired.recycle()
        } finally {
            patch.bitmap?.recycle()
            patch.samplingBitmap.recycle()
            page.recycle()
        }
    }

    @Test
    fun removesColoredOutlineAndPreservesNearbyArtwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Bitmap.createBitmap(100, 90, Bitmap.Config.ARGB_8888)
        val background = Color.rgb(198, 198, 198)
        // The yellow outline has almost the same luminance as the gray page.
        val outline = Color.rgb(255, 205, 0)
        val lettering = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textSize = 30f
            strokeJoin = Paint.Join.ROUND
        }
        val canvas = Canvas(source)
        canvas.drawColor(background)
        lettering.color = outline
        lettering.style = Paint.Style.STROKE
        lettering.strokeWidth = 6f
        canvas.drawText("HI", 27f, 54f, lettering)
        // Same-color effect line entering the selection from the side.
        lettering.style = Paint.Style.FILL
        canvas.drawRect(0f, 36f, 24f, 38f, lettering)
        // A second contour actually touches a dark stroke and extends out of the box.
        canvas.drawRect(69f, 36f, 100f, 39f, lettering)
        lettering.color = Color.BLACK
        canvas.drawRect(70f, 32f, 74f, 47f, lettering)
        canvas.drawText("HI", 27f, 54f, lettering)
        val repaired = source.copy(Bitmap.Config.ARGB_8888, true)
        val region = RectF(.08f, .14f, .92f, .82f)
        val patch = requireNotNull(FreeTextInpaint.create(context, source, null, region))
        try {
            patch.draw(Canvas(repaired), RectF(0f, 0f, 100f, 90f), 255)
            var before = 0
            var after = 0
            for (y in 27..60) for (x in 25..65) {
                if (Color.blue(source.getPixel(x, y)) < 160) before++
                if (Color.blue(repaired.getPixel(x, y)) < 160) after++
            }
            assertTrue("Outlined ink remaining: $after / $before", before > 100 && after < before / 10)
            for (x in 0..23) assertEquals("Effect at x=$x", outline, repaired.getPixel(x, 36))
            for (x in 77..99) assertEquals("Joined contour at x=$x", outline, repaired.getPixel(x, 37))
        } finally {
            patch.bitmap?.recycle()
            patch.samplingBitmap.recycle()
            repaired.recycle()
            source.recycle()
        }
    }

    @Test
    fun oversizedSelectionErasesCaptionAndPreservesCrossingLines() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Bitmap.createBitmap(500, 400, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        val page = RectF(0f, 0f, 500f, 400f)
        Canvas(source).apply {
            drawColor(Color.WHITE)
            for (y in 35..135 step 10) drawLine(0f, y.toFloat(), 500f, y + 40f, paint)
            paint.textSize = 32f
            drawText("MANGA TEXT", 135f, 240f, paint)
        }
        val repaired = source.copy(Bitmap.Config.ARGB_8888, true)
        val patch = requireNotNull(FreeTextInpaint.create(context, source, null, RectF(.05f, .05f, .95f, .95f)))
        try {
            patch.draw(Canvas(repaired), page, 255)
            for (y in 35..175) for (x in 0 until source.width) {
                assertEquals(source.getPixel(x, y), repaired.getPixel(x, y))
            }
            var inkBefore = 0
            var inkAfter = 0
            for (y in 200..245) for (x in 125..360) {
                if (Color.red(source.getPixel(x, y)) < 128) inkBefore++
                if (Color.red(repaired.getPixel(x, y)) < 128) inkAfter++
            }
            assertTrue("Caption ink remaining: $inkAfter / $inkBefore", inkAfter < inkBefore / 10)
        } finally {
            requireNotNull(patch.bitmap).recycle()
            patch.samplingBitmap.recycle()
            repaired.recycle()
            source.recycle()
        }
    }

    @Test
    fun readerRepairsCurrentRegionFromOriginalUnderEmptyAndTranslatedBubbles() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val source = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        for (y in 0 until 100) for (x in 0 until 200) {
            val ink = (x % 100 in 29..31 || x % 100 in 12..14) && y in 12..76
            source.setPixel(x, y, if (ink) Color.BLACK else Color.rgb(160 + x % 32, 180 + y % 30, 160))
        }
        val file = File.createTempFile("inpaint", ".png", context.cacheDir)
        val frame = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        lateinit var view: FloatingTranslationView
        var rect = RectF(10f, 10f, 90f, 90f)
        var bubble = BubbleTranslation.pending(1, rect, source = BubbleSource.MANUAL,
            maskContour = ManualBubbleShape.ELLIPSE.contour(rect, 200, 100))

        fun awaitRepair(x: Int) {
            val deadline = SystemClock.uptimeMillis() + 10000
            do {
                instrumentation.runOnMainSync {
                    val canvas = Canvas(frame)
                    canvas.drawBitmap(source, 0f, 0f, null)
                    view.draw(canvas)
                }
                if (Color.green(frame.getPixel(x, 45)) > 140) return
                SystemClock.sleep(25)
            } while (SystemClock.uptimeMillis() < deadline)
            throw AssertionError("Stroke at ($x,45) was still visible")
        }
        try {
            file.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
            instrumentation.runOnMainSync {
                view = FloatingTranslationView(context)
                view.layout(0, 0, 200, 100)
                view.setNormalBubbleRenderSettings(NormalBubbleRenderSettings(
                    opacityPercent = 100, freeBubbleSizeAdjustPercent = 0, useHorizontalText = true,
                    freeBubbleOpacityPercent = 100, autoAdaptFreeBubbleColor = true, shrinkPercent = 0))
                view.setDisplayRect(RectF(0f, 0f, 200f, 100f))
                view.setSourceImageFile(file)
                view.setTranslations(TranslationResult(file.name, 200, 100, listOf(bubble)))
                view.setEditMode(true)
            }
            awaitRepair(30)
            assertEquals("outside ellipse", Color.BLACK, frame.getPixel(13, 14))
            assertEquals("untouched texture", source.getPixel(53, 54), frame.getPixel(53, 54))
            instrumentation.runOnMainSync {
                bubble = bubble.withManualText("I")
                view.setTranslations(TranslationResult(file.name, 200, 100, listOf(bubble)))
                view.setOffsets(mapOf(1 to (100f to 0f)))
            }
            awaitRepair(130)
            assertEquals("former position", Color.BLACK, frame.getPixel(30, 45))
            instrumentation.runOnMainSync {
                rect = RectF(105f, 30f, 145f, 60f)
                bubble = BubbleTranslation.translated(1, rect, "I", BubbleSource.TEXT_DETECTOR)
                view.setTranslations(TranslationResult(file.name, 200, 100, listOf(bubble)))
                view.setOffsets(emptyMap())
                view.setEditMode(false)
            }
            awaitRepair(130)
            assertEquals("outside resized region", Color.BLACK, frame.getPixel(130, 70))
            assertTrue("original ink remains", source.getPixel(130, 45) == Color.BLACK)
        } finally {
            file.delete()
            frame.recycle()
            source.recycle()
        }
    }
}
