package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.library.FolderTypesetResult
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.reader.ReaderTypesetOverlays
import com.manga.translate.rendering.BubbleRenderer
import com.manga.translate.rendering.FsrFast
import com.manga.translate.rendering.projectPreviousSpillBubbles
import com.manga.translate.rendering.TypesetOverlays
import com.manga.translate.rendering.TypesetRegion
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar

@RunWith(AndroidJUnit4::class)
class TypesetWorkflowDeviceTest {
    @Test fun nativeRepairIgnoresPixelsOutsideItsSampleMask() {
        assertTrue(OpenCVLoader.initLocal())
        val holes = Mat.zeros(48, 48, CvType.CV_8UC1)
        val samples = Mat.zeros(48, 48, CvType.CV_8UC1)
        val rgb = Mat(48, 48, CvType.CV_8UC3)
        val output = Mat()
        val hole = Rect(12, 17, 4, 10)
        val interior = Rect(11, 11, 26, 26)
        try {
            fun fill(mat: Mat, rect: Rect, color: Scalar) {
                val roi = mat.submat(rect)
                try {
                    roi.setTo(color)
                } finally {
                    roi.release()
                }
            }
            fill(holes, hole, Scalar.all(255.0))
            fill(samples, interior, Scalar.all(255.0))
            fill(samples, hole, Scalar.all(0.0))
            val background = Scalar.all(112.0)
            val outsideColors = listOf(Scalar.all(255.0), Scalar(255.0, 0.0, 0.0))
            val restored = outsideColors.map { outside ->
                rgb.setTo(outside)
                fill(rgb, interior, background)
                fill(rgb, hole, Scalar.all(0.0))
                FsrFast.repair(rgb.nativeObjAddr, holes.nativeObjAddr, samples.nativeObjAddr, output.nativeObjAddr)
                assertArrayEquals(outside.`val`.copyOf(3), output.get(0, 0), 0.0)
                output.get(hole.y + 4, hole.x + 1)
            }
            assertArrayEquals(restored.first(), restored.last(), 0.0)
            assertTrue(restored.first().all { it in 102.0..122.0 })
        } finally {
            listOf(holes, samples, rgb, output).forEach(Mat::release)
        }
    }

    @Test fun folderPreparationDistinguishesBlankFromPlainBlackInk() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = context.appContainer
        val folder = File(context.cacheDir, "typeset-plain-${System.nanoTime()}").apply { mkdirs() }
        val source = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        try {
            val bubble = BubbleTranslation.translated(1, RectF(32f, 36f, 260f, 144f), "a",
                BubbleSource.BUBBLE_DETECTOR).copy(maskContour =
                floatArrayOf(0.1f, 0.2f, 0.81f, 0.2f, 0.81f, 0.8f, 0.1f, 0.8f))
            fun savePage(name: String): File {
                val file = File(folder, name)
                file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                container.translationStore.save(file, TranslationResult(file.name, 320, 180, listOf(bubble)))
                return file
            }
            source.eraseColor(Color.WHITE)
            savePage("blank.png")
            assertEquals(FolderTypesetResult(failures = setOf(1)), container.folderTypesetter.prepare(folder) { _, _ -> })

            Canvas(source).drawText("Hello", 62f, 110f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f })
            val plain = savePage("plain.png")
            val settings = container.settingsStore.loadNormalBubbleRenderSettings()
            val region = requireNotNull(TypesetRegion.from(bubble, 320, 180, settings))
            val patch = requireNotNull(container.typesetOverlays.patch(plain, region))
            try {
                assertNull(patch.bitmap)
                assertNull(patch.ink)
            } finally {
                patch.bitmap?.recycle()
            }
            assertEquals(FolderTypesetResult(prepared = 1, failures = setOf(1)), container.folderTypesetter.prepare(folder) { _, _ -> })
        } finally {
            source.recycle()
            folder.deleteRecursively()
        }
    }

    @Test fun nativePatchRepairsTextOnBothSidesOfSeam() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.cacheDir, "typeset-seam-${System.nanoTime()}").apply { mkdirs() }
        val upper = File(folder, "upper.png")
        val lower = File(folder, "lower.png")
        val strip = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        try {
            strip.eraseColor(Color.GRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f }
            Canvas(strip).drawText("Hello", 54f, 110f, paint)
            for ((index, file) in listOf(upper, lower).withIndex()) {
                val half = Bitmap.createBitmap(strip, 0, 90 * index, 320, 90)
                try {
                    file.outputStream().use { check(half.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    half.recycle()
                }
            }
            val bubble = BubbleTranslation.translated(1, RectF(32f, 36f, 224f, 144f), "a",
                BubbleSource.BUBBLE_DETECTOR).copy(maskContour =
                floatArrayOf(0.1f, 0.4f, 0.7f, 0.4f, 0.7f, 1.6f, 0.1f, 1.6f))
            val page = TranslationResult(upper.name, 320, 90, listOf(bubble))
            val spill = projectPreviousSpillBubbles(page, upper.name, 320, 90).single()
            val settings = context.appContainer.settingsStore.loadNormalBubbleRenderSettings().copy(shrinkPercent = 0)
            val top = requireNotNull(TypesetRegion.from(bubble, 320, 90, settings, next = lower))
            val bottom = requireNotNull(TypesetRegion.from(spill, 320, 90, settings, previous = upper))
            val overlays = context.appContainer.typesetOverlays
            val cache = File(context.cacheDir, TypesetOverlays.CACHE_DIRECTORY)
            val existing = cache.listFiles().orEmpty().toSet()
            val first = requireNotNull(overlays.patch(upper, top))
            val cached = (cache.listFiles().orEmpty().toSet() - existing).single()
            cached.writeBytes(byteArrayOf(1))
            val second = requireNotNull(overlays.patch(lower, bottom))
            try {
                assertTrue(cached.length() > 1)
                assertEquals(first.ink, second.ink)
                assertTrue(requireNotNull(first.bitmap).sameAs(requireNotNull(second.bitmap)))
                for (patch in listOf(first, second)) {
                    val frame = Bitmap.createBitmap(320, 90, Bitmap.Config.ARGB_8888)
                    try {
                        patch.draw(Canvas(frame), RectF(0f, 0f, 320f, 90f))
                        assertTrue((0 until 90).any { y ->
                            (32 until 224).any { x -> Color.alpha(frame.getPixel(x, y)) > 0 }
                        })
                    } finally {
                        frame.recycle()
                    }
                }
            } finally {
                first.bitmap?.recycle()
                second.bitmap?.recycle()
            }
        } finally {
            strip.recycle()
            folder.deleteRecursively()
        }
    }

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
            val region = TypesetRegion(RectF(0.1f, 0.2f, 0.7f, 0.8f))
            instrumentation.runOnMainSync {
                assertNull(overlays.resolve(1, TypesetRegion(RectF(0f, 0f, 0.5f, 0.5f)), file, scope, editing = true))
                assertNull(overlays.resolve(1, region, file, scope, editing = true))
                assertFalse(family.children.any())
                overlays.resolve(1, region, file, scope, editing = false)
            }
            family.children.toList().joinAll()
            instrumentation.runOnMainSync {
                val patch = requireNotNull(overlays.resolve(1, region, file, scope, editing = false))
                assertNotNull(patch.ink)
                patch.draw(Canvas(frame), page)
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
