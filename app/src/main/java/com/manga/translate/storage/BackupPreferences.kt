package com.manga.translate.storage

import android.content.SharedPreferences
import com.manga.translate.settings.BackupSettings
import com.manga.translate.settings.SettingsStore
import com.manga.translate.settings.commitOrRestore

internal object BackupPreferences {
    const val LIBRARY = "library_prefs"
    val names = listOf(SettingsStore.PREFS_NAME, LIBRARY, ReadingProgressStore.PREFS_NAME)

    fun upgrade(name: String, data: Map<String, Any?>): Map<String, Any?> = when (name) {
        SettingsStore.PREFS_NAME -> BackupSettings.upgrade(data)
        LIBRARY -> BackupLibraryPreferences.library(data)
        ReadingProgressStore.PREFS_NAME -> BackupLibraryPreferences.progress(data)
        else -> error("Unknown preference file")
    }

    fun portable(data: Map<String, *>): Map<String, *> = data - "__data_schema" - "__credential_schema"

    fun SharedPreferences.replace(values: Map<String, Any?>) {
        val editor = edit().clear()
        for ((key, value) in portable(values)) editor.putValue(key, value)
        commitOrRestore(editor)
    }
}

internal fun SharedPreferences.Editor.putValue(key: String, value: Any?) {
    when (value) {
        is String -> putString(key, value)
        is Boolean -> putBoolean(key, value)
        is Int -> putInt(key, value)
        is Long -> putLong(key, value)
        is Float -> putFloat(key, value)
        is Set<*> -> putStringSet(key, value.map { it as String }.toSet())
        else -> error("Unsupported preference value")
    }
}
