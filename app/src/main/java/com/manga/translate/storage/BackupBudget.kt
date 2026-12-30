package com.manga.translate.storage

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class BackupLimitExceeded : IOException("Backup exceeds restore limits")

internal class BackupBudget {
    companion object {
        const val MAX_ENTRIES = 100_000
        const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    }

    private var entries = 0
    private var remaining = MAX_BYTES

    fun entry() {
        if (++entries > MAX_ENTRIES) throw BackupLimitExceeded()
    }

    fun consume(bytes: Long) {
        if (bytes !in 0..remaining) throw BackupLimitExceeded()
        remaining -= bytes
    }
}

/** The dry run counts serialized metadata and file lengths without reading image contents. */
internal class LimitedBackupZip(private val destination: OutputStream?) : ZipOutputStream(
    destination ?: object : OutputStream() { override fun write(value: Int) = Unit }
) {
    private val budget = BackupBudget()

    override fun putNextEntry(entry: ZipEntry) {
        budget.entry()
        require(LibraryPaths.isRelativePath(entry.name.trimEnd('/')))
        if (destination != null) super.putNextEntry(entry)
    }

    override fun closeEntry() {
        if (destination != null) super.closeEntry()
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        budget.consume(length.toLong())
        if (destination != null) super.write(bytes, offset, length)
    }

    fun writeFile(file: File) {
        if (destination == null) budget.consume(file.length())
        else file.inputStream().use { it.copyTo(this) }
    }
}
