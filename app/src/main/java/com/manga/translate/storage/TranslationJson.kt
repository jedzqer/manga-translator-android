package com.manga.translate.storage

import android.graphics.RectF
import com.manga.translate.library.LibraryRepository
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.BubbleTranslationState
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import com.manga.translate.model.deriveStatus
import com.manga.translate.platform.ImageFileSupport
import java.io.File
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal data class StoredPage(val result: TranslationResult, val updatedAt: Long, val readable: Boolean = true)

/** JSON is used only for backup import and export. */
internal object TranslationJson {
    fun readLegacy(file: File): JSONObject = try {
        JSONObject(file.readText())
    } catch (_: JSONException) {
        JSONObject()
    }

    fun legacy(file: File, imageName: String, root: JSONObject = readLegacy(file)): StoredPage {
        val items = root.optJSONArray("bubbles")
        val bubbles = buildList {
            if (items != null) for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                add(legacyBubble(item, index))
            }
        }
        val readable = items != null && items.length() == bubbles.size
        val meta = root.optJSONObject("metadata") ?: JSONObject()
        val metadata = TranslationMetadata(
            sourceLastModified = meta.optLong("sourceLastModified"),
            sourceFileSize = meta.optLong("sourceFileSize"),
            mode = meta.optString("mode"),
            language = meta.optString("language"),
            promptAsset = meta.optString("promptAsset"),
            apiFormat = meta.optString("apiFormat"),
            ocrCacheMode = meta.optString("ocrCacheMode"),
            version = meta.optInt("version", TranslationMetadata.CURRENT_VERSION),
            status = PageTranslationStatus.fromJson(meta.optString("status")),
            styleFingerprint = meta.optString("styleFingerprint").ifBlank { null }
        )
        val result = TranslationResult(
            root.optString("image", imageName), root.optInt("width"), root.optInt("height"), bubbles, metadata
        )
        val page = if (readable && metadata.status == PageTranslationStatus.UNKNOWN) {
            result.copy(metadata = metadata.copy(status = result.deriveStatus()))
        } else result
        return StoredPage(page, file.lastModified(), readable)
    }

    private fun legacyBubble(item: JSONObject, index: Int): BubbleTranslation {
        fun coordinate(key: String) = item.optDouble(key, 0.0).toFloat().takeIf { it.isFinite() } ?: 0f
        val text = item.optString("text")
        val translated = item.optString("translatedText", text)
        val state = when {
            item.has("translationState") -> BubbleTranslationState.fromJson(item.optString("translationState"))
            translated.isNotBlank() -> BubbleTranslationState.TRANSLATED
            else -> BubbleTranslationState.PENDING
        }
        val contour = item.optJSONArray("maskContour")?.takeIf { it.length() >= 6 }?.let { points ->
            FloatArray(points.length()) { points.optDouble(it).toFloat() }.takeIf { it.all(Float::isFinite) }
        }
        return BubbleTranslation(
            id = item.optInt("id", index),
            rect = RectF(coordinate("left"), coordinate("top"), coordinate("right"), coordinate("bottom")),
            originalText = item.optString("originalText"),
            translatedText = translated,
            translationState = state,
            source = BubbleSource.fromJson(item.optString("source")),
            maskContour = contour,
            ownerImageName = item.optString("ownerImageName").ifBlank { null }
        )
    }

    fun encode(folder: String, name: String, page: StoredPage): String {
        val result = page.result
        val meta = result.metadata
        val metadata = JSONObject()
            .put("sourceLastModified", meta.sourceLastModified).put("sourceFileSize", meta.sourceFileSize)
            .put("mode", meta.mode).put("language", meta.language).put("promptAsset", meta.promptAsset)
            .put("apiFormat", meta.apiFormat).put("ocrCacheMode", meta.ocrCacheMode)
            .put("version", meta.version).put("status", meta.status.jsonValue)
            .put("styleFingerprint", meta.styleFingerprint)
        val bubbles = JSONArray()
        for (bubble in result.bubbles) {
            val rect = bubble.rect
            val item = JSONObject().put("id", bubble.id)
                .put("left", rect.left.toDouble()).put("top", rect.top.toDouble())
                .put("right", rect.right.toDouble()).put("bottom", rect.bottom.toDouble())
                .put("originalText", bubble.originalText).put("translatedText", bubble.translatedText)
                .put("translationState", bubble.translationState.jsonValue).put("source", bubble.source.jsonValue)
                .put("ownerImageName", bubble.ownerImageName)
            bubble.maskContour?.let { points ->
                val contour = JSONArray()
                points.forEach { contour.put(it.toDouble()) }
                item.put("maskContour", contour)
            }
            bubbles.put(item)
        }
        return JSONObject().put("folder", folder).put("name", name)
            .put("updatedAt", page.updatedAt).put("readable", page.readable)
            .put("image", result.imageName).put("width", result.width).put("height", result.height)
            .put("metadata", metadata).put("bubbles", bubbles).toString()
    }

    fun decode(line: String): Triple<String, String, StoredPage> {
        val input = JSONTokener(line)
        val root = JSONObject(input)
        require(input.nextClean() == '\u0000')
        val folder = root.string("folder")
        val name = root.string("name")
        require(LibraryPaths.isRelativePath(folder))
        require(LibraryRepository.sanitizeImportedImageFileName(name) != null &&
            ImageFileSupport.isSupportedSourceImageFileName(name))
        val meta = root.getJSONObject("metadata")
        val metadata = TranslationMetadata(
            sourceLastModified = meta.long("sourceLastModified"),
            sourceFileSize = meta.long("sourceFileSize"),
            mode = meta.string("mode"), language = meta.string("language"),
            promptAsset = meta.string("promptAsset"), apiFormat = meta.string("apiFormat"),
            ocrCacheMode = meta.string("ocrCacheMode"), version = meta.int("version"),
            status = PageTranslationStatus.entries.first { it.jsonValue == meta.string("status") },
            styleFingerprint = meta.optionalString("styleFingerprint")
        )
        val items = root.getJSONArray("bubbles")
        val result = TranslationResult(
            imageName = root.string("image"), width = root.int("width"), height = root.int("height"),
            bubbles = List(items.length()) { decodeBubble(items.getJSONObject(it)) }, metadata = metadata
        )
        val page = StoredPage(result, root.long("updatedAt"), requireNotNull(root.get("readable") as? Boolean))
        return Triple(folder, name, page)
    }

    private fun decodeBubble(item: JSONObject): BubbleTranslation {
        val state = item.string("translationState")
        val source = item.string("source")
        val contour = if (!item.has("maskContour")) null else {
            val points = item.getJSONArray("maskContour")
            FloatArray(points.length()) { coordinate(points.get(it)) }
        }
        return BubbleTranslation(
            id = item.int("id"),
            rect = RectF(coordinate(item.get("left")), coordinate(item.get("top")),
                coordinate(item.get("right")), coordinate(item.get("bottom"))),
            originalText = item.string("originalText"), translatedText = item.string("translatedText"),
            translationState = BubbleTranslationState.entries.first { it.jsonValue == state },
            source = BubbleSource.entries.first { it.jsonValue == source },
            maskContour = contour, ownerImageName = item.optionalString("ownerImageName")
        )
    }

    // JSONObject's getString/getInt silently coerce damaged values, including fractional IDs.
    private fun JSONObject.string(key: String) = requireNotNull(get(key) as? String)
    private fun JSONObject.optionalString(key: String) = if (has(key)) string(key) else null
    private fun JSONObject.int(key: String) = requireNotNull(get(key) as? Int)
    private fun JSONObject.long(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw IllegalArgumentException("Expected integer for $key")
    }
    private fun coordinate(value: Any): Float {
        require(value is Number)
        return value.toFloat().also { require(it.isFinite()) }
    }
}
