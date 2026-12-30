package com.manga.translate.library

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.IntentCompat
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object SharedImages {
    const val MAX_COUNT = 100
    const val MAX_IMAGE = 64L * 1024 * 1024
    const val MAX_BATCH = 512L * 1024 * 1024
    const val RESULT = "sharedImagesImported"

    fun collect(intent: Intent): List<Uri> {
        require(intent.type?.startsWith("image/") == true)
        val streams = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> error("Unsupported action")
        }
        require(streams.size <= MAX_COUNT)
        val uris = streams.toMutableSet()
        intent.clipData?.let { clip ->
            require(clip.itemCount <= MAX_COUNT)
            repeat(clip.itemCount) { clip.getItemAt(it).uri?.let(uris::add) }
        }
        require(uris.size in 1..MAX_COUNT && uris.all { it.scheme == "content" && !it.authority.isNullOrBlank() })
        return uris.toList()
    }

    fun extension(file: File): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 150_000_000)
        val ext = when (bounds.outMimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> error("Unsupported image")
        }
        val options = BitmapFactory.Options()
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 512) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        requireNotNull(BitmapFactory.decodeFile(file.path, options)).recycle()
        return ext
    }

    suspend fun fingerprint(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val bytes = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = stream.read(bytes)
                if (n < 0) break
                digest.update(bytes, 0, n)
            }
        }
        return digest.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    }
}
