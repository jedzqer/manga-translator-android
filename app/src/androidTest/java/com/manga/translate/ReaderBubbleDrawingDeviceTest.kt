package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.FloatingTranslationView
import com.manga.translate.settings.NormalBubbleRenderSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderBubbleDrawingDeviceTest {
    @Test
    fun freeTextKeepsItsNormalBackgroundWhileTypesettingIsDeferred() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "reader-typeset-${System.nanoTime()}")
        val preferences = context.appContainer.libraryPreferencesGateway
        val frame = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        try {
            preferences.setTypesettingEnabled(folder, true)
            instrumentation.runOnMainSync {
                val view = FloatingTranslationView(context)
                view.layout(0, 0, 160, 160)
                view.setDisplayRect(RectF(0f, 0f, 160f, 160f))
                view.setNormalBubbleRenderSettings(NormalBubbleRenderSettings(
                    shrinkPercent = 0,
                    opacityPercent = 100,
                    freeBubbleSizeAdjustPercent = 0,
                    freeBubbleOpacityPercent = 100,
                    autoAdaptFreeBubbleColor = false,
                    freeBubbleTextFillPercent = 40
                ))
                view.setEditMode(false, deferTypesetting = true)
                view.setSourceImageFile(File(folder, "page.png"))
                view.setTranslations(TranslationResult("page.png", 160, 160, listOf(
                    BubbleTranslation.translated(
                        1, RectF(10f, 10f, 150f, 150f), "Text", BubbleSource.TEXT_DETECTOR
                    )
                )))

                frame.eraseColor(Color.MAGENTA)
                view.draw(Canvas(frame))

                assertEquals(Color.WHITE, frame.getPixel(24, 80))
            }
        } finally {
            preferences.setTypesettingEnabled(folder, false)
            frame.recycle()
        }
    }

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
