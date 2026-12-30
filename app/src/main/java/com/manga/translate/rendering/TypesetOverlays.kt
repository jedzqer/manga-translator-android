package com.manga.translate.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.manga.translate.di.appContainer
import com.manga.translate.platform.StitchedBitmapCropSource
import com.manga.translate.platform.PipelineBitmapDecoder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class TypesetStrategy(val cacheKey: String) {
    SMART("smart-ink3"), FAST("fast1-ink3"), ORIGINAL("original1")
}

/** Source-image coordinates are normalized to the whole page, including for webtoon segments. */
internal class TypesetOverlays(private val context: Context) {
    class Patch(val bitmap: Bitmap?, val bounds: RectF, val ink: TypesetInk?, val keepOriginal: Boolean = false) {
        fun draw(canvas: Canvas, page: RectF) {
            bitmap ?: return
            val dst = RectF(page.left + bounds.left * page.width(), page.top + bounds.top * page.height(),
                page.left + bounds.right * page.width(), page.top + bounds.bottom * page.height())
            canvas.drawBitmap(bitmap, null, dst, paint)
        }

        private companion object { val paint = Paint(Paint.FILTER_BITMAP_FLAG) }
    }

    private val directory = File(context.cacheDir, CACHE_DIRECTORY)
    private val preparation = Mutex()
    private var model: ComicTextMask? = null

    suspend fun patch(file: File, region: TypesetRegion, rebuild: TypesetStrategy? = null): Patch? = withContext(Dispatchers.IO) {
        preparation.withLock {
            val seam = region.seam
            if (seam != null) return@withLock seamPatch(file, region, seam, rebuild)
            val size = requireNotNull(PipelineBitmapDecoder.readImageSize(file))
            load(fileIdentity(file), size.width, size.height, region, rebuild) { pixels ->
                PipelineBitmapDecoder.openCropSource(file)?.use { it.decodeRegion(pixels, 1024) }
            }
        }
    }

    private fun fileIdentity(file: File) = listOf(file.absolutePath, file.length(), file.lastModified()).joinToString("|")

    private suspend fun seamPatch(file: File, region: TypesetRegion, seam: TypesetSeam, rebuild: TypesetStrategy?): Patch? {
        val upper = if (seam.onLowerPage) seam.neighbor else file
        val lower = if (seam.onLowerPage) file else seam.neighbor
        val identity = "seam1|${fileIdentity(upper)}|${fileIdentity(lower)}"
        PipelineBitmapDecoder.openCropSource(upper)?.use { top ->
            PipelineBitmapDecoder.openCropSource(lower)?.use { bottom ->
                val strip = StitchedBitmapCropSource(top, bottom)
                val geometry = SeamTypesetGeometry(top.width, top.height, strip.height, bottom.width, bottom.height, seam.onLowerPage)
                val target = geometry.stripRegion(region)
                val patch = load(identity, strip.width, strip.height, target, rebuild) { strip.decodeRegion(it, 1024) } ?: return null
                return Patch(patch.bitmap, geometry.pageBounds(patch.bounds), patch.ink, patch.keepOriginal)
            }
        }
        return null
    }

    private fun cacheFile(identity: String, extension: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        val name = android.util.Base64.encodeToString(digest,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        return File(directory, "$name.$extension")
    }

    private suspend fun load(identity: String, width: Int, height: Int, region: TypesetRegion,
                             rebuild: TypesetStrategy?, decode: suspend (RectF) -> Bitmap?): Patch? {
        val bounds = RectF(region.bounds)
        if (!bounds.intersect(0f, 0f, 1f, 1f)) return null
        val contour = region.bubbleContour
        val pixels = RectF(floor(bounds.left * width), floor(bounds.top * height),
            ceil(bounds.right * width), ceil(bounds.bottom * height))
        // Tight free-text boxes often end on a stroke. Read a rim of intact artwork for inpainting.
        val margin = (minOf(pixels.width(), pixels.height()) * 0.2f).roundToInt().coerceIn(8, 48).toFloat()
        val contextPixels = RectF(pixels).apply {
            inset(-margin, -margin)
            intersect(0f, 0f, width.toFloat(), height.toFloat())
        }
        val destination = region(contextPixels, width, height)
        val geometry = listOf(identity, pixels.left, pixels.top, pixels.right, pixels.bottom, contour).joinToString("|")
        // One active strategy per geometry. Keep the versioned strategy key and its payload in
        // the same atomic record so readers cannot observe an incomplete switch after a failure.
        val cached = cacheFile("active1|${region.allowFastFill}|$geometry", "patch")
        if (rebuild == null) {
            readCache(cached, destination)?.let { return it }
            readCache(cacheFile("ink3|$geometry", "patch"), destination, legacy = true)?.let { return it }
        }
        val strategy = rebuild ?: TypesetStrategy.SMART
        if (strategy == TypesetStrategy.ORIGINAL) {
            writeCache(cached) { it.writeUTF(strategy.cacheKey) }
            return Patch(null, destination, null, keepOriginal = true)
        }
        val crop = requireNotNull(decode(contextPixels))
        val patch = try {
            fun x(value: Float) = (value - contextPixels.left) * crop.width / contextPixels.width()
            fun y(value: Float) = (value - contextPixels.top) * crop.height / contextPixels.height()
            val target = Rect(floor(x(pixels.left)).toInt(), floor(y(pixels.top)).toInt(),
                ceil(x(pixels.right)).toInt(), ceil(y(pixels.bottom)).toInt()).apply {
                intersect(0, 0, crop.width, crop.height)
            }
            val polygon = contour.mapIndexed { i, point ->
                if (i % 2 == 0) x(point * width) else y(point * height)
            }
            plainWhiteBubbleOverlay(crop, polygon, destination, strategy == TypesetStrategy.FAST && region.allowFastFill)
                ?: context.appContainer.localModelMemoryManager.acquire("Typesetting").use {
                    repair(crop, target, polygon, destination)
                }
        } finally {
            crop.recycle()
        } ?: return null
        try {
            writeCache(cached) { output ->
                output.writeUTF(strategy.cacheKey)
                output.writeBoolean(patch.ink != null)
                patch.ink?.let { ink ->
                    output.writeInt(ink.fill)
                    output.writeInt(ink.outline)
                }
                output.writeBoolean(patch.bitmap != null)
                patch.bitmap?.let { check(it.compress(Bitmap.CompressFormat.PNG, 100, output)) }
            }
        } catch (e: Exception) {
            patch.bitmap?.recycle()
            throw e
        }
        return patch
    }

    private fun readCache(cached: File, bounds: RectF, legacy: Boolean = false): Patch? {
        if (!cached.isFile) return null
        return try {
            DataInputStream(cached.inputStream().buffered()).use { input ->
                if (!legacy) {
                    val key = input.readUTF()
                    val strategy = TypesetStrategy.entries.find { it.cacheKey == key } ?: return null
                    if (strategy == TypesetStrategy.ORIGINAL) return Patch(null, bounds, null, keepOriginal = true)
                }
                val ink = if (input.readBoolean()) TypesetInk(input.readInt(), input.readInt()) else null
                if (input.readBoolean()) {
                    BitmapFactory.decodeStream(input)?.let { Patch(it, bounds, ink) }
                } else {
                    Patch(null, bounds, ink)
                }
            }
        } catch (_: IOException) {
            // Cache eviction or a truncated header can race a read. Rebuild from the source image.
            null
        }
    }

    private fun writeCache(cached: File, write: (DataOutputStream) -> Unit) {
        directory.mkdirs()
        val temp = File.createTempFile(cached.name, ".tmp", directory)
        try {
            DataOutputStream(temp.outputStream().buffered()).use(write)
            com.manga.translate.storage.replaceFileAtomically(temp, cached)
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    private fun repair(crop: Bitmap, target: Rect, polygon: List<Float>, bounds: RectF): Patch? {
        val session = model ?: ComicTextMask(context).also { model = it }
        return session.repair(crop, target, polygon, bounds)
    }

    @Synchronized
    fun releaseModel() {
        model?.close()
        model = null
    }

    companion object {
        const val CACHE_VERSION = 9
        const val CACHE_DIRECTORY = "typeset_v$CACHE_VERSION"

        fun clearObsoleteCaches(cacheRoot: File) {
            for (version in 1 until CACHE_VERSION) {
                val directory = File(cacheRoot, "typeset_v$version")
                if (directory.isDirectory) directory.deleteRecursively()
            }
        }

        fun region(rect: RectF, width: Int, height: Int, dx: Float = 0f, dy: Float = 0f) =
            RectF((rect.left + dx) / width, (rect.top + dy) / height,
                (rect.right + dx) / width, (rect.bottom + dy) / height)
    }
}
