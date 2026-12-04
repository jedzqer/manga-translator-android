package com.manga.translate.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.manga.translate.di.appContainer
import com.manga.translate.platform.PipelineBitmapDecoder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Source-image coordinates are normalized to the whole page, including for webtoon segments. */
internal class TypesetOverlays(private val context: Context) {
    class Patch(val bitmap: Bitmap, private val bounds: RectF, val ink: TypesetInk) {
        fun draw(canvas: Canvas, page: RectF) {
            val dst = RectF(page.left + bounds.left * page.width(), page.top + bounds.top * page.height(),
                page.left + bounds.right * page.width(), page.top + bounds.bottom * page.height())
            canvas.drawBitmap(bitmap, null, dst, paint)
        }

        private companion object { val paint = Paint(Paint.FILTER_BITMAP_FLAG) }
    }

    private val directory = File(context.cacheDir, "typeset_v6")
    private val preparation = Mutex()
    private var model: ComicTextMask? = null

    suspend fun patch(file: File, bounds: RectF): Patch? = withContext(Dispatchers.IO) {
        val clipped = RectF(bounds)
        if (!clipped.intersect(0f, 0f, 1f, 1f)) return@withContext null
        preparation.withLock { load(file, clipped) }
    }

    private suspend fun load(file: File, bounds: RectF): Patch {
        val size = requireNotNull(PipelineBitmapDecoder.readImageSize(file))
        val pixels = RectF(floor(bounds.left * size.width), floor(bounds.top * size.height),
            ceil(bounds.right * size.width), ceil(bounds.bottom * size.height))
        // Tight free-text boxes often end on a stroke. Read a rim of intact artwork for inpainting.
        val margin = (minOf(pixels.width(), pixels.height()) * 0.2f).roundToInt().coerceIn(8, 48).toFloat()
        val contextPixels = RectF(pixels).apply {
            inset(-margin, -margin)
            intersect(0f, 0f, size.width.toFloat(), size.height.toFloat())
        }
        val destination = region(contextPixels, size.width, size.height)
        val identity = listOf(file.absolutePath, file.length(), file.lastModified(),
            pixels.left, pixels.top, pixels.right, pixels.bottom).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        val name = android.util.Base64.encodeToString(digest,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        val cached = File(directory, "$name.patch")
        if (cached.isFile && cached.length() > 8) {
            DataInputStream(cached.inputStream().buffered()).use { input ->
                val ink = TypesetInk(input.readInt(), input.readInt())
                BitmapFactory.decodeStream(input)?.let { return Patch(it, destination, ink) }
            }
        }
        val crop = requireNotNull(PipelineBitmapDecoder.openCropSource(file)).use { source ->
            requireNotNull(source.decodeRegion(contextPixels, maxEdge = 1024))
        }
        val patch = try {
            fun x(value: Float) = (value - contextPixels.left) * crop.width / contextPixels.width()
            fun y(value: Float) = (value - contextPixels.top) * crop.height / contextPixels.height()
            val target = Rect(floor(x(pixels.left)).toInt(), floor(y(pixels.top)).toInt(),
                ceil(x(pixels.right)).toInt(), ceil(y(pixels.bottom)).toInt()).apply {
                intersect(0, 0, crop.width, crop.height)
            }
            val bitmap = context.appContainer.localModelMemoryManager.acquire("Typesetting").use { repair(crop, target) }
            val ink = typesetInk(crop, bitmap)
            Patch(bitmap, destination, ink)
        } finally {
            crop.recycle()
        }
        directory.mkdirs()
        val temp = File.createTempFile(name, ".tmp", directory)
        try {
            DataOutputStream(temp.outputStream().buffered()).use { output ->
                output.writeInt(patch.ink.fill)
                output.writeInt(patch.ink.outline)
                check(patch.bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
            check(temp.renameTo(cached))
        } finally {
            temp.delete()
        }
        return patch
    }

    @Synchronized
    private fun repair(crop: Bitmap, target: Rect): Bitmap {
        val session = model ?: ComicTextMask(context).also { model = it }
        return session.repair(crop, target)
    }

    @Synchronized
    fun releaseModel() {
        model?.close()
        model = null
    }

    companion object {
        fun region(rect: RectF, width: Int, height: Int, dx: Float = 0f, dy: Float = 0f) =
            RectF((rect.left + dx) / width, (rect.top + dy) / height,
                (rect.right + dx) / width, (rect.bottom + dy) / height)
    }
}
