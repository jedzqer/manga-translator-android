package com.manga.translate.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.roundToInt
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import androidx.annotation.Keep
import org.tensorflow.lite.Interpreter

/** All calls are serialized by TypesetOverlays. The supplied crop stays caller-owned. */
internal class ComicTextMask(context: Context) : AutoCloseable {
    private val side = 384
    private val model = context.assets.openFd("models/typesetting/comic-text-mask.tflite").use { asset ->
        FileInputStream(asset.fileDescriptor).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.declaredLength)
        }
    }
    private val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2))
    private val input = ByteBuffer.allocateDirect(side * side * 3).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(side * side * 4).order(ByteOrder.nativeOrder())
    private val rgbBytes = ByteArray(side * side * 3)
    private val probabilities = FloatArray(side * side)

    fun repair(crop: Bitmap, target: android.graphics.Rect, polygon: List<Float>, bounds: RectF): TypesetOverlays.Patch? {
        check(OpenCVLoader.initLocal())
        val owned = mutableListOf<Mat>()
        fun Mat.owned() = also { owned.add(it) }
        try {
            val rgba = Mat().owned()
            val rgb = Mat().owned()
            Utils.bitmapToMat(crop, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val restored = Mat().owned()
            val roi = Rect(target.left, target.top, target.width(), target.height())
            val interior = if (polygon.isEmpty()) null else Mat.zeros(rgb.size(), CvType.CV_8U).owned().also {
                val vertices = MatOfPoint(*polygon.chunked(2).map { (x, y) ->
                    Point(x.toDouble(), y.toDouble())
                }.toTypedArray())
                try {
                    Imgproc.fillPoly(it, listOf(vertices), Scalar.all(255.0))
                } finally {
                    vertices.release()
                }
            }
            val inputRgb = if (interior == null) rgb else Mat(rgb.size(), rgb.type(), Scalar.all(255.0)).owned().also {
                rgb.copyTo(it, interior)
            }
            val text = inputRgb.submat(roi).owned()
            predict(text, restored)
            val confident = Mat().owned()
            val mask = Mat().owned()
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0)).owned()
            val fullMask = Mat.zeros(rgb.size(), CvType.CV_8U).owned()
            fun updateMask() {
                Imgproc.threshold(restored, confident, 0.5, 255.0, Imgproc.THRESH_BINARY)
                confident.convertTo(mask, CvType.CV_8U)
                Imgproc.dilate(mask, mask, kernel)
                // Grow only into model-supported antialiased edges, including in contourless crops.
                Imgproc.threshold(restored, confident, 0.2, 255.0, Imgproc.THRESH_BINARY)
                confident.convertTo(confident, CvType.CV_8U)
                Core.bitwise_and(mask, confident, mask)
                mask.copyTo(fullMask.submat(roi).owned())
                if (interior != null) Core.bitwise_and(fullMask, interior, fullMask)
            }
            val inside = if (interior == null) null else ByteArray(crop.width * crop.height).also {
                interior.get(0, 0, it)
            }
            fun whiteOverlay(): TypesetOverlays.Patch? {
                inside ?: return null
                val strokes = ByteArray(inside.size)
                fullMask.get(0, 0, strokes)
                return whiteBubbleOverlay(crop, inside, strokes, bounds)
            }
            val firstOverlay = if (inside != null) {
                updateMask()
                whiteOverlay()
            } else null
            // Once the background and ink style are established, close-ups add no repair pixels.
            if (firstOverlay != null) return firstOverlay
            // Narrow strips can lose small or slanted glyphs when the long edge is fit to 384.
            // A pair of overlapping close-ups provides higher-resolution evidence at both ends.
            val w = text.cols()
            val h = text.rows()
            val longest = maxOf(w, h)
            val narrow = longest >= 2 * minOf(w, h)
            if (narrow) {
                val span = (longest * 0.60).roundToInt()
                for (start in listOf(0, longest - span)) {
                    val rect = if (h >= w) Rect(0, start, w, span) else Rect(start, 0, span, h)
                    val scores = Mat().owned()
                    predict(text.submat(rect).owned(), scores)
                    val overlap = restored.submat(rect).owned()
                    Core.max(overlap, scores, overlap)
                }
            }
            if (narrow || inside == null) updateMask()
            if (Core.countNonZero(fullMask) == 0) return null

            val samples = Mat().owned()
            Core.bitwise_not(fullMask, samples)
            if (interior != null) Core.bitwise_and(samples, interior, samples)
            if (Core.countNonZero(samples) == 0) return null
            val overlay = if (narrow) whiteOverlay() else firstOverlay
            if (overlay != null) return overlay
            val repaired = Mat().owned()
            FsrFast.repair(rgb.nativeObjAddr, fullMask.nativeObjAddr, samples.nativeObjAddr, repaired.nativeObjAddr)
            Imgproc.cvtColor(repaired, rgba, Imgproc.COLOR_RGB2RGBA)
            // Only repaired pixels cover the drawing. Each of these pixels is fully opaque.
            Core.insertChannel(fullMask, rgba, 3)
            val bitmap = Bitmap.createBitmap(crop.width, crop.height, Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(rgba, it, true)
            }
            return TypesetOverlays.Patch(bitmap, bounds, typesetInk(crop, bitmap))
        } finally {
            owned.asReversed().forEach(Mat::release)
        }
    }

    private fun predict(image: Mat, result: Mat) {
        val owned = mutableListOf<Mat>()
        fun Mat.owned() = also { owned.add(it) }
        try {
            val scale = side.toDouble() / maxOf(image.cols(), image.rows())
            val width = (image.cols() * scale).roundToInt().coerceIn(1, side)
            val height = (image.rows() * scale).roundToInt().coerceIn(1, side)
            val content = Rect(0, 0, width, height)
            val padded = Mat.zeros(side, side, CvType.CV_8UC3).owned()
            Imgproc.resize(image, padded.submat(content).owned(), Size(width.toDouble(), height.toDouble()),
                0.0, 0.0, if (scale < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
            padded.get(0, 0, rgbBytes)
            input.rewind()
            input.put(rgbBytes).rewind()
            output.rewind()
            interpreter.run(input, output)
            output.rewind()
            output.asFloatBuffer().get(probabilities)
            val scores = Mat(side, side, CvType.CV_32F).owned()
            scores.put(0, 0, probabilities)
            Imgproc.resize(scores.submat(content).owned(), result, image.size())
        } finally {
            owned.asReversed().forEach(Mat::release)
        }
    }

    override fun close() = interpreter.close()
}

@Keep
internal object FsrFast {
    init { System.loadLibrary("typeset_fsr") }

    external fun repair(rgb: Long, holes: Long, samples: Long, output: Long)
}
