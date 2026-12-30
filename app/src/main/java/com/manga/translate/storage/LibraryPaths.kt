package com.manga.translate.storage

import android.content.Context
import java.io.File

/** Stable across package names and storage volumes. Only library-relative keys are portable. */
internal class LibraryPaths(context: Context) {
    val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "manga_library")
    private val prefix = root.absolutePath + File.separator

    fun key(folder: File): String = folder.absolutePath.removePrefix(prefix).replace(File.separatorChar, '/')

    fun resolve(key: String): File = if (File(key).isAbsolute) File(key) else File(root, key)

    companion object {
        fun isRelativePath(path: String): Boolean = path.isNotBlank() && '\\' !in path &&
            !File(path).isAbsolute && !(path.length >= 3 && path[0].isLetter() && path.startsWith(":/", 1)) && path.none { it < ' ' } &&
            path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}
