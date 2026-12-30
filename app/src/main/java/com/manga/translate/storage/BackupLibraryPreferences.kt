package com.manga.translate.storage

import com.manga.translate.library.ExportFormat
import com.manga.translate.rendering.TypesetOverlays

/** The first slash separates the preference field from its path in the library. */
internal object FolderKeys {
    const val PREFIX = "folder:"
    const val TYPESET = "folder:typeset_v${TypesetOverlays.CACHE_VERSION}/"
    const val FULL_TRANSLATE = "folder:full_translate/"
    const val GLOSSARY = "folder:glossary/"
    const val STYLE = "folder:translation_style/"
    const val LANGUAGE = "folder:translation_language/"
    const val VL = "folder:vl_direct/"
    const val FULL_VISUAL = "folder:vl_full_visual/"
    const val BUBBLES_ONLY = "folder:bubbles_only/"
    const val LAYOUT = "folder:layout/"
    const val READING_MODE = "folder:reading_mode/"
    const val TAGS = "folder:tags/"
    const val STATUS = "folder:status/"
    const val IMAGES = "folder:image_count/"
    const val CHAPTERS = "folder:chapter_count/"
}

internal object BackupLibraryPreferences {
    private val oldPrefixes = mapOf(
        "folder_typeset_v${TypesetOverlays.CACHE_VERSION}_" to FolderKeys.TYPESET,
        "full_translate_enabled_" to FolderKeys.FULL_TRANSLATE,
        "glossary_processing_enabled_" to FolderKeys.GLOSSARY,
        "translation_style_" to FolderKeys.STYLE,
        "translation_language_" to FolderKeys.LANGUAGE,
        "vl_direct_translate_enabled_" to FolderKeys.VL,
        "vl_full_visual_enabled_" to FolderKeys.FULL_VISUAL,
        "only_translate_bubbles_enabled_" to FolderKeys.BUBBLES_ONLY,
        "reading_layout_preference_" to FolderKeys.LAYOUT,
        "reading_mode_" to FolderKeys.READING_MODE,
        "folder_tags_" to FolderKeys.TAGS,
        "folder_status_" to FolderKeys.STATUS,
        "folder_image_count_" to FolderKeys.IMAGES,
        "folder_chapter_count_" to FolderKeys.CHAPTERS
    )

    fun library(values: Map<String, Any?>): Map<String, Any?> = values.toMutableMap().apply {
        if (remove("export_as_cbz") == true && (get("export_format") as? String).isNullOrBlank()) {
            put("export_format", ExportFormat.CBZ.name)
        }
        for ((key, value) in values) {
            val field = oldPrefixes.entries.firstOrNull { key.startsWith(it.key) }
            if (field != null) {
                val oldPath = key.removePrefix(field.key)
                if (!isAbsolute(oldPath)) continue
                val path = relative(oldPath)
                putIfAbsent(field.value + path, value)
                remove(key)
            } else if (key.startsWith("folder_typeset_") || key.startsWith("reading_horizontal_text_")) {
                // Outdated patches were invalidated, and the old horizontal toggle was retired.
                remove(key)
            }
        }
    }

    fun progress(values: Map<String, Any?>): Map<String, Any?> = values.toMutableMap().apply {
        for ((key, value) in values) {
            if (key.startsWith(ReadingProgressStore.PAGE)) continue
            putIfAbsent(ReadingProgressStore.PAGE + relative(key), value)
            remove(key)
        }
    }

    private fun isAbsolute(path: String) = path.startsWith('/') ||
        (path.length >= 3 && path[1] == ':' && (path[2] == '/' || path[2] == '\\'))

    private fun relative(path: String): String {
        // The package and storage volume can both change. A chapter may itself be named manga_library.
        if (!isAbsolute(path)) return path
        return path.replace('\\', '/').substringAfter("/manga_library/")
    }

    fun validateLibrary(values: Map<String, Any?>) {
        for ((key, value) in values) {
            val field = if (key.startsWith(FolderKeys.PREFIX)) {
                require(LibraryPaths.isRelativePath(key.substringAfter('/', "")))
                key.substringBefore('/') + "/"
            } else key
            val valid = when (field) {
                FolderKeys.TYPESET, FolderKeys.FULL_TRANSLATE, FolderKeys.GLOSSARY, FolderKeys.VL,
                FolderKeys.FULL_VISUAL, FolderKeys.BUBBLES_ONLY, "library_sort_ascending" -> value is Boolean
                FolderKeys.STYLE, FolderKeys.LANGUAGE, FolderKeys.LAYOUT, FolderKeys.READING_MODE,
                FolderKeys.STATUS, "ehviewer_tree_uri", "export_tree_uri", "library_sort_field", "export_format" -> value is String
                FolderKeys.IMAGES, FolderKeys.CHAPTERS, "export_threads" -> value is Int
                FolderKeys.TAGS -> value is Set<*> && value.all { it is String }
                else -> true
            }
            require(valid) { "Invalid library preference" }
        }
    }

    fun validateProgress(values: Map<String, Any?>) {
        for ((key, value) in values) {
            require(key.startsWith(ReadingProgressStore.PAGE) &&
                LibraryPaths.isRelativePath(key.removePrefix(ReadingProgressStore.PAGE)) &&
                value is Int && value >= 0) { "Invalid reading progress" }
        }
    }
}
