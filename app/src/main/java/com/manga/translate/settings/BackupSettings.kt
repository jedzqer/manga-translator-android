package com.manga.translate.settings

import com.manga.translate.model.ThinkingLength
import org.json.JSONArray
import org.json.JSONObject

/** Normalize older settings only while importing a backup. */
internal object BackupSettings {
    fun upgrade(values: Map<String, Any?>): Map<String, Any?> = values.toMutableMap().apply {
        if (remove("setup_guide_seen") == true) put(SettingsStore.KEY_TUTORIAL_PROMPT_SHOWN, true)
        remove("local_ocr_concurrency")

        (remove("floating_vl_translate_concurrency") as? Int)?.let { limit ->
            putIfAbsent(SettingsStore.KEY_FLOATING_AI_API_CONCURRENCY, limit)
            putIfAbsent(SettingsStore.KEY_FLOATING_OCR_CONCURRENCY, limit)
        }
        (get(SettingsStore.KEY_TRANSLATION_BUBBLE_OPACITY_PERCENT) as? Int)?.let { opacity ->
            putIfAbsent(SettingsStore.KEY_FLOATING_BUBBLE_OPACITY_PERCENT, opacity)
        }
        remove("llm_thinking_budget")?.toString()?.toIntOrNull()?.let { budget ->
            if ((get(SettingsStore.KEY_LLM_THINKING_LENGTH) as? String).isNullOrBlank()) {
                put(SettingsStore.KEY_LLM_THINKING_LENGTH, ThinkingLength.fromLegacyBudget(budget).prefValue)
            }
        }

        (get(SettingsStore.KEY_CUSTOM_REQUEST_PARAMETERS) as? String)?.let { raw ->
            put(SettingsStore.KEY_CUSTOM_REQUEST_PARAMETERS, upgradeParameters(raw))
        }

        // Only the bundled template filename changed. A saved prompt still belongs to its UI language.
        for (asset in CustomPromptStore.assets) {
            val path = asset.removeSuffix(".json")
            for ((locale, oldSuffix, newSuffix) in promptVariants) {
                val prefix = "custom_prompt:$locale:$path"
                val oldKey = "$prefix$oldSuffix.json"
                val newKey = "$prefix$newSuffix.json"
                val prompt = get(oldKey) as? String ?: continue
                if (putIfAbsent(newKey, prompt) == null || get(newKey) == prompt) remove(oldKey)
            }
        }
    }

    private val promptVariants = listOf(
        Triple("zh_hant", "_hant", ""),
        Triple("pt_br", "_pt_br", "_en"),
        Triple("ru", "_ru", "_en")
    )

    private fun upgradeParameters(raw: String): String = runCatching {
        val root = if (raw.trimStart().startsWith('[')) {
            JSONObject().put("items", JSONArray(raw))
        } else JSONObject(raw)
        if ((root.has("version") && root.opt("version") != 1) || root.optJSONArray("items") == null) raw
        else root.put("version", SettingsStore.REQUEST_PARAMETERS_VERSION).toString()
    }.getOrDefault(raw)

    /** Called after CredentialFields.profiles validates the input version, names and credential fields. */
    fun upgradeProfiles(root: JSONObject) {
        if (root.opt("version") == SettingsStore.PROVIDER_PROFILES_VERSION) return
        val profiles = root.getJSONArray("profiles")
        for (i in 0 until profiles.length()) {
            val profile = profiles.getJSONObject(i)
            profile.optJSONObject("ocrSettings")?.remove("localOcrConcurrencyLimit")
            profile.optJSONObject("floatingTranslateSettings")?.apply {
                val limit = optOptionalInt("vlTranslateConcurrency")
                if (limit != null) {
                    if (!has("ocrConcurrencyLimit")) put("ocrConcurrencyLimit", limit)
                    if (!has("aiApiConcurrencyLimit")) put("aiApiConcurrencyLimit", limit)
                    remove("vlTranslateConcurrency")
                }
            }
            profile.optJSONObject("llmParameters")?.apply {
                val budget = optOptionalInt("thinkingBudget")
                if (budget != null) {
                    if (optStringOrNull("thinkingLength") == null) {
                        put("thinkingLength", ThinkingLength.fromLegacyBudget(budget).prefValue)
                    }
                    remove("thinkingBudget")
                }
            }
        }
        root.put("version", SettingsStore.PROVIDER_PROFILES_VERSION)
    }
}
