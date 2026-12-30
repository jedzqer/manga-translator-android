package com.manga.translate.storage

import com.manga.translate.settings.AiModelCatalogStore
import com.manga.translate.settings.CredentialFields
import com.manga.translate.settings.LlmParameterStore
import com.manga.translate.settings.SettingsStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Strip credentials outside dedicated key fields from portable configuration copies only. */
internal object BackupPrivacy {
    private val sensitive = Regex("(?i)(api[-_]?key|authorization|token|secret|password|credential|(?:^|[-_])(?:key|auth)$)")

    private fun endpoint(item: JSONObject, field: String) {
        val text = item.optString(field)
        if (text.isBlank()) return
        val url = text.toHttpUrlOrNull()
        if (url == null) {
            item.put(field, "")
            return
        }
        val names = url.queryParameterNames.filter(sensitive::containsMatchIn)
        if (url.username.isEmpty() && url.password.isEmpty() && names.isEmpty() && url.fragment == null) return
        val builder = url.newBuilder().username("").password("").fragment(null)
        names.forEach { builder.removeAllQueryParameters(it) }
        item.put(field, builder.build().toString())
    }

    private fun parameters(items: JSONArray?) {
        if (items == null) return
        for (i in items.length() - 1 downTo 0) {
            if (sensitive.containsMatchIn(items.getJSONObject(i).optString("key"))) items.remove(i)
        }
    }

    private fun contexts(items: JSONArray?) {
        if (items == null) return
        for (i in 0 until items.length()) endpoint(items.getJSONObject(i), "endpoint")
    }

    fun scrubSettings(values: JSONObject) {
        CredentialFields.legacy.values.forEach { (url, _) -> values.optJSONObject(url)?.let { endpoint(it, "value") } }
        values.optJSONObject(AiModelCatalogStore.KEY)?.let { item ->
            val root = JSONObject(item.getString("value"))
            val providers = root.getJSONArray("providers")
            for (i in 0 until providers.length()) {
                val provider = providers.getJSONObject(i)
                endpoint(provider, "url")
                parameters(provider.optJSONArray("custom"))
            }
            item.put("value", root.toString())
        }
        values.optJSONObject(SettingsStore.KEY_CUSTOM_REQUEST_PARAMETERS)?.let { item ->
            val raw = item.getString("value").trim()
            if (raw.startsWith("[")) item.put("value", JSONArray(raw).also(::parameters).toString())
            else if (raw.isNotBlank()) {
                val root = JSONObject(raw)
                parameters(root.optJSONArray("items"))
                item.put("value", root.toString())
            }
        }
        values.optJSONObject(LlmParameterStore.MODEL_CONTEXT_KEY)?.let { item ->
            item.put("value", JSONArray(item.getString("value")).also(::contexts).toString())
        }
    }

    fun scrubProfiles(root: JSONObject) {
        val profiles = root.getJSONArray("profiles")
        for (i in 0 until profiles.length()) {
            val profile = profiles.getJSONObject(i)
            for (role in listOf("mainSettings", "ocrSettings", "floatingTranslateSettings")) {
                profile.optJSONObject(role)?.let { endpoint(it, "apiUrl") }
            }
            parameters(profile.optJSONArray("customRequestParameters"))
            contexts(profile.optJSONArray("modelContextEntries"))
        }
    }
}
