package com.manga.translate.settings

import com.manga.translate.storage.writeFileAtomically
import com.manga.translate.platform.AppLogger
import java.io.File

internal fun interface AiProviderProfilesFileWriter {
    fun write(file: File, content: String): Boolean
}

internal object AtomicAiProviderProfilesFileWriter : AiProviderProfilesFileWriter {
    override fun write(file: File, content: String): Boolean {
        return try {
            writeFileAtomically(file, content) && file.readText() == content
        } catch (e: Exception) {
            AppLogger.log("Settings", "Atomic write failed for AI provider profiles", e)
            false
        }
    }
}
