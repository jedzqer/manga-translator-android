package com.manga.translate.storage

import androidx.core.database.sqlite.transaction
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Stream one page at a time. A live SQLite file can have uncheckpointed writes in its WAL. */
internal object TranslationBackup {
    const val ENTRY = "translations.jsonl"

    fun export(store: TranslationStore, zip: ZipOutputStream, checkCancelled: () -> Unit) {
        val db = store.database
        zip.putNextEntry(ZipEntry(ENTRY))
        db.rawQuery("SELECT folder,name FROM pages ORDER BY folder,name", null).use { rows ->
            while (rows.moveToNext()) {
                checkCancelled()
                val folder = rows.getString(0)
                if (!LibraryPaths.isRelativePath(folder)) continue
                val name = rows.getString(1)
                val page = checkNotNull(db.readPage(folder, name)) { "Library changed during backup" }
                zip.write(TranslationJson.encode(folder, name, page).toByteArray())
                zip.write('\n'.code)
            }
        }
        zip.closeEntry()
    }

    /** Validate the complete stream before copying any files, without retaining bubble data in memory. */
    fun validate(stream: File, checkCancelled: () -> Unit) {
        val keys = HashSet<Pair<String, String>>()
        stream.forEachLine { line ->
            checkCancelled()
            val (folder, name) = TranslationJson.decode(line)
            require(keys.add(folder to name)) { "Duplicate translation" }
        }
    }

    /** Convert in staging so the copy includes relocated OCR files and restore has one input format. */
    fun convertLegacy(library: File, mtimes: Map<String, Long>, stream: File, checkCancelled: () -> Unit) {
        stream.bufferedWriter().use { output ->
            val tree = library.walkTopDown().onEnter { it.name != OcrStore.CACHE_DIR }.onFail { _, e -> throw e }
            for (dir in tree) {
                if (!dir.isDirectory || dir == library) continue
                val folder = dir.relativeTo(library).invariantSeparatorsPath
                for ((name, page) in LegacyPageFiles.legacyPages(dir)) {
                    checkCancelled()
                    val time = mtimes["$folder/${name.substringBeforeLast('.')}.json"] ?: page.updatedAt
                    output.appendLine(TranslationJson.encode(folder, name, page.copy(updatedAt = time)))
                }
            }
        }
    }

    data class Counts(val restored: Int = 0, val retained: Int = 0, val conflicts: Int = 0)

    fun restore(store: TranslationStore, stream: File, staged: File, library: File, checkCancelled: () -> Unit): Counts {
        var restored = 0
        var retained = 0
        // Compare outside the SQLite write transaction. Both legacy and v4 use this stream.
        val conflicts = hashSetOf<String>()
        stream.forEachLine { line ->
            checkCancelled()
            val (folder, name) = TranslationJson.decode(line)
            val key = "$folder/$name"
            val local = File(library, key)
            if (!store.contains(local) && !sameImage(File(staged, key), local, checkCancelled)) conflicts.add(key)
        }
        store.database.transaction(exclusive = false) {
            stream.forEachLine { line ->
                checkCancelled()
                val (folder, name, page) = TranslationJson.decode(line)
                if ("$folder/$name" !in conflicts) {
                    if (writePage(folder, name, page, replace = false)) restored++ else retained++
                }
            }
        }
        return Counts(restored, retained, conflicts.size)
    }

    private fun sameImage(source: File, local: File, checkCancelled: () -> Unit): Boolean = try {
        source.isFile && local.isFile && source.length() == local.length() && source.length() > 0 &&
            source.inputStream().use { left ->
                java.io.DataInputStream(local.inputStream()).use { right ->
                    val a = ByteArray(65536)
                    val b = ByteArray(a.size)
                    var equal = true
                    while (equal) {
                        checkCancelled()
                        val count = left.read(a)
                        if (count < 0) break
                        right.readFully(b, 0, count)
                        equal = a.contentEquals(b)
                    }
                    equal && right.read() == -1
                }
            }
    } catch (_: java.io.IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
