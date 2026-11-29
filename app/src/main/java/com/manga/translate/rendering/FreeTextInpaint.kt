package com.manga.translate.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.manga.translate.di.appContainer
import com.manga.translate.platform.AppLogger
import java.io.File
import kotlin.math.ceil
import org.opencv.android.Utils
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.photo.Photo
import org.opencv.imgproc.Imgproc

internal object FreeTextInpaint {
    private const val TIGHT_SELECTION_MAX_SIDE = 96

    private val ready by lazy {
        try {
            OpenCVLoader.initLocal()
        } catch (error: LinkageError) {
            AppLogger.log("FreeTextInpaint", "OpenCV unavailable", error)
            false
        }
    }

    // Transparent outside the stroke mask, so overlapping overlays keep their contents.
    class Patch(val bitmap: Bitmap?, val samplingBitmap: Bitmap, val normalizedBounds: RectF) {
        fun draw(canvas: Canvas, page: RectF, alpha: Int) {
            val overlay = bitmap ?: return
            val r = normalizedBounds
            val target = RectF(page.left + r.left * page.width(), page.top + r.top * page.height(),
                page.left + r.right * page.width(), page.top + r.bottom * page.height())
            canvas.drawBitmap(overlay, null, target, Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha })
        }
    }

    // A coarse, filtered color field keeps the glyph backing available while OCR runs.
    @Suppress("DEPRECATION")
    fun preview(bitmap: Bitmap?, file: File?, region: RectF): Patch? {
        val decoder = if (file != null) runCatching {
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        }.getOrNull() else null
        try {
            val source = bitmap?.takeUnless { it.isRecycled }
            val w = decoder?.width ?: source?.width ?: return null
            val h = decoder?.height ?: source?.height ?: return null
            val crop = Rect((region.left * w).toInt(), (region.top * h).toInt(),
                ceil(region.right * w).toInt(), ceil(region.bottom * h).toInt())
            if (!crop.intersect(0, 0, w, h)) return null
            val longest = maxOf(crop.width(), crop.height())
            val previewSide = if (ready) 96 else 8
            val sample = Integer.highestOneBit((longest / previewSide).coerceAtLeast(1))
            val decoded = decoder?.decodeRegion(crop, android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
            })
            try {
                val input = decoded ?: source ?: return null
                val scale = minOf(1.0, previewSide.toDouble() / longest)
                val small = Bitmap.createBitmap(ceil(crop.width() * scale).toInt(),
                    ceil(crop.height() * scale).toInt(), Bitmap.Config.ARGB_8888)
                Canvas(small).drawBitmap(input, if (decoded == null) crop else null,
                    Rect(0, 0, small.width, small.height), Paint(Paint.FILTER_BITMAP_FLAG))
                val samples = if (ready) {
                    val rgba = Mat()
                    try {
                        Utils.bitmapToMat(small, rgba)
                        blurredSamples(rgba)
                    } finally {
                        rgba.release()
                        small.recycle()
                    }
                } else small
                return Patch(null, samples, RectF(crop.left.toFloat() / w, crop.top.toFloat() / h,
                    crop.right.toFloat() / w, crop.bottom.toFloat() / h))
            } finally {
                decoded?.recycle()
            }
        } catch (e: RuntimeException) {
            AppLogger.log("FreeTextInpaint", "Could not sample text background", e)
            return null
        } finally {
            decoder?.recycle()
        }
    }

    @Suppress("DEPRECATION")
    fun create(context: Context, bitmap: Bitmap?, file: File?, normalized: RectF): Patch? {
        if (!ready) return null
        val decoder = if (file != null) {
            runCatching { BitmapRegionDecoder.newInstance(file.absolutePath, false) }.getOrNull()
        } else null
        try {
            val source = bitmap?.takeUnless { it.isRecycled }
            val w = decoder?.width ?: source?.width ?: return null
            val h = decoder?.height ?: source?.height ?: return null
            val box = Rect((normalized.left * w).toInt(), (normalized.top * h).toInt(),
                ceil(normalized.right * w).toInt(), ceil(normalized.bottom * h).toInt())
            if (!box.intersect(0, 0, w, h) || minOf(box.width(), box.height()) < 5) return null
            val crop = Rect(box).apply {
                // Include enough context for the line detector on thin captions.
                inset(-maxOf(4, (32 - width()).coerceAtLeast(0)),
                    -maxOf(4, (32 - height()).coerceAtLeast(0)))
                intersect(0, 0, w, h)
            }
            // Bound the working image even for large hand-drawn boxes.
            var sample = 1
            while (ceil(crop.width().toDouble() / sample) *
                ceil(crop.height().toDouble() / sample) > 262144
            ) sample *= 2
            val width = ceil(crop.width().toDouble() / sample).toInt()
            val height = ceil(crop.height().toDouble() / sample).toInt()
            val local = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val target = Rect(0, 0, width, height)
            if (decoder == null) {
                Canvas(local).drawBitmap(source ?: return null, crop, target, Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded = decoder.decodeRegion(crop, options) ?: return null
                try { Canvas(local).drawBitmap(decoded, null, target, null) }
                finally { decoded.recycle() }
            }
            val pixels = IntArray(width * height)
            local.getPixels(pixels, 0, width, 0, 0, width, height)
            val sx = width.toFloat() / crop.width()
            val sy = height.toFloat() / crop.height()
            val strokesBox = Rect(((box.left - crop.left) * sx).toInt(), ((box.top - crop.top) * sy).toInt(),
                ceil((box.right - crop.left) * sx).toInt(), ceil((box.bottom - crop.top) * sy).toInt()).apply { intersect(target) }
            // Small selections already localize the strokes. A large selection may contain
            // whole panels, so require text-line evidence before touching their artwork.
            val tightSelection = maxOf(strokesBox.width(), strokesBox.height()) <= TIGHT_SELECTION_MAX_SIDE && sample == 1
            val detected = if (tightSelection) {
                listOf(strokesBox)
            } else {
                context.appContainer.ocrEngineRegistry.getEnglishLineDetector("FreeTextInpaint")
                    ?.detectLines(local).orEmpty().mapNotNull { line ->
                        val bounds = Rect(line.left.toInt(), line.top.toInt(),
                            ceil(line.right).toInt(), ceil(line.bottom).toInt())
                        bounds.takeIf { Rect.intersects(it, strokesBox) }
                    }
            }
            val completeLines = if (tightSelection) detected else detected.filter {
                it.left > 0 && it.top > 0 && it.right < width && it.bottom < height
            }
            detected.forEach { it.intersect(strokesBox) }
            val samples = if (detected.isEmpty() || minOf(width, height) < 5) null else
                repair(pixels, width, height, strokesBox, completeLines, detected, tightSelection)
            if (samples == null) {
                local.recycle()
                return null
            }
            local.setPixels(pixels, 0, width, 0, 0, width, height)
            return Patch(local, samples, RectF(crop.left.toFloat()/w, crop.top.toFloat()/h,
                crop.right.toFloat()/w, crop.bottom.toFloat()/h))
        } catch (e: RuntimeException) {
            AppLogger.log("FreeTextInpaint", "Could not repair text region", e)
            return null
        } finally {
            decoder?.recycle()
        }
    }

    // Average fine ink and screentone first. Interpolation of this small Gaussian field
    // supplies local color at any display scale without blurring a full crop per bubble.
    private fun blurredSamples(image: Mat): Bitmap {
        val scale = minOf(1.0, 24.0 / maxOf(image.cols(), image.rows()))
        val width = ceil(image.cols() * scale).toInt()
        val height = ceil(image.rows() * scale).toInt()
        val field = Mat()
        try {
            Imgproc.resize(image, field, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.GaussianBlur(field, field, Size(5.0, 5.0), 0.0)
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(field, it) }
        } finally {
            field.release()
        }
    }

    private fun repair(pixels: IntArray, w: Int, h: Int, box: Rect,
        lines: List<Rect>, outlineLines: List<Rect>, tightSelection: Boolean): Bitmap? {
        val rgb = Mat(h, w, CvType.CV_8UC3)
        val gray = Mat()
        val mask = Mat()
        val result = Mat()
        val kernel = Mat.ones(3, 3, CvType.CV_8U)
        try {
            val bytes = ByteArray(pixels.size * 3)
            for (i in pixels.indices) {
                val color = pixels[i]
                bytes[3*i] = Color.red(color).toByte()
                bytes[3*i+1] = Color.green(color).toByte()
                bytes[3*i+2] = Color.blue(color).toByte()
            }
            rgb.put(0, 0, bytes)
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)
            // Suppress fine screentone dots before selecting strokes. Repair uses the original RGB.
            Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), 0.0)
            val luminance = ByteArray(pixels.size)
            gray.get(0, 0, luminance)
            val lightRegions = ByteArray(pixels.size)
            val darkRegions = ByteArray(pixels.size)
            for (line in lines) {
                var sum = 0L
                for (y in line.top until line.bottom) for (x in line.left until line.right) {
                    sum += luminance[y * w + x].toInt() and 255
                }
                val region = if (sum >= 128L * line.width() * line.height()) lightRegions else darkRegions
                for (y in line.top until line.bottom) {
                    region.fill(1, y * w + line.left, y * w + line.right)
                }
            }
            val selected = ByteArray(pixels.size)
            mask.create(h, w, CvType.CV_8U)
            mask.setTo(Scalar.all(0.0))
            collectStrokes(gray, lightRegions, true, tightSelection, selected) {
                addOutlinedGlyphs(it, mask, outlineLines, luminance)
            }
            collectStrokes(gray, darkRegions, false, tightSelection, selected)
            // A noisy small crop can exhaust the ordinary ink budget even though its
            // enclosed letters are well localized. Budget the two masks independently.
            val boxArea = box.width() * box.height()
            val ordinaryLimit = (boxArea * if (tightSelection) 0.35 else 0.65).toInt()
            val totalLimit = (boxArea * 0.65).toInt()
            val roi = org.opencv.core.Rect(box.left, box.top, box.width(), box.height())
            fun inkInBox(mat: Mat): Int {
                val inside = mat.submat(roi)
                return try { Core.countNonZero(inside) } finally { inside.release() }
            }
            result.create(h, w, CvType.CV_8U)
            result.put(0, 0, selected)
            Imgproc.dilate(result, result, kernel)
            val ordinaryInk = inkInBox(result)
            if (ordinaryInk > ordinaryLimit) result.setTo(Scalar.all(0.0))
            Imgproc.dilate(mask, mask, kernel)
            Core.bitwise_or(mask, result, mask)
            if (inkInBox(mask) > totalLimit) result.copyTo(mask)
            val ink = inkInBox(mask)
            if (ink == 0) return null
            val strokes = ByteArray(pixels.size)
            mask.get(0, 0, strokes)
            for (i in strokes.indices) if (!box.contains(i % w, i / w)) strokes[i] = 0
            mask.put(0, 0, strokes)
            if (ordinaryInk in 1..ordinaryLimit && ink < ordinaryLimit) {
                extendStrokeOutlines(rgb, mask, pixels, selected, strokes, lightRegions, darkRegions,
                    ordinaryLimit - ink)
            }
            Photo.inpaint(rgb, mask, result, 3.0, Photo.INPAINT_TELEA)
            result.get(0, 0, bytes)
            for (i in pixels.indices) {
                val repaired = Color.argb(Color.alpha(pixels[i]), bytes[3*i].toInt() and 255,
                    bytes[3*i+1].toInt() and 255, bytes[3*i+2].toInt() and 255)
                pixels[i] = if (strokes[i].toInt() == 0) Color.TRANSPARENT else repaired
            }
            return blurredSamples(result)
        } finally {
            rgb.release()
            gray.release()
            mask.release()
            result.release()
            kernel.release()
        }
    }

    // Only closed interiors inside a detected line can supply a glyph core. Restrict
    // its rim to nearby dark ink, even when adjacent letters share a single outline.
    private fun addOutlinedGlyphs(ink: Mat, mask: Mat, lines: List<Rect>, luminance: ByteArray) {
        val interiors = Mat()
        val labels = Mat()
        val stats = Mat()
        val centers = Mat()
        val band = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(11.0, 11.0))
        try {
            Core.bitwise_not(ink, interiors)
            val count = Imgproc.connectedComponentsWithStats(interiors, labels, stats, centers, 4, CvType.CV_32S)
            val boxes = IntArray(count * Imgproc.CC_STAT_MAX)
            stats.get(0, 0, boxes)
            val width = ink.cols()
            val height = ink.rows()
            val eligible = BooleanArray(count)
            for (id in 1 until count) {
                val offset = id * Imgproc.CC_STAT_MAX
                val x = boxes[offset + Imgproc.CC_STAT_LEFT]
                val y = boxes[offset + Imgproc.CC_STAT_TOP]
                val right = x + boxes[offset + Imgproc.CC_STAT_WIDTH]
                val bottom = y + boxes[offset + Imgproc.CC_STAT_HEIGHT]
                eligible[id] = x > 0 && y > 0 && right < width && bottom < height &&
                    boxes[offset + Imgproc.CC_STAT_AREA] >= 8 && lines.any { it.contains(x, y, right, bottom) }
            }
            if (!eligible.any { it }) return
            // Exclude broad openings such as furniture frames. A letter core stays
            // close to its rim, and contains bright pixels even after smoothing.
            Imgproc.dilate(ink, band, kernel, org.opencv.core.Point(-1.0, -1.0), 2)
            val cores = ByteArray(luminance.size)
            band.get(0, 0, cores)
            val ids = IntArray(cores.size)
            labels.get(0, 0, ids)
            val bright = IntArray(count)
            for (i in ids.indices) {
                val id = ids[i]
                if (cores[i] == 0.toByte()) eligible[id] = false
                if ((luminance[i].toInt() and 255) >= 215) bright[id]++
            }
            for (id in 1 until count) {
                if (bright[id] * 5 < boxes[id * Imgproc.CC_STAT_MAX + Imgproc.CC_STAT_AREA]) eligible[id] = false
            }
            if (!eligible.any { it }) return
            for (i in ids.indices) cores[i] = if (eligible[ids[i]]) 0xff.toByte() else 0
            mask.put(0, 0, cores)
            Imgproc.dilate(mask, band, kernel)
            Core.bitwise_and(band, ink, band)
            Core.bitwise_or(mask, band, mask)
        } finally {
            kernel.release()
            band.release()
            centers.release()
            stats.release()
            labels.release()
            interiors.release()
        }
    }

    // Around a consistent background, RGB contrast also reveals outlines with the
    // same luminance as the page. Require the whole component to follow existing ink.
    private fun extendStrokeOutlines(
        rgb: Mat, mask: Mat, pixels: IntArray, seeds: ByteArray, strokes: ByteArray,
        lightRegions: ByteArray, darkRegions: ByteArray, remainingCoverage: Int
    ) {
        val background = borderColor(pixels, rgb.cols(), rgb.rows()) ?: return
        val red = Color.red(background)
        val green = Color.green(background)
        val blue = Color.blue(background)
        val foreground = Mat()
        val labels = Mat()
        val band = Mat()
        val kernel = Mat.ones(7, 7, CvType.CV_8U)
        try {
            Core.inRange(rgb, Scalar(red - 18.0, green - 18.0, blue - 18.0),
                Scalar(red + 18.0, green + 18.0, blue + 18.0), foreground)
            Core.bitwise_not(foreground, foreground)
            Imgproc.dilate(mask, band, kernel)
            Core.subtract(band, mask, labels)
            Core.bitwise_and(labels, foreground, labels)
            if (Core.countNonZero(labels) == 0) return

            val count = Imgproc.connectedComponents(foreground, labels)
            val ids = IntArray(pixels.size)
            labels.get(0, 0, ids)
            val nearStroke = ByteArray(pixels.size)
            band.get(0, 0, nearStroke)
            val anchored = BooleanArray(count)
            val contained = BooleanArray(count) { true }
            contained[0] = false
            for (i in ids.indices) {
                val id = ids[i]
                if (id == 0) continue
                if (seeds[i] != 0.toByte()) anchored[id] = true
                if (nearStroke[i] == 0.toByte() || (lightRegions[i] == 0.toByte() && darkRegions[i] == 0.toByte())) {
                    contained[id] = false
                }
            }
            val expanded = strokes.copyOf()
            var added = 0
            for (i in ids.indices) {
                val id = ids[i]
                if (strokes[i] == 0.toByte() && anchored[id] && contained[id]) {
                    if (++added > remainingCoverage) return
                    expanded[i] = 0xff.toByte()
                }
            }
            if (added > 0) {
                expanded.copyInto(strokes)
                mask.put(0, 0, strokes)
            }
        } finally {
            foreground.release()
            labels.release()
            band.release()
            kernel.release()
        }
    }

    private fun borderColor(pixels: IntArray, width: Int, height: Int): Int? {
        val samples = IntArray(64)
        for (i in 0 until 16) {
            val x = i * (width - 1) / 15
            val y = i * (height - 1) / 15
            samples[4 * i] = pixels[x]
            samples[4 * i + 1] = pixels[(height - 1) * width + x]
            samples[4 * i + 2] = pixels[y * width]
            samples[4 * i + 3] = pixels[y * width + width - 1]
        }
        // Any representative border sample is sufficient if the consensus check passes.
        samples.sort()
        val typical = samples[samples.size / 2]
        val red = Color.red(typical)
        val green = Color.green(typical)
        val blue = Color.blue(typical)
        val matching = samples.count {
            Color.red(it) in red - 12..red + 12 && Color.green(it) in green - 12..green + 12 &&
                Color.blue(it) in blue - 12..blue + 12
        }
        return typical.takeIf { matching >= 52 }
    }

    private fun collectStrokes(
        gray: Mat, region: ByteArray, lightBackground: Boolean,
        tightSelection: Boolean, selected: ByteArray, inspectCandidates: ((Mat) -> Unit)? = null
    ) {
        val hasRegion = region.any { it != 0.toByte() }
        if (!hasRegion && inspectCandidates == null) return
        val candidates = Mat()
        val labels = Mat()
        try {
            val block = minOf(31, gray.cols(), gray.rows()).let { if (it % 2 == 0) it - 1 else it }
            val contrast = if (tightSelection) 8.0 else 16.0
            Imgproc.adaptiveThreshold(gray, candidates, 255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                if (lightBackground) Imgproc.THRESH_BINARY_INV else Imgproc.THRESH_BINARY,
                block, if (lightBackground) contrast else -contrast)
            inspectCandidates?.invoke(candidates)
            if (!hasRegion) return
            if (tightSelection) {
                val strokes = ByteArray(region.size)
                candidates.get(0, 0, strokes)
                for (i in region.indices) if (region[i] != 0.toByte()) selected[i] = strokes[i]
                return
            }
            // Label before clipping. A contour that continues into hair, a panel rule or
            // a balloon outline must survive even where it runs through a detected line.
            val count = Imgproc.connectedComponents(candidates, labels)
            val ids = IntArray(region.size)
            labels.get(0, 0, ids)
            val contained = BooleanArray(count) { true }
            contained[0] = false
            for (i in ids.indices) if (region[i] == 0.toByte()) contained[ids[i]] = false
            for (i in ids.indices) if (contained[ids[i]]) selected[i] = 0xff.toByte()
        } finally {
            candidates.release()
            labels.release()
        }
    }
}
