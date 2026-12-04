package com.manga.translate

import android.graphics.RectF
import android.text.Layout
import android.text.TextPaint
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.rendering.BubbleTextAvoidance
import com.manga.translate.rendering.BubbleTextLayoutCache
import com.manga.translate.rendering.BubbleTextLayoutPreparer
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.rendering.PageBubbleGeometry
import com.manga.translate.rendering.projectPreviousSpillBubbles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class PageBubbleGeometryDeviceTest {
    @Test
    fun overlappingFramesOnlyMoveTextWhenTheLinesCollide() {
        val cache = BubbleTextLayoutCache()
        val paint = TextPaint()
        val mode = BubbleLayoutMode.HORIZONTAL
        val alignment = Layout.Alignment.ALIGN_CENTER
        val text = "MMMM"
        val first = RectF(0f, 0f, 120f, 60f)
        fun line(rect: RectF): RectF {
            val prepared = cache.prepare(mode, text, rect.width().toInt(), rect.height().toInt(), 100,
                paint, alignment) as BubbleTextLayoutPreparer.Horizontal
            val layout = prepared.layout
            val top = rect.centerY() - layout.height / 2f
            val x = rect.centerX() - layout.width / 2f
            return RectF(x + layout.getLineLeft(0), top, x + layout.getLineRight(0), top + layout.height)
        }
        val separated = RectF(115f, 58f, 235f, 118f)
        val untouched = BubbleTextAvoidance(cache, mode, paint, alignment)
        untouched.add(0, first, "i", 20)
        untouched.add(1, separated, "i", 20)
        untouched.resolve()
        assertEquals(first, untouched.rect(0, first))
        assertEquals(separated, untouched.rect(1, separated))

        val second = RectF(90f, 0f, 210f, 60f)
        assertTrue(RectF.intersects(line(first), line(second)))
        val plan = BubbleTextAvoidance(cache, mode, paint, alignment)
        plan.add(0, first, text, 100)
        plan.add(1, second, text, 100)
        plan.resolve()
        assertTrue(!RectF.intersects(line(plan.rect(0, first)), line(plan.rect(1, second))))
    }

    @Test
    fun verticalTextMovesAwayFromFixedCrossPageContinuation() {
        val plan = BubbleTextAvoidance(BubbleTextLayoutCache(), BubbleLayoutMode.VERTICAL,
            TextPaint(), Layout.Alignment.ALIGN_CENTER)
        val spill = RectF(0f, -10f, 52f, 180f)
        val adjacent = RectF(30f, 0f, 82f, 190f)
        plan.add(0, spill, "你好世界", 100, pinned = true)
        plan.add(1, adjacent, "春夏秋冬", 100)
        plan.resolve()
        assertEquals(spill, plan.rect(0, spill))
        assertTrue(plan.rect(1, adjacent) != adjacent)
    }

    @Test
    fun readerZoomAndExportMeasureIdenticalTextArea() {
        val bubble = BubbleTranslation.translated(1, RectF(0f, 0f, 54f, 180f),
            "你到底在做什么", BubbleSource.BUBBLE_DETECTOR)
        val reader = PageBubbleGeometry(bubble, 1080, 1920, RectF(12f, 24f, 372f, 664f), 0)
        val export = PageBubbleGeometry(bubble, 1080, 1920, RectF(0f, 0f, 1080f, 1920f), 0)
        assertTrue(export.textRect.width() > 0f)
        assertEquals(export.textRect, reader.textRect)
        val displayBounds = RectF()
        reader.displayPath.computeBounds(displayBounds, true)
        assertEquals(RectF(12f, 24f, 30f, 84f), displayBounds)
    }

    @Test
    fun differentWidthSpillContinuesAtSameLayoutSize() {
        val bubble = BubbleTranslation.translated(1, RectF(20f, 920f, 84f, 1100f),
            "你到底在做什么", BubbleSource.BUBBLE_DETECTOR)
        val owner = TranslationResult("1.png", 1080, 1000, listOf(bubble))
        val spill = projectPreviousSpillBubbles(owner, owner.imageName, 540, 750).single()
        val first = PageBubbleGeometry(bubble, 1080, 1000, RectF(0f, 0f, 1080f, 1000f), 0)
        val second = PageBubbleGeometry(spill, 540, 750, RectF(0f, 0f, 540f, 750f), 0)
        val expected = RectF(first.textRect).apply { offset(0f, -first.layoutPage.height()) }
        assertEquals(expected.left, second.textRect.left, 0.001f)
        assertEquals(expected.top, second.textRect.top, 0.001f)
        assertEquals(expected.right, second.textRect.right, 0.001f)
        assertEquals(expected.bottom, second.textRect.bottom, 0.001f)
    }
}
