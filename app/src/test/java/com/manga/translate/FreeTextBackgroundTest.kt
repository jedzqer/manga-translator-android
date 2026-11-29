package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import com.manga.translate.rendering.FreeTextInpaint
import com.manga.translate.rendering.FreeTextBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FreeTextBackgroundTest {
    @Test
    fun `failed repair separates both ink colors from crossing lines and honors zero opacity`() {
        val bounds = RectF(0f, 0f, 72f, 56f)
        for (ink in listOf(Color.rgb(27, 27, 27), Color.WHITE)) {
            val samples = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(ink) }
            val preview = FreeTextInpaint.Patch(null, samples, RectF(0f, 0f, 1f, 1f))
            for (patch in listOf(null, preview)) {
                val output = Bitmap.createBitmap(72, 56, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(output)
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 40f }
                val crossingLine = Paint().apply { color = ink }
                fun render(opacity: Int) {
                    output.eraseColor(if (ink == Color.WHITE) Color.BLACK else Color.WHITE)
                    canvas.drawRect(0f, 29f, 72f, 32f, crossingLine)
                    FreeTextBackground.draw(patch, bounds, 0f, 0f, paint, opacity) {
                        canvas.drawText("H", 20f, 43f, paint)
                    }
                }
                render(255)
                val line = (15..55).map { Color.red(output.getPixel(it, 30)) }
                assertTrue("ink=$ink sampled=${patch != null} row=$line", line.count { if (ink == Color.WHITE) it < 110 else it > 145 } >= 4)
                assertEquals(ink, output.getPixel(2, 30))
                assertEquals(ink, paint.color)
                assertEquals(Paint.Style.FILL, paint.style)
                render(0)
                assertTrue((0 until output.width).all {
                    kotlin.math.abs(Color.red(output.getPixel(it, 30)) - Color.red(ink)) <= 1
                })
            }
        }
    }

    @Test
    fun `glyph backing follows local colors and leaves spaces transparent`() {
        val samples = Bitmap.createBitmap(120, 50, Bitmap.Config.ARGB_8888)
        val sampleCanvas = Canvas(samples)
        sampleCanvas.drawColor(Color.RED)
        sampleCanvas.drawRect(60f, 0f, 120f, 50f, Paint().apply { color = Color.BLUE })
        val output = Bitmap.createBitmap(120, 50, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 32f }
        val patch = FreeTextInpaint.Patch(null, samples, RectF(0f, 0f, 1f, 1f))
        FreeTextBackground.draw(patch, RectF(0f, 0f, 120f, 50f), 0f, 0f, paint, 255) {
            canvas.drawText("A", 8f, 36f, paint)
            canvas.drawText("A", 80f, 36f, paint)
        }
        val left = (4..36).flatMap { x -> (4..40).map { y -> output.getPixel(x, y) } }
        val right = (76..108).flatMap { x -> (4..40).map { y -> output.getPixel(x, y) } }
        assertTrue(left.any { Color.red(it) > Color.blue(it) + 60 })
        assertTrue(right.any { Color.blue(it) > Color.red(it) + 60 })
        assertTrue(left.contains(Color.BLACK))
        assertTrue((0 until 50).all { output.getPixel(50, it) == Color.TRANSPARENT })
    }
}
