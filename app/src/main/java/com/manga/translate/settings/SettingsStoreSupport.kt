package com.manga.translate.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.manga.translate.storage.putValue
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal class SettingsStoreStorage(
    context: Context,
    val vault: CredentialVault = CredentialVault(context.applicationContext)
) {
    val appContext = context.applicationContext
    val prefs = appContext.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
    val aiProviderProfilesFile = File(appContext.filesDir, SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME)
    val settingsObserver = getObservationHub(prefs)

    var canMigrateCatalog = true
    private val locked = mutableMapOf<String, String>()

    @Synchronized fun readCredential(key: String): String {
        val scope = CredentialFields.legacyScope(key) { prefs.getString(it, null).orEmpty() }
        val value = prefs.getString(key, null).orEmpty()
        return try {
            vault.open(scope, value).also { locked.remove(scope) }
        } catch (_: Exception) {
            canMigrateCatalog = false
            locked[scope] = value
            ""
        }
    }
    @Synchronized fun sealCredential(key: String, url: String, format: String, value: String): String {
        val scope = CredentialFields.scope(key, url, format)
        if (value.isEmpty()) locked[scope]?.takeIf { it == prefs.getString(key, null) }?.let { return it }
        return vault.seal(scope, value)
    }

    fun editSettings(
        changedKeys: Set<String>,
        operation: SharedPreferences.Editor.() -> Unit
    ) {
        if (AiModelCatalogStore.KEY in changedKeys || changedKeys.any { it in CredentialFields.legacy }) {
            synchronized(CredentialFields) {
                prefs.commitOrRestore(prefs.edit().apply(operation), changedKeys)
                vault.prune(appContext)
            }
        } else prefs.edit(action = operation)
        settingsObserver.publish(changedKeys)
    }

    fun notifyImportedSettings() {
        settingsObserver.publish(prefs.all.keys + SettingsStore.KEY_AI_PROVIDER_PROFILES_STATE)
    }

    fun readDoubleOptional(key: String): Double? {
        if (!prefs.contains(key)) return null
        val value = prefs.getString(key, null)
        if (value.isNullOrBlank()) return null
        return value.toDoubleOrNull()
    }

    fun readIntOptional(key: String): Int? {
        if (!prefs.contains(key)) return null
        val value = prefs.getString(key, null)
        if (value.isNullOrBlank()) return null
        return value.toIntOrNull()
    }
}

/** A failed SharedPreferences commit can already have replaced its in-process map. */
internal fun SharedPreferences.commitOrRestore(editor: SharedPreferences.Editor, keys: Set<String>? = null) {
    val before = all
    try {
        check(editor.commit()) { "Preference write failed" }
    } catch (failure: Exception) {
        val rollback = edit()
        if (keys == null) rollback.clear()
        for (key in keys ?: before.keys) {
            val value = before[key]
            if (value == null) rollback.remove(key) else rollback.putValue(key, value)
        }
        runCatching { check(rollback.commit()) }.onFailure { failure.addSuppressed(it) }
        throw failure
    }
}

internal class PreferenceObservationHub {
    private val _version = MutableStateFlow(0L)
    private val _changes = MutableSharedFlow<Set<String>>(extraBufferCapacity = 32)

    val version: StateFlow<Long> = _version.asStateFlow()
    val changes: SharedFlow<Set<String>> = _changes.asSharedFlow()

    fun publish(keys: Set<String>) {
        if (keys.isEmpty()) return
        _version.value = _version.value + 1L
        _changes.tryEmit(keys)
    }
}

@Volatile
private var sharedObservationHub: PreferenceObservationHub? = null

private fun getObservationHub(@Suppress("UNUSED_PARAMETER") prefs: SharedPreferences): PreferenceObservationHub {
    return sharedObservationHub ?: synchronized(SettingsStoreStorage::class.java) {
        sharedObservationHub ?: PreferenceObservationHub().also {
            sharedObservationHub = it
        }
    }
}

private fun SharedPreferences.Editor.putOptionalString(
    key: String,
    value: Number?
): SharedPreferences.Editor {
    putString(key, value?.toString().orEmpty())
    return this
}

internal fun SharedPreferences.Editor.putOptionalNumber(
    key: String,
    value: Number?
): SharedPreferences.Editor {
    return putOptionalString(key, value)
}

internal fun JSONObject.optOptionalInt(key: String): Int? {
    if (isNull(key)) return null
    return when (val raw = opt(key)) {
        is Number -> raw.toInt()
        is String -> raw.toIntOrNull()
        else -> null
    }
}

internal fun JSONObject.optOptionalDouble(key: String): Double? {
    if (isNull(key)) return null
    return when (val raw = opt(key)) {
        is Number -> raw.toDouble()
        is String -> raw.toDoubleOrNull()
        else -> null
    }
}

internal fun JSONObject.optStringOrNull(key: String): String? {
    if (isNull(key)) return null
    return optString(key).takeIf { it.isNotBlank() }
}
