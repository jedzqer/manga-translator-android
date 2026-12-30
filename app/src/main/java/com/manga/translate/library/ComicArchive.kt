package com.manga.translate.library

import com.manga.translate.R
import com.manga.translate.platform.ImportFileException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry

/** Sequential reader for solid archives. Never extract links or pass paths to native disk writers. */
internal object ComicArchive {
    val extensions = setOf("7z", "cb7", "rar", "cbr")
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024

    suspend fun read(
        file: File,
        maxEntries: Int,
        maxRatio: Long,
        consume: suspend (String, Long, Long, InputStream) -> Unit
    ) {
        require(file.length() in 1..MAX_BYTES)
        rejectVolumes(file)
        val handle = Archive.readNew()
        try {
            Archive.readSupportFormat7zip(handle)
            Archive.readSupportFormatRar(handle)
            Archive.readSupportFormatRar5(handle)
            Archive.readOpenFileName(handle, file.absolutePath.toByteArray(), 65536L)
            var total = 0L
            var count = 0
            val buffer = ByteBuffer.allocateDirect(65536)
            val discard = ByteArray(65536)
            val context = currentCoroutineContext()
            while (true) {
                context.ensureActive()
                val entry = Archive.readNextHeader(handle)
                if (entry == 0L) break
                if (++count > maxEntries) throw ImportFileException(R.string.cbz_import_too_many_entries)
                require(!ArchiveEntry.isEncrypted(entry))
                val path = requireNotNull(ArchiveEntry.pathnameUtf8(entry)).replace('\\', '/')
                require(!path.startsWith('/') && ':' !in path && ".." !in path.split('/'))
                val size = ArchiveEntry.size(entry)
                if (ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFDIR) {
                    require(size == 0L)
                    continue
                }
                require(ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFREG && !ArchiveEntry.hardlinkIsSet(entry))
                if (size !in 0..minOf(MAX_BYTES - total, 512L * 1024 * 1024)) {
                    throw ImportFileException(R.string.cbz_import_entry_too_large)
                }
                total += size
                require(total <= file.length() * maxRatio)
                var remaining = size
                val stream = object : InputStream() {
                    override fun read(): Int {
                        val one = ByteArray(1)
                        return if (read(one) < 0) -1 else one[0].toInt() and 255
                    }

                    override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                        context.ensureActive()
                        if (len == 0) return 0
                        buffer.clear()
                        buffer.limit(minOf(len, buffer.capacity()))
                        Archive.readData(handle, buffer)
                        val n = buffer.position()
                        require(n <= remaining && (n > 0 || remaining == 0L))
                        if (n == 0) return -1
                        remaining -= n
                        buffer.flip()
                        buffer.get(bytes, off, n)
                        return n
                    }
                }
                consume(path, size, total, stream)
                while (stream.read(discard) >= 0) context.ensureActive()
            }
        } finally {
            Archive.free(handle)
        }
    }

    // libarchive can otherwise return complete members from only the first volume.
    private fun rejectVolumes(file: File) {
        file.inputStream().buffered().use { input ->
            if (List(6) { input.read() } != listOf(82, 97, 114, 33, 26, 7)) return
            when (input.read()) {
                0 -> {
                    require(input.skip(2) == 2L && input.read() == 0x73)
                    require(input.read() and 1 == 0)
                }
                1 -> {
                    require(input.read() == 0 && input.skip(4) == 4L)
                    fun number(): Long {
                        var n = 0L
                        for (shift in 0..56 step 7) {
                            val b = input.read()
                            require(b >= 0)
                            n = n or ((b and 127).toLong() shl shift)
                            if (b < 128) return n
                        }
                        error("Invalid RAR header")
                    }
                    number() // Header size
                    require(number() == 1L) // Archive header, never encrypted headers
                    val flags = number()
                    if (flags and 1L != 0L) number() // Extra area size
                    if (flags and 2L != 0L) number() // Data area size
                    require(number() and 1L == 0L)
                }
                else -> error("Unknown RAR signature")
            }
        }
    }
}
