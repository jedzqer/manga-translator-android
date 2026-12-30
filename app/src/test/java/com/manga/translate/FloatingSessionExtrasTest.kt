package com.manga.translate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.floating.*
import com.manga.translate.model.BubbleTranslation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FloatingSessionExtrasTest {
    private val page = IntArray(100) { Color.WHITE }
    private val other = IntArray(100) { Color.BLACK }

    @Test fun oneRequestForSettledScreenEvenAfterFailedAttempt() {
        val gate = SettledPageGate()
        assertFalse(gate.ready(page, 0))
        assertFalse(gate.ready(page, 900))
        assertTrue(gate.ready(page, 1800))
        repeat(30) { assertFalse(gate.ready(page.copyOf(), 3000L + it * 1000)) }
    }

    @Test fun pageTurnDuringOverlayRestoreCannotHideNewPageAndStaticBaselineExpires() {
        val cache = OverlaySampleCache()
        cache.verify(page, other, other, 0)
        assertFalse(cache.canSkip(other, 900))
        cache.verify(page, other, page, 1000)
        assertTrue(cache.canSkip(other, 1900))
        assertFalse(cache.canSkip(page, 1900))
        assertFalse(cache.canSkip(null, 1900))
        assertFalse(cache.needsRawFrame(16_000))
        assertFalse(cache.canSkip(other, 16_000))
        cache.clear()
        assertFalse(cache.needsRawFrame(0))
    }

    @Test fun scrollResetsCandidateAndNewPageMustWaitForCooldown() {
        val gate = SettledPageGate()
        repeat(10) { assertFalse(gate.ready(if (it % 2 == 0) page else other, it * 900L)) }
        assertFalse(gate.ready(page, 9000))
        assertFalse(gate.ready(page, 9900))
        assertTrue(gate.ready(page, 10800))
        repeat(5) { assertFalse(gate.ready(other, 11700L + it * 900)) }
        assertTrue(gate.ready(other, 16800))
    }

    @Test fun ignoresOutsideSelectionAndRejectsChangedResult() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val region = FloatingRegion(50, 10, 0, 10)
        val reference = region.sample(bitmap)
        for (x in 0 until 50) for (y in 0 until 100) bitmap.setPixel(x, y, Color.BLACK)
        assertTrue(reference.matchesScreen(region.sample(bitmap)))
        bitmap.eraseColor(Color.BLACK)
        assertFalse(reference.matchesScreen(region.sample(bitmap)))
        bitmap.recycle()
    }

    @Test fun historyPreservesRepeatedTextAndVlWithoutAnOriginalAndCanBeCleared() {
        val history = FloatingHistory()
        val result = listOf(BubbleTranslation(1, RectF(), "source", "translated"),
            BubbleTranslation(2, RectF(), translatedText = "VL"))
        repeat(25) { history.record(result, it.toLong()) }
        history.record(listOf(BubbleTranslation(1, RectF(), "ignored")))
        assertEquals(20, history.recent().size)
        assertEquals(24L, history.recent().first().timestamp)
        assertEquals("source\ntranslated\n\nVL", history.recent().last().text)
        history.clear()
        assertTrue(history.recent().isEmpty())
    }

    @Test fun existingSessionAndSmallAnimationsDoNotTriggerAgain() {
        val gate = SettledPageGate(page)
        repeat(100) { i ->
            val animated = page.copyOf().apply { this[i] = Color.BLACK }
            assertFalse(gate.ready(animated, 900L * i))
        }
        assertFalse(gate.ready(other, 90000))
        assertFalse(gate.ready(other, 90900))
        gate.resetCandidate()
        assertFalse(gate.ready(other, 91800))
        assertFalse(gate.ready(other, 92700))
        assertTrue(gate.ready(other, 93600))
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun originalTemporarilyRemovesAllDrawingWithoutDroppingTheEditSession() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = FloatingDetectionOverlayView(context)
        val width = context.resources.displayMetrics.widthPixels
        val height = context.resources.displayMetrics.heightPixels
        view.layout(0, 0, width, height)
        val rect = RectF(10f, 10f, width * .8f, height * .6f)
        view.setTranslationSession(width, height, listOf(BubbleTranslation(1, rect, translatedText = "VL")))
        val canvas = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        fun draw(): Boolean {
            canvas.eraseColor(Color.TRANSPARENT)
            view.draw(android.graphics.Canvas(canvas))
            return canvas.getPixel(width / 4, height / 4) != Color.TRANSPARENT
        }
        for (editing in listOf(true, false)) {
            view.setEditMode(editing)
            assertTrue(draw())
            view.showOriginal = true
            assertFalse(draw())
            view.showOriginal = false
            assertTrue(draw())
        }
        view.showOriginal = true
        view.clearDetections()
        view.showOriginal = false
        assertFalse(draw())
        canvas.recycle()
    }
}
