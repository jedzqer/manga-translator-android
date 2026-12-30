package com.manga.translate.storage

import com.manga.translate.platform.AppLogger
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

class GlossaryStore {
    // A Windows JVM cannot atomically replace a file while a FileInputStream has it open.
    // Use the same per-file monitor for the full read and read-modify-write operations.
    private val fileLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(file: File) = fileLocks.computeIfAbsent(file.canonicalPath) { Any() }

    fun load(folder: File, targetKey: String = DEFAULT_TARGET_KEY): MutableMap<String, String> {
        return try {
            val file = glossaryFileFor(folder, targetKey)
            synchronized(lockFor(file)) { readGlossary(file) }
        } catch (e: Exception) {
            AppLogger.log("GlossaryStore", "Failed to load glossary for ${folder.name}", e)
            mutableMapOf()
        }
    }

    private fun readGlossary(file: File): MutableMap<String, String> {
        val glossary = mutableMapOf<String, String>()
        if (!file.exists()) return glossary
        val json = JSONObject(file.readText())
        for (key in json.keys()) {
            val value = json.optString(key).trim()
            if (key.isNotBlank() && value.isNotBlank()) glossary[key] = value
        }
        return glossary
    }

    fun save(folder: File, glossary: Map<String, String>, targetKey: String = DEFAULT_TARGET_KEY) {
        val file = glossaryFileFor(folder, targetKey)
        synchronized(lockFor(file)) { writeGlossary(file, glossary) }
    }

    /** Returns the committed glossary, keeping existing translations for conflicting terms. */
    fun mergeAdditions(
        folder: File,
        additions: Map<String, String>,
        targetKey: String = DEFAULT_TARGET_KEY
    ): Map<String, String> {
        val file = glossaryFileFor(folder, targetKey)
        return synchronized(lockFor(file)) {
            val latest = readGlossary(file)
            val newEntries = additions.filter { (key, value) ->
                key.isNotBlank() && value.isNotBlank() && key !in latest
            }.mapValues { (_, value) -> value.trim() }
            if (newEntries.isNotEmpty()) {
                latest.putAll(newEntries)
                writeGlossary(file, latest)
            }
            latest
        }
    }

    private fun writeGlossary(file: File, glossary: Map<String, String>) {
        val json = JSONObject()
        for ((key, value) in glossary) {
            json.put(key, value)
        }
        writeFileAtomically(file, json.toString())
    }

    fun glossaryFileFor(folder: File, targetKey: String = DEFAULT_TARGET_KEY): File {
        val normalizedTarget = targetKey.trim().lowercase()
        val fileName = when (normalizedTarget) {
            "", DEFAULT_TARGET_KEY -> "glossary.json"
            else -> "glossary_${normalizedTarget}.json"
        }
        return File(folder, fileName)
    }

    companion object {
        private const val DEFAULT_TARGET_KEY = "zh_hans"
    }
}
