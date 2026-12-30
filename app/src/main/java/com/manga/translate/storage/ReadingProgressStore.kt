package com.manga.translate.storage

import android.content.Context
import androidx.core.content.edit
import java.io.File

class ReadingProgressStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val paths = LibraryPaths(context)

    private fun key(folder: File) = PAGE + paths.key(folder)

    fun load(folder: File): Int = prefs.getInt(key(folder), 0)

    fun save(folder: File, index: Int) {
        prefs.edit { putInt(key(folder), index) }
    }

    fun remove(folder: File) {
        prefs.edit { remove(key(folder)) }
    }

    fun removeTree(folder: File) = updateTree(folder, null)

    fun migrateTree(from: File, to: File) = updateTree(from, to)

    private fun updateTree(from: File, to: File?) {
        val source = key(from)
        val target = to?.let(::key)
        if (source == target) return
        prefs.edit {
            for ((path, index) in prefs.all) {
                if (path != source && !path.startsWith("$source/")) continue
                if (target != null && index is Int) putInt(target + path.removePrefix(source), index)
                remove(path)
            }
        }
    }

    companion object {
        internal const val PREFS_NAME = "reading_progress"
        internal const val PAGE = "page/"
    }
}
