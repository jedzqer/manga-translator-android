package com.manga.translate.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import com.manga.translate.model.deriveStatus
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class TranslationStore(context: Context) : java.io.Closeable {
    private val paths = LibraryPaths(context)
    internal val shelf = ShelfIndex(paths) { database }
    private val helper = TranslationDatabase(context.applicationContext)
    internal val database: SQLiteDatabase get() = helper.writableDatabase
    private val updatesFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val updates: SharedFlow<String> = updatesFlow.asSharedFlow()

    internal data class Summary(val status: PageTranslationStatus, val translated: Boolean,
                                val updatedAt: Long, val readable: Boolean)

    override fun close() = helper.close()

    internal fun summaries(folder: File): Map<String, Summary> {
        val sql = "SELECT name, status, mode, updated_at, readable FROM pages WHERE folder=?"
        return database.rawQuery(sql, arrayOf(paths.key(folder))).use { rows ->
            buildMap {
                while (rows.moveToNext()) {
                    val status = PageTranslationStatus.fromJson(rows.getString(1))
                    val readable = rows.getInt(4) != 0
                    val translated = readable && (rows.getString(2) == TranslationMetadata.MODE_MANUAL ||
                        status == PageTranslationStatus.SUCCESS)
                    put(rows.getString(0), Summary(status, translated, rows.getLong(3), readable))
                }
            }
        }
    }

    internal fun contains(image: File): Boolean = database.rawQuery(
        "SELECT 1 FROM pages WHERE folder=? AND name=?", arrayOf(paths.key(image.absoluteFile.parentFile!!), image.name)
    ).use { it.moveToFirst() }

    private fun read(image: File) = database.readPage(paths.key(image.absoluteFile.parentFile!!), image.name)

    /** A partially damaged legacy page may still have useful text for the reader. */
    fun load(imageFile: File): TranslationResult? = read(imageFile)
        ?.takeIf { it.readable || it.result.bubbles.isNotEmpty() }?.result

    internal fun inspect(imageFile: File): TranslationResult? = read(imageFile)?.takeIf { it.readable }?.result

    private fun stored(image: File, result: TranslationResult): StoredPage {
        val metadata = result.metadata.withSourceFingerprint(image).let { meta ->
            meta.copy(mode = meta.mode.ifBlank { TranslationMetadata.MODE_MANUAL },
                status = if (meta.status == PageTranslationStatus.UNKNOWN) result.deriveStatus() else meta.status)
        }
        return StoredPage(result.copy(metadata = metadata), System.currentTimeMillis())
    }

    fun save(imageFile: File, result: TranslationResult) {
        check(write(imageFile, result, replace = true))
    }

    internal fun saveIfAbsent(imageFile: File, result: TranslationResult): Boolean =
        write(imageFile, result, replace = false)

    // REPLACE allocates a fresh row id even when two edits share the same timestamp.
    internal fun revisions(images: List<File>): Map<File, Long> = buildMap {
        for ((parent, pages) in images.groupBy { it.absoluteFile.parentFile!! }) {
            val selected = pages.associateBy { it.name }
            database.rawQuery("SELECT name,id FROM pages WHERE folder=?", arrayOf(paths.key(parent))).use { rows ->
                while (rows.moveToNext()) selected[rows.getString(0)]?.let { put(it, rows.getLong(1)) }
            }
        }
    }

    internal fun saveResponse(image: File, result: TranslationResult, expectedId: Long?): Boolean =
        write(image, result, replace = expectedId != null, expectedId = expectedId)

    private fun write(image: File, result: TranslationResult, replace: Boolean, expectedId: Long? = null): Boolean {
        val folder = paths.key(image.absoluteFile.parentFile!!)
        val saved = database.transaction(exclusive = false) {
            if (expectedId != null && !rawQuery("SELECT 1 FROM pages WHERE folder=? AND name=? AND id=?",
                    arrayOf(folder, image.name, expectedId.toString())).use { it.moveToFirst() }) return@transaction false
            writePage(folder, image.name, stored(image, result), replace)
        }
        if (saved) updatesFlow.tryEmit(image.absolutePath)
        return saved
    }

    /** Re-read inside the write transaction so a late response never undoes a manual edit. */
    fun mergePending(
        imageFile: File,
        additions: Map<Int, BubbleTranslation>,
        removedBubbleIds: Set<Int> = emptySet(),
        recovering: Boolean = false,
        onWritten: () -> Unit = {}
    ): TranslationResult? {
        val folder = paths.key(imageFile.absoluteFile.parentFile!!)
        var changed = false
        val result = database.transaction(exclusive = false) {
            val latest = readPage(folder, imageFile.name)?.takeIf { it.readable }?.result ?: return@transaction null
            if (additions.isEmpty() && removedBubbleIds.isEmpty()) return@transaction latest
            if (recovering && (latest.metadata.isManual() || latest.metadata.status == PageTranslationStatus.SUCCESS ||
                    latest.metadata.status == PageTranslationStatus.SKIPPED)) return@transaction latest
            val merged = latest.bubbles.mapNotNull { bubble ->
                if (!bubble.needsTranslationRetry()) return@mapNotNull bubble
                if (bubble.id in removedBubbleIds) return@mapNotNull null
                additions[bubble.id]?.let(bubble::withContentFrom) ?: bubble
            }
            val updated = latest.copy(bubbles = merged)
            val status = updated.deriveStatus()
            if (merged == latest.bubbles && status == latest.metadata.status) return@transaction latest
            val page = stored(imageFile, updated.copy(metadata = updated.metadata.copy(status = status)))
            check(writePage(folder, imageFile.name, page, replace = true))
            changed = true
            page.result
        }
        if (changed) {
            onWritten()
            updatesFlow.tryEmit(imageFile.absolutePath)
        }
        return result
    }

    internal fun missingSourceName(folder: File, images: List<File>): String? {
        val present = images.mapTo(HashSet()) { it.name }
        return summaries(folder).keys.firstOrNull { it !in present && !File(folder, it).isFile }
    }

    internal fun delete(image: File, deleteImage: Boolean = false): Boolean {
        val folder = paths.key(image.absoluteFile.parentFile!!)
        return database.transaction(exclusive = false) {
            val deleted = delete("pages", "folder=? AND name=?", arrayOf(folder, image.name)) > 0
            if (!deleteImage) return@transaction deleted
            execSQL("UPDATE shelf SET modified=0 WHERE folder=?", arrayOf(folder))
            if (!image.delete()) throw java.io.IOException("Could not delete image")
            true
        }.also { if (deleteImage) LegacyPageFiles.removeRecoveryFile(image) }
    }

    /** Match a complete directory segment, even for names containing SQL wildcard characters. */
    internal fun changeTree(from: File, to: File?, changeFiles: () -> Boolean): Boolean {
        val source = paths.key(from)
        val target = to?.let(paths::key)
        return database.transaction(exclusive = false) {
            val tree = "folder=? OR instr(folder, ? || '/')=1"
            if (target == null) delete("pages", tree, arrayOf(source, source))
            else execSQL("UPDATE pages SET folder=? || substr(folder,length(?) + 1) WHERE $tree",
                arrayOf(target, source, source, source))
            // Indexed image names follow their folder via ON UPDATE/DELETE CASCADE.
            if (target == null) delete("shelf", tree, arrayOf(source, source))
            else execSQL("UPDATE shelf SET folder=? || substr(folder,length(?) + 1) WHERE $tree",
                arrayOf(target, source, source, source))
            if (!changeFiles()) throw java.io.IOException("Library file operation failed")
            true
        }
    }
}
