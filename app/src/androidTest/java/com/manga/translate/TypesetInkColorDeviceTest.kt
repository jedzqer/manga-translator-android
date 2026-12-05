package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.manga.translate.rendering.typesetInk
import com.manga.translate.rendering.whiteBubbleOverlay
import com.manga.translate.rendering.isPlainBlackOnWhite
import com.manga.translate.rendering.plainWhiteBubbleOverlay
import kotlin.math.abs
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class TypesetInkColorDeviceTest {
    @Test fun preModelCheckRequiresWhitePaperAndRejectsUncertainInkStyles() {
        val source = Bitmap.createBitmap(192, 128, Bitmap.Config.ARGB_8888)
        val inside = ByteArray(source.width * source.height) { 1 }
        val polygon = listOf(4f, 4f, 188f, 4f, 188f, 124f, 4f, 124f)
        val canvas = Canvas(source)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 96f
            strokeJoin = Paint.Join.ROUND
        }
        try {
            for (paper in listOf(Color.WHITE, Color.LTGRAY, Color.rgb(255, 238, 250), Color.BLACK)) {
                source.eraseColor(paper)
                paint.color = if (paper == Color.BLACK) Color.WHITE else Color.BLACK
                canvas.drawText("HI", 24f, 100f, paint)
                assertEquals(paper == Color.WHITE, isPlainBlackOnWhite(source, inside))
            }
            source.eraseColor(Color.WHITE)
            assertFalse(isPlainBlackOnWhite(source, inside))
            assertNull(plainWhiteBubbleOverlay(source, emptyList(), RectF()))
            for (ink in listOf(Color.BLACK, Color.RED, Color.GRAY)) {
                source.eraseColor(Color.WHITE)
                paint.color = ink
                canvas.drawText("HI", 24f, 100f, paint)
                assertEquals(ink == Color.BLACK, isPlainBlackOnWhite(source, inside))
            }
            // Colored artwork outside the contour must not change a white bubble's decision.
            source.eraseColor(Color.WHITE)
            paint.color = Color.BLACK
            canvas.drawText("HI", 24f, 100f, paint)
            canvas.drawRect(0f, 0f, 3f, 128f, Paint().apply { color = Color.BLUE })
            val patch = requireNotNull(plainWhiteBubbleOverlay(source, polygon, RectF()))
            assertNull(patch.bitmap)
            assertNull(patch.ink)
            canvas.drawRect(80f, 10f, 100f, 30f, Paint().apply { color = Color.GRAY })
            assertNull(plainWhiteBubbleOverlay(source, polygon, RectF()))
            for (width in listOf(6f, 14f)) {
                source.eraseColor(Color.WHITE)
                paint.color = Color.BLACK
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = width
                canvas.drawText("B8", 24f, 100f, paint)
                paint.color = Color.WHITE
                paint.style = Paint.Style.FILL
                canvas.drawText("B8", 24f, 100f, paint)
                assertFalse("white fill with $width outline", isPlainBlackOnWhite(source, inside))
            }
        } finally {
            source.recycle()
        }
    }

    @Test fun aLocalEnclosedAccentDoesNotBecomeTheStyleOfTheWholeText() {
        val source = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val repaired = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(Color.WHITE)
            repaired.eraseColor(Color.WHITE)
            for (y in 8..67) for (x in 8..67) {
                if (x <= 23 || y >= 56) source.setPixel(x, y, Color.BLACK)
            }
            for (y in 16..21) for (x in 12..19) source.setPixel(x, y, Color.GRAY)
            val ink = typesetInk(source, repaired, addContrastOutline = false)
            assertEquals(Color.BLACK, ink.fill)
            assertEquals(Color.TRANSPARENT, ink.outline)
        } finally {
            source.recycle()
            repaired.recycle()
        }
    }

    @Test fun outlinedGlyphsKeepTheirFillAndOutlineAcrossMultipleLetters() {
        val source = Bitmap.createBitmap(192, 128, Bitmap.Config.ARGB_8888)
        val repaired = Bitmap.createBitmap(192, 128, Bitmap.Config.ARGB_8888)
        val glyphs = Bitmap.createBitmap(192, 128, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.DEFAULT_BOLD
                textSize = 96f
                strokeJoin = Paint.Join.ROUND
            }
            for ((fill, outline) in listOf(Color.WHITE to Color.BLACK, Color.BLACK to Color.WHITE,
                Color.CYAN to Color.MAGENTA, Color.BLACK to Color.GRAY)) {
                for (width in listOf(6f, 14f)) {
                    glyphs.eraseColor(Color.TRANSPARENT)
                    val canvas = Canvas(glyphs)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = width
                    paint.color = outline
                    canvas.drawText("B8", 24f, 100f, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = fill
                    canvas.drawText("B8", 24f, 100f, paint)
                    source.eraseColor(Color.rgb(64, 64, 64))
                    Canvas(source).drawBitmap(glyphs, 0f, 0f, null)
                    repaired.eraseColor(Color.TRANSPARENT)
                    for (y in 0 until source.height) for (x in 0 until source.width) {
                        if (Color.alpha(glyphs.getPixel(x, y)) != 0) {
                            repaired.setPixel(x, y, Color.rgb(64, 64, 64))
                        }
                    }
                    for (ink in listOf(typesetInk(source, repaired), typesetInk(source, repaired, false))) {
                        for ((expected, actual) in listOf(fill to ink.fill, outline to ink.outline)) {
                            assertEquals(Color.alpha(expected), Color.alpha(actual))
                            // Color voting averages the antialiased pixels in each quantized bin.
                            assertEquals(Color.red(expected).toDouble(), Color.red(actual).toDouble(), 8.0)
                            assertEquals(Color.green(expected).toDouble(), Color.green(actual).toDouble(), 8.0)
                            assertEquals(Color.blue(expected).toDouble(), Color.blue(actual).toDouble(), 8.0)
                        }
                    }
                }
            }
        } finally {
            source.recycle()
            repaired.recycle()
            glyphs.recycle()
        }
    }

    @Test fun normalBubbleUsesOnlyInteriorBackgroundAndOnlyCopiesObservedInk() {
        val source = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        val inside = ByteArray(48 * 48)
        val mask = ByteArray(inside.size)
        try {
            mask.fill(1, 0, 48) // Predictions completely outside the bubble do not count as ink.
            for (ink in listOf(Color.BLACK, Color.RED, Color.YELLOW, Color.rgb(12, 16, 36))) {
                source.eraseColor(Color.BLUE)
                for (y in 8..39) for (x in 8..39) {
                    inside[y * 48 + x] = 1
                    val stroke = x in 15..32 && y in 16..31
                    if (stroke) mask[y * 48 + x] = 1
                    source.setPixel(x, y, if (stroke) ink else Color.WHITE)
                }
                val overlay = requireNotNull(whiteBubbleOverlay(source, inside, mask, RectF()))
                assertNull(overlay.bitmap)
                if (ink == Color.BLACK) assertNull(overlay.ink) else {
                    assertEquals(ink, overlay.ink?.fill)
                    assertEquals(Color.TRANSPARENT, overlay.ink?.outline)
                }
            }
            assertNull(whiteBubbleOverlay(source, inside, ByteArray(mask.size), RectF()))
            assertNull(whiteBubbleOverlay(source, inside, inside, RectF()))
            for (y in 16..31) for (x in 15..32) {
                source.setPixel(x, y, if (x in 19..28 && y in 20..27) Color.CYAN else Color.MAGENTA)
            }
            val outlined = requireNotNull(whiteBubbleOverlay(source, inside, mask, RectF())).ink
            assertEquals(Color.CYAN, outlined?.fill)
            assertEquals(Color.MAGENTA, outlined?.outline)
            for (x in 8..39) source.setPixel(x, 10, Color.GRAY)
            assertNull(whiteBubbleOverlay(source, inside, mask, RectF()))
        } finally {
            source.recycle()
        }
    }

    @Test fun innerInkKeepsItsRoleEvenWhenTheOutlineHasMorePixels() {
        for ((fill, outline) in listOf(Color.WHITE to Color.BLACK, Color.BLACK to Color.WHITE,
            Color.CYAN to Color.MAGENTA)) {
            val source = Bitmap.createBitmap(40, 32, Bitmap.Config.ARGB_8888)
            val repaired = Bitmap.createBitmap(40, 32, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.GRAY)
            for (y in 4..27) for (x in 4..35) {
                repaired.setPixel(x, y, Color.GRAY)
                source.setPixel(x, y, if (y in 11..20 && x in 11..28) fill else outline)
            }
            val ink = typesetInk(source, repaired)
            assertEquals(fill, ink.fill)
            assertEquals(outline, ink.outline)
        }
    }

    @Test fun nearWhitePixelsInsideTheMaskDoNotOutlineBlackInkOnWhitePaper() {
        val source = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val interior = ByteArray(32 * 32) { 1 }
        val mask = ByteArray(interior.size)
        try {
            source.eraseColor(Color.WHITE)
            for (y in 6..25) for (x in 6..25) {
                mask[y * 32 + x] = 1
                source.setPixel(x, y, if (x in 9..22 && y in 9..22) Color.BLACK else Color.rgb(254, 254, 254))
            }
            val patch = requireNotNull(whiteBubbleOverlay(source, interior, mask, RectF()))
            assertNull(patch.ink)
            assertNull(patch.bitmap)
        } finally {
            source.recycle()
        }
    }

    @Test fun boldBlackGlyphOnWhiteSurvivesMissingStrokeEdgesAndCores() {
        val size = 96
        val source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val interior = ByteArray(size * size) { 1 }
        try {
            source.eraseColor(Color.WHITE)
            // A thick square glyph with a white counter and antialiased inner and outer edges.
            for (y in 12..83) for (x in 12..83) {
                val radius = maxOf(abs(x - 48), abs(y - 48))
                source.setPixel(x, y, when (radius) {
                    16, 35 -> Color.GRAY
                    in 17..34 -> Color.BLACK
                    else -> Color.WHITE
                })
            }
            for (detectedRadii in listOf(16..35, 20..31, 29..34)) {
                val mask = ByteArray(interior.size)
                for (y in 12..83) for (x in 12..83) {
                    val radius = maxOf(abs(x - 48), abs(y - 48))
                    if (radius in detectedRadii) mask[y * size + x] = 1
                }
                val patch = requireNotNull(whiteBubbleOverlay(source, interior, mask, RectF()))
                assertNull(patch.bitmap)
                assertNull(patch.ink)
            }
        } finally {
            source.recycle()
        }
    }

    @Test fun boldAntialiasedGlyphsUsePlainRenderingWithAnUndersizedMask() {
        val size = 160
        val source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(source)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.DEFAULT_BOLD
                textSize = 128f
                strokeJoin = Paint.Join.ROUND
            }
            for (glyph in listOf("黑", "8")) {
                source.eraseColor(Color.WHITE)
                paint.style = Paint.Style.FILL
                canvas.drawText(glyph, 16f, 132f, paint)
                val pixels = IntArray(size * size)
                source.getPixels(pixels, 0, size, 0, 0, size, size)
                val mask = ByteArray(pixels.size) { if (Color.red(pixels[it]) <= 40) 1 else 0 }
                paint.style = Paint.Style.FILL_AND_STROKE
                paint.strokeWidth = 5f
                canvas.drawText(glyph, 16f, 132f, paint)
                val patch = requireNotNull(whiteBubbleOverlay(source, ByteArray(mask.size) { 1 }, mask, RectF()))
                assertNull(glyph, patch.bitmap)
                assertNull(glyph, patch.ink)
            }
        } finally {
            source.recycle()
        }
    }

    @Test fun onlyDarkPixelsSupportedByTheGlyphMayBeExcludedFromTheBackground() {
        val size = 80
        val source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val interior = ByteArray(size * size) { 1 }
        val mask = ByteArray(interior.size)
        try {
            for (paper in listOf(Color.WHITE, Color.LTGRAY, Color.rgb(255, 238, 250))) {
                source.eraseColor(paper)
                for (y in 24..55) for (x in 24..55) {
                    source.setPixel(x, y, Color.BLACK)
                    if (x in 26..53 && y in 26..53) mask[y * size + x] = 1
                }
                if (paper == Color.WHITE) {
                    // Independent artwork still counts, even when it is the same black as the glyph.
                    for (y in 4..11) for (x in 4..19) source.setPixel(x, y, Color.BLACK)
                    assertNull(whiteBubbleOverlay(source, interior, mask, RectF()))
                    for (y in 4..11) for (x in 4..19) source.setPixel(x, y, Color.WHITE)
                    // A dark panel extending beyond the model's prediction also counts.
                    for (y in 30..46) for (x in 0..24) source.setPixel(x, y, Color.BLACK)
                }
                assertNull(whiteBubbleOverlay(source, interior, mask, RectF()))
            }
        } finally {
            source.recycle()
        }
    }

    @Test fun solidGrayOutlineOnWhiteIsPreservedWithoutRepair() {
        val size = 48
        val source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val mask = ByteArray(size * size)
        try {
            source.eraseColor(Color.WHITE)
            for (y in 8..39) for (x in 8..39) {
                source.setPixel(x, y, if (x in 12..35 && y in 12..35) Color.BLACK else Color.GRAY)
                mask[y * size + x] = 1
            }
            val patch = requireNotNull(whiteBubbleOverlay(source, ByteArray(mask.size) { 1 }, mask, RectF()))
            assertNull(patch.bitmap)
            assertEquals(Color.BLACK, patch.ink?.fill)
            assertEquals(Color.GRAY, patch.ink?.outline)
        } finally {
            source.recycle()
        }
    }

    @Test fun minorityAccentAndArtworkOutsideMaskDoNotOverrideMainInk() {
        for (main in listOf(Color.BLACK, Color.BLUE, Color.WHITE)) {
            val background = if (main == Color.WHITE) Color.BLACK else Color.WHITE
            val source = Bitmap.createBitmap(40, 1, Bitmap.Config.ARGB_8888)
            val repaired = Bitmap.createBitmap(40, 1, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.RED)
            for (x in 0..15) {
                repaired.setPixel(x, 0, background)
                source.setPixel(x, 0, when (x) {
                    in 0..5 -> main
                    6 -> Color.RED
                    else -> background
                })
            }
            assertEquals(main, typesetInk(source, repaired).fill)
        }
    }
}
