package com.manga.translate

import android.graphics.RectF
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.rendering.TypesetRegion
import com.manga.translate.settings.NormalBubbleRenderSettings
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TypesetRegionTest {
    private val settings = NormalBubbleRenderSettings(
        shrinkPercent = 10,
        opacityPercent = 100,
        freeBubbleSizeAdjustPercent = 10,
        freeBubbleOpacityPercent = 100
    )

    @Test
    fun `rectangle manual bubble is typeset without any inset`() {
        val bubble = BubbleTranslation.translated(
            1, RectF(20f, 40f, 220f, 140f), "こんばんは", BubbleSource.MANUAL
        )
        val region = requireNotNull(TypesetRegion.from(bubble, 400, 400, settings))
        assertEquals(0.05f, region.bounds.left, 1e-6f)
        assertEquals(0.10f, region.bounds.top, 1e-6f)
        assertEquals(0.55f, region.bounds.right, 1e-6f)
        assertEquals(0.35f, region.bounds.bottom, 1e-6f)
        assertTrue(region.bubbleContour.isEmpty())
    }

    @Test
    fun `ellipse manual bubble keeps its contour and skips the bubble inset`() {
        val contour = floatArrayOf(
            0.50f, 0.10f,
            0.55f, 0.20f,
            0.50f, 0.45f,
            0.45f, 0.20f
        )
        val bubble = BubbleTranslation.translated(
            1, RectF(20f, 40f, 220f, 140f), "こんばんは", BubbleSource.MANUAL, maskContour = contour
        )
        val region = requireNotNull(TypesetRegion.from(bubble, 400, 400, settings))
        assertEquals(0.45f, region.bounds.left, 1e-6f)
        assertEquals(0.10f, region.bounds.top, 1e-6f)
        assertEquals(0.55f, region.bounds.right, 1e-6f)
        assertEquals(0.45f, region.bounds.bottom, 1e-6f)
        assertArrayEquals(contour, region.bubbleContour.toFloatArray(), 1e-6f)
    }

    @Test
    fun `free text still expands by the free bubble adjustment`() {
        val bubble = BubbleTranslation.translated(
            1, RectF(20f, 40f, 220f, 140f), "ABC", BubbleSource.TEXT_DETECTOR
        )
        val region = requireNotNull(TypesetRegion.from(bubble, 400, 400, settings))
        assertEquals(0.025f, region.bounds.left, 1e-6f)
        assertEquals(0.0875f, region.bounds.top, 1e-6f)
        assertEquals(0.575f, region.bounds.right, 1e-6f)
        assertEquals(0.3625f, region.bounds.bottom, 1e-6f)
    }

    @Test
    fun `manual bubble without display text is skipped`() {
        val pending = BubbleTranslation.pending(1, RectF(20f, 40f, 220f, 140f), "", BubbleSource.MANUAL)
        assertNull(TypesetRegion.from(pending, 400, 400, settings))
        val blank = BubbleTranslation.translated(2, RectF(20f, 40f, 220f, 140f), "   ", BubbleSource.MANUAL)
        assertNull(TypesetRegion.from(blank, 400, 400, settings))
    }

    @Test
    fun `unknown source is still rejected`() {
        val bubble = BubbleTranslation.translated(
            1, RectF(20f, 40f, 220f, 140f), "ABC", BubbleSource.UNKNOWN
        )
        assertNull(TypesetRegion.from(bubble, 400, 400, settings))
    }

    @Test
    fun `manual bubble never straddles a page seam`() {
        val bubble = BubbleTranslation.translated(
            1, RectF(20f, 340f, 220f, 440f), "ABC", BubbleSource.MANUAL,
            ownerImageName = "002.jpg"
        )
        val region = requireNotNull(TypesetRegion.from(bubble, 400, 400, settings, next = File("003.jpg")))
        assertNull(region.seam)
        val fromPrevious = BubbleTranslation.translated(
            3, RectF(20f, 40f, 220f, 140f), "ABC", BubbleSource.MANUAL,
            ownerImageName = "001.jpg"
        )
        val previousRegion = requireNotNull(
            TypesetRegion.from(fromPrevious, 400, 400, settings, previous = File("001.jpg"))
        )
        assertNull(previousRegion.seam)
    }

    @Test
    fun `detected bubble still straddles the page seam`() {
        val contour = floatArrayOf(0.05f, 0.85f, 0.55f, 0.85f, 0.55f, 0.99f, 0.05f, 0.99f)
        val bubble = BubbleTranslation.translated(
            2, RectF(20f, 340f, 220f, 440f), "ABC", BubbleSource.BUBBLE_DETECTOR,
            maskContour = contour, ownerImageName = "002.jpg"
        )
        val next = File("003.jpg")
        val region = requireNotNull(TypesetRegion.from(bubble, 400, 400, settings, next = next))
        assertEquals(next.name, region.seam?.neighbor?.name)
        assertEquals(false, region.seam?.onLowerPage)

        val previous = File("001.jpg")
        val spill = BubbleTranslation.translated(
            4, RectF(20f, 40f, 220f, 140f), "ABC", BubbleSource.BUBBLE_DETECTOR,
            maskContour = contour, ownerImageName = "001.jpg"
        )
        val spillRegion = requireNotNull(TypesetRegion.from(spill, 400, 400, settings, previous = previous))
        assertEquals(previous.name, spillRegion.seam?.neighbor?.name)
        assertEquals(true, spillRegion.seam?.onLowerPage)
    }
}