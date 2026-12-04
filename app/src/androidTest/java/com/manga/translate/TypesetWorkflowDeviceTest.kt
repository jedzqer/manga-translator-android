package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.ReaderTypesetOverlays
import com.manga.translate.rendering.BubbleRenderer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TypesetWorkflowDeviceTest {
    @Test fun editingDefersNativePatchUntilConfirmedAndNormalBubbleExportMatches() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val folder = File(context.cacheDir, "typeset-test-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folder, "page.png")
        val source = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val page = RectF(0f, 0f, 320f, 180f)
        val prefs = context.appContainer.libraryPreferencesGateway
        try {
            source.eraseColor(Color.GRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f }
            val canvas = Canvas(source)
            paint.color = Color.WHITE
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 5f
            canvas.drawText("Hello", 54f, 110f, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            canvas.drawText("Hello", 54f, 110f, paint)
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val family = Job()
            val scope = CoroutineScope(family + Dispatchers.Main)
            val frame = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
            val overlays = ReaderTypesetOverlays<Int>(context) {}
            val region = RectF(0.1f, 0.2f, 0.7f, 0.8f)
            instrumentation.runOnMainSync {
                overlays.draw(Canvas(frame), page, 1, RectF(0f, 0f, 0.5f, 0.5f), file, scope, editing = true)
                overlays.draw(Canvas(frame), page, 1, region, file, scope, editing = true)
                assertFalse(family.children.any())
                overlays.draw(Canvas(frame), page, 1, region, file, scope, editing = false)
            }
            family.children.toList().joinAll()
            instrumentation.runOnMainSync {
                assertNotNull(overlays.ink(1))
                overlays.draw(Canvas(frame), page, 1, region, file, scope, editing = false)
            }
            val pixels = IntArray(frame.width * frame.height)
            frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
            assertTrue("Native model must remove strokes", pixels.count { Color.alpha(it) > 0 } > 100)
            assertEquals(Color.TRANSPARENT, frame.getPixel(35, 40))
            frame.recycle()
            family.cancel()

            val bubbles = listOf(BubbleSource.BUBBLE_DETECTOR, BubbleSource.MANUAL).mapIndexed { i, kind ->
                BubbleTranslation.translated(i, RectF(10f + 155 * i, 20f, 155f + 155 * i, 160f), "ABC", kind)
            }
            val translation = TranslationResult(file.name, 320, 180, bubbles)
            val renderer = BubbleRenderer(context)
            val normal = renderer.render(source.copy(Bitmap.Config.ARGB_8888, true), translation, BubbleLayoutMode.HORIZONTAL, file)
            prefs.setTypesettingEnabled(folder, true)
            val enabled = renderer.render(source.copy(Bitmap.Config.ARGB_8888, true), translation, BubbleLayoutMode.HORIZONTAL, file)
            assertTrue(normal.sameAs(enabled))
            normal.recycle()
            enabled.recycle()
        } finally {
            prefs.setTypesettingEnabled(folder, false)
            source.recycle()
            folder.deleteRecursively()
        }
    }
}
