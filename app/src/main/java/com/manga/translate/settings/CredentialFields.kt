package com.manga.translate.settings

import org.json.JSONArray
import org.json.JSONObject

internal typealias CredentialTransform = (String, String) -> String

/** Single inventory shared by settings and portable backups. */
internal object CredentialFields {
    val legacy = mapOf(
        SettingsStore.KEY_API_KEY to (SettingsStore.KEY_API_URL to SettingsStore.KEY_API_FORMAT),
        SettingsStore.KEY_OCR_API_KEY to (SettingsStore.KEY_OCR_API_URL to SettingsStore.KEY_OCR_API_FORMAT),
        "ocr_secret_key" to (SettingsStore.KEY_OCR_API_URL to SettingsStore.KEY_OCR_API_FORMAT),
        SettingsStore.KEY_FLOATING_API_KEY to (SettingsStore.KEY_FLOATING_API_URL to null)
    )

    fun scope(key: String, url: String, format: String) = JSONArray(listOf(key, url, format)).toString()

    fun legacyScope(key: String, read: (String) -> String): String {
        val (url, format) = legacy.getValue(key)
        return scope(key, read(url), format?.let(read).orEmpty())
    }

    fun catalog(root: JSONObject, transform: CredentialTransform) {
        val providers = root.getJSONArray("providers")
        for (i in 0 until providers.length()) {
            val p = providers.getJSONObject(i)
            val scope = scope("catalog:" + p.getString("id"), p.getString("url"), p.getString("format"))
            p.put("key", transform(scope, p.getString("key")))
        }
    }

    fun profiles(root: JSONObject, transform: CredentialTransform) {
        if (root.has("version")) {
            val version = root.get("version")
            require(version is Int && version in 1..SettingsStore.PROVIDER_PROFILES_VERSION)
        }
        val profiles = root.getJSONArray("profiles")
        val names = mutableSetOf<String>()
        for (i in 0 until profiles.length()) {
            val p = profiles.getJSONObject(i)
            val name = requireNotNull(p.opt("name") as? String).trim()
            require(name.isNotBlank() && names.add(name))
            for (role in listOf("mainSettings", "ocrSettings", "floatingTranslateSettings")) {
                if (!p.has(role)) continue
                val config = p.getJSONObject(role)
                for (field in listOf("apiKey", "secretKey")) {
                    if (!config.has(field)) continue
                    val scope = scope("profile:$role:$field:" + p.getString("name"), config.optString("apiUrl"),
                        config.optString(if (role == "ocrSettings") "ocrApiFormat" else "apiFormat"))
                    config.put(field, transform(scope, requireNotNull(config.opt(field) as? String)))
                }
            }
        }
    }

    fun preferences(values: JSONObject, transform: CredentialTransform) {
        fun read(name: String) = values.optJSONObject(name)?.optString("value").orEmpty()
        for (key in legacy.keys) {
            val item = values.optJSONObject(key) ?: continue
            require(item.getString("type") == "string")
            item.put("value", transform(legacyScope(key, ::read), read(key)))
        }
        values.optJSONObject(AiModelCatalogStore.KEY)?.let { item ->
            val root = JSONObject(item.getString("value"))
            catalog(root, transform)
            item.put("value", root.toString())
        }
    }
}
