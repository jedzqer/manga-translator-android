package com.manga.translate.library

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.edit
import androidx.documentfile.provider.DocumentFile
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.model.FolderReadingMode
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.platform.AppLogger
import com.manga.translate.storage.FolderKeys
import com.manga.translate.storage.LibraryPaths
import com.manga.translate.storage.putValue
import java.io.File

internal class LibraryPreferencesGateway(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val repository: LibraryRepository
) {
    private val paths = LibraryPaths(context)

    fun isTypesettingEnabled(folder: File) = prefs.getBoolean(FolderKeys.TYPESET + paths.key(folder), false)

    private val rebuildListeners = mutableSetOf<(File) -> Unit>()

    /** Called on the main thread after publishing new patches, even if already enabled. */
    fun publishTypesetting(folder: File) {
        if (isTypesettingEnabled(folder)) rebuildListeners.toList().forEach { it(folder) }
        else setTypesettingEnabled(folder, true)
    }

    fun observeTypesettingChanges(onChange: (File) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith(FolderKeys.TYPESET)) {
                onChange(paths.resolve(key.removePrefix(FolderKeys.TYPESET)))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        rebuildListeners.add(onChange)
        return {
            rebuildListeners.remove(onChange)
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    fun setTypesettingEnabled(folder: File, enabled: Boolean) {
        prefs.edit { putBoolean(FolderKeys.TYPESET + paths.key(folder), enabled) }
    }

    /** Null follows the global setting; an empty string is an explicit local style. */
    fun getTranslationStyle(folder: File): String? =
        prefs.getString(FolderKeys.STYLE + settingsPath(folder), null)

    fun setTranslationStyle(folder: File, style: String?) {
        prefs.edit {
            val key = FolderKeys.STYLE + settingsPath(folder)
            if (style == null) remove(key) else putString(key, style.trim())
        }
    }

    fun resolveTranslationStyle(folder: File, globalStyle: String): String =
        getTranslationStyle(folder) ?: globalStyle

    fun isFullTranslateEnabled(folder: File): Boolean {
        return prefs.getBoolean(
            FolderKeys.FULL_TRANSLATE + settingsPath(folder),
            true
        )
    }

    fun isGlossaryProcessingEnabled(folder: File): Boolean {
        return prefs.getBoolean(
            FolderKeys.GLOSSARY + settingsPath(folder),
            true
        )
    }

    fun setFullTranslateEnabled(folder: File, enabled: Boolean) {
        prefs.edit {
            putBoolean(FolderKeys.FULL_TRANSLATE + settingsPath(folder), enabled)
        }
    }

    fun setGlossaryProcessingEnabled(folder: File, enabled: Boolean) {
        prefs.edit {
            putBoolean(FolderKeys.GLOSSARY + settingsPath(folder), enabled)
        }
    }

    fun getTranslationLanguage(folder: File): TranslationLanguage {
        val value = prefs.getString(FolderKeys.LANGUAGE + settingsPath(folder), null)
        return TranslationLanguage.fromPref(value)
    }

    fun getExportThreads(default: Int = 2): Int =
        prefs.getInt("export_threads", default)

    fun getExportFormat(): ExportFormat {
        val saved = prefs.getString("export_format", null)
        return ExportFormat.entries.firstOrNull { it.name == saved } ?: ExportFormat.IMAGE_DIR
    }

    fun setExportPreferences(threads: Int, format: ExportFormat) {
        prefs.edit {
            putInt("export_threads", threads)
            putString("export_format", format.name)
        }
    }

    fun isVlDirectTranslateEnabled(folder: File): Boolean {
        return prefs.getBoolean(
            FolderKeys.VL + settingsPath(folder),
            false
        )
    }

    fun getBubbleLayoutMode(folder: File): BubbleLayoutMode {
        val key = FolderKeys.LAYOUT + settingsPath(folder)
        return BubbleLayoutMode.fromPreference(context, prefs.getString(key, null))
    }

    fun setBubbleLayoutMode(folder: File, mode: BubbleLayoutMode) {
        if (!BubbleLayoutMode.allowsDirectionPreference(context)) return
        prefs.edit { putString(FolderKeys.LAYOUT + settingsPath(folder), mode.name) }
    }

    fun getReadingMode(folder: File): FolderReadingMode {
        val value = prefs.getString(
            FolderKeys.READING_MODE + settingsPath(folder),
            null
        )
        return FolderReadingMode.fromPref(value)
    }

    fun hasStoredReadingMode(folder: File): Boolean {
        return prefs.contains(FolderKeys.READING_MODE + settingsPath(folder))
    }

    fun setTranslationLanguage(folder: File, language: TranslationLanguage) {
        prefs.edit {
            putString(FolderKeys.LANGUAGE + settingsPath(folder), language.prefValue)
        }
    }

    fun setVlDirectTranslateEnabled(folder: File, enabled: Boolean) {
        prefs.edit {
            putBoolean(FolderKeys.VL + settingsPath(folder), enabled)
        }
    }

    fun isVlFullVisualEnabled(folder: File): Boolean = prefs.getBoolean(
        FolderKeys.FULL_VISUAL + settingsPath(folder),
        false
    )

    fun setVlFullVisualEnabled(folder: File, enabled: Boolean) {
        prefs.edit { putBoolean(FolderKeys.FULL_VISUAL + settingsPath(folder), enabled) }
    }

    fun isOnlyTranslateBubblesEnabled(folder: File): Boolean {
        return prefs.getBoolean(
            FolderKeys.BUBBLES_ONLY + settingsPath(folder),
            false
        )
    }

    fun setOnlyTranslateBubblesEnabled(folder: File, enabled: Boolean) {
        prefs.edit {
            putBoolean(FolderKeys.BUBBLES_ONLY + settingsPath(folder), enabled)
        }
    }

    fun setReadingMode(folder: File, mode: FolderReadingMode) {
        prefs.edit {
            putString(FolderKeys.READING_MODE + settingsPath(folder), mode.prefValue)
        }
    }

    fun getFolderTags(folder: File): Set<String> {
        return prefs.getStringSet(FolderKeys.TAGS + paths.key(folder), emptySet())
            ?.toSet()
            .orEmpty()
    }

    fun setFolderTags(folder: File, tags: Set<String>) {
        prefs.edit {
            val key = FolderKeys.TAGS + paths.key(folder)
            if (tags.isEmpty()) {
                remove(key)
            } else {
                putStringSet(key, tags.toSet())
            }
        }
    }

    fun autoDetectAndSetReadingMode(folder: File, importedImages: List<File>): FolderReadingMode? {
        if (importedImages.isEmpty()) return null
        if (hasStoredReadingMode(folder)) return null
        val detectedMode = detectReadingMode(importedImages)
        setReadingMode(folder, detectedMode)
        AppLogger.log(
            "Library",
            "Auto-detected reading mode for ${settingsFolder(folder).name}: ${detectedMode.prefValue}"
        )
        return detectedMode
    }

    fun migrateFolderSettings(from: File, to: File) = updateTree(from, to)

    fun clearFolderTreeSettings(folder: File) = updateTree(folder, null)

    fun clearFolderSettings(folder: File) = clearFolderTreeSettings(folder)

    // Match the actual subtree, never its settings owner. Moving a book into a collection
    // must not overwrite the collection's style or other shared preferences.
    private fun updateTree(from: File, to: File?) {
        val source = paths.key(from)
        val target = to?.let(paths::key)
        if (source == target) return
        prefs.edit {
            for ((key, value) in prefs.all) {
                if (!key.startsWith(FolderKeys.PREFIX)) continue
                val path = key.substringAfter('/')
                if (path != source && !path.startsWith("$source/")) continue
                if (target != null) {
                    val field = key.substringBefore('/')
                    putValue("$field/$target" + path.removePrefix(source), value)
                }
                remove(key)
            }
        }
    }

    fun getLibrarySortField(): LibrarySortField {
        return LibrarySortField.fromPref(prefs.getString(librarySortFieldKey, null))
    }

    fun setLibrarySortField(field: LibrarySortField) {
        prefs.edit { putString(librarySortFieldKey, field.prefValue) }
    }

    fun isLibrarySortAscending(): Boolean {
        return prefs.getBoolean(librarySortAscendingKey, false)
    }

    fun setLibrarySortAscending(ascending: Boolean) {
        prefs.edit { putBoolean(librarySortAscendingKey, ascending) }
    }

    fun getImportTreeUri(): Uri? {
        return prefs.getString(importTreeKey, null)?.let(Uri::parse)
    }

    fun setImportTreeUri(uri: Uri) {
        prefs.edit { putString(importTreeKey, uri.toString()) }
    }

    fun getExportTreeUri(): Uri? {
        return prefs.getString(exportTreeKey, null)?.let(Uri::parse)
    }

    fun setExportTreeUri(uri: Uri) {
        prefs.edit { putString(exportTreeKey, uri.toString()) }
    }

    fun hasImportPermission(uri: Uri): Boolean {
        val persisted = context
            .contentResolver
            .persistedUriPermissions
            .any { it.uri == uri && it.isReadPermission }
        val root = DocumentFile.fromTreeUri(context, uri)
        return persisted && root?.canRead() == true
    }

    fun hasExportPermission(uri: Uri): Boolean {
        val persisted = context
            .contentResolver
            .persistedUriPermissions
            .any { it.uri == uri && it.isReadPermission && it.isWritePermission }
        val root = DocumentFile.fromTreeUri(context, uri)
        return persisted && root?.canWrite() == true
    }

    fun buildImportInitialUri(): Uri? {
        return getImportTreeUri()?.takeIf(::hasImportPermission)
    }

    fun buildExportInitialUri(): Uri? {
        getExportTreeUri()?.takeIf(::hasExportPermission)?.let { return it }
        val authority = ExportInitialUriPolicy.EXTERNAL_STORAGE_AUTHORITY
        val docId = ExportInitialUriPolicy.selectDocId { candidate ->
            val uri = ExportInitialUriPolicy.buildTreeUri(authority, candidate)
            uri != null && exportDirectoryExists(uri)
        }
        val initialUri = docId?.let { ExportInitialUriPolicy.buildTreeUri(authority, it) }
        AppLogger.log("Library", "Export picker initial uri=${initialUri ?: "none"}")
        return initialUri
    }

    private fun exportDirectoryExists(treeUri: Uri): Boolean {
        return try {
            DocumentFile.fromTreeUri(context, treeUri)?.exists() == true
        } catch (e: Exception) {
            AppLogger.log("Library", "Probe export directory failed: $treeUri", e)
            false
        }
    }

    private fun settingsFolder(folder: File): File = repository.resolveSettingsFolder(folder)

    private fun settingsPath(folder: File) = paths.key(settingsFolder(folder))

    private fun detectReadingMode(images: List<File>): FolderReadingMode {
        val sampledImages = images.asSequence()
            .filter { it.exists() && it.isFile }
            .take(READING_MODE_SAMPLE_COUNT)
            .toList()
        if (sampledImages.isEmpty()) return FolderReadingMode.STANDARD

        val webtoonLikeCount = sampledImages.count(::isWebtoonLikeImage)
        val requiredMatches = if (sampledImages.size == 1) 1 else (sampledImages.size + 1) / 2
        return if (webtoonLikeCount >= requiredMatches) {
            FolderReadingMode.WEBTOON_SCROLL
        } else {
            FolderReadingMode.STANDARD
        }
    }

    private fun isWebtoonLikeImage(imageFile: File): Boolean {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return false
        return height > width && height.toFloat() / width.toFloat() >= WEBTOON_ASPECT_RATIO_THRESHOLD
    }

    private companion object {
        private const val importTreeKey = "ehviewer_tree_uri"
        private const val exportTreeKey = "export_tree_uri"
        private const val librarySortFieldKey = "library_sort_field"
        private const val librarySortAscendingKey = "library_sort_ascending"
        private const val READING_MODE_SAMPLE_COUNT = 6
        private const val WEBTOON_ASPECT_RATIO_THRESHOLD = 2.4f
    }
}

enum class LibrarySortField(val prefValue: String) {
    NAME("name"),
    TIME("time");

    companion object {
        fun fromPref(value: String?): LibrarySortField {
            return entries.firstOrNull { it.prefValue == value } ?: TIME
        }
    }
}
