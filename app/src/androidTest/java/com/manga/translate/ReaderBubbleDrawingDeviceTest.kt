package com.manga.translate

import com.manga.translate.model.BubbleLayoutMode
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.FloatingTranslationView
import com.manga.translate.settings.NormalBubbleRenderSettings
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderBubbleDrawingDeviceTest {
    @Test
    fun drawsHorizontalAndVerticalTranslationOnPage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pageWidth = 240
        val pageHeight = 320
        val frame = Bitmap.createBitmap(pageWidth, pageHeight, Bitmap.Config.ARGB_8888)
        val bubble = BubbleTranslation.translated(
            1, RectF(30f, 30f, 210f, 290f), "你到底在做什么", BubbleSource.BUBBLE_DETECTOR
        )
        val translation = TranslationResult("page.png", pageWidth, pageHeight, listOf(bubble))
        try {
            instrumentation.runOnMainSync {
                val view = FloatingTranslationView(instrumentation.targetContext)
                view.layout(0, 0, pageWidth, pageHeight)
                view.setDisplayRect(RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat()))
                view.setTranslations(translation)

                for (horizontal in listOf(true, false)) {
                    view.setNormalBubbleRenderSettings(NormalBubbleRenderSettings(
                        shrinkPercent = 0,
                        opacityPercent = 0,
                        freeBubbleSizeAdjustPercent = 0,
                        freeBubbleOpacityPercent = 0,
                    ))
                    view.setBubbleLayoutMode(BubbleLayoutMode.fromHorizontal(horizontal))
                    frame.eraseColor(Color.WHITE)
                    view.draw(Canvas(frame))

                    val pixels = IntArray(pageWidth * pageHeight)
                    frame.getPixels(pixels, 0, pageWidth, 0, 0, pageWidth, pageHeight)
                    assertTrue("Missing translated text, horizontal=$horizontal", pixels.any { pixel ->
                        Color.red(pixel) < 128 && Color.green(pixel) < 128 && Color.blue(pixel) < 128
                    })
                }
            }
        } finally {
            frame.recycle()
        }
    }
}
