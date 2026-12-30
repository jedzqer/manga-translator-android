package com.manga.translate.settings

import com.manga.translate.model.ThinkingLength

internal class LlmParameterStore(
    private val storage: SettingsStoreStorage
) {
    fun loadModelContextEntries(): List<ModelContextEntry> = runCatching {
        ModelContextCodec.decode(org.json.JSONArray(storage.prefs.getString(MODEL_CONTEXT_KEY, "[]")))
    }.getOrDefault(emptyList())

    fun saveModelContextEntries(entries: List<ModelContextEntry>) {
        storage.editSettings(setOf(MODEL_CONTEXT_KEY)) {
            putString(MODEL_CONTEXT_KEY, ModelContextCodec.encode(entries).toString())
        }
    }

    companion object {
        internal const val MODEL_CONTEXT_KEY = "model_context_entries"
    }

    fun loadLlmParameters(): LlmParameterSettings {
        return LlmParameterSettings(
            temperature = storage.readDoubleOptional(SettingsStore.KEY_LLM_TEMPERATURE),
            topP = storage.readDoubleOptional(SettingsStore.KEY_LLM_TOP_P),
            topK = storage.readIntOptional(SettingsStore.KEY_LLM_TOP_K),
            maxOutputTokens = storage.readIntOptional(SettingsStore.KEY_LLM_MAX_OUTPUT_TOKENS),
            enableThinking = storage.prefs.all[SettingsStore.KEY_LLM_ENABLE_THINKING] as? Boolean,
            thinkingLength = ThinkingLength.fromPref(storage.prefs.getString(SettingsStore.KEY_LLM_THINKING_LENGTH, null)),
            frequencyPenalty = storage.readDoubleOptional(SettingsStore.KEY_LLM_FREQUENCY_PENALTY),
            presencePenalty = storage.readDoubleOptional(SettingsStore.KEY_LLM_PRESENCE_PENALTY)
        )
    }

    fun saveLlmParameters(settings: LlmParameterSettings) {
        storage.editSettings(
            setOf(
                SettingsStore.KEY_LLM_TEMPERATURE,
                SettingsStore.KEY_LLM_TOP_P,
                SettingsStore.KEY_LLM_TOP_K,
                SettingsStore.KEY_LLM_MAX_OUTPUT_TOKENS,
                SettingsStore.KEY_LLM_ENABLE_THINKING,
                SettingsStore.KEY_LLM_THINKING_LENGTH,
                SettingsStore.KEY_LLM_FREQUENCY_PENALTY,
                SettingsStore.KEY_LLM_PRESENCE_PENALTY
            )
        ) {
            putOptionalNumber(SettingsStore.KEY_LLM_TEMPERATURE, settings.temperature)
                .putOptionalNumber(SettingsStore.KEY_LLM_TOP_P, settings.topP)
                .putOptionalNumber(SettingsStore.KEY_LLM_TOP_K, settings.topK)
                .putOptionalNumber(SettingsStore.KEY_LLM_MAX_OUTPUT_TOKENS, settings.maxOutputTokens)
                .putString(SettingsStore.KEY_LLM_THINKING_LENGTH, settings.thinkingLength.prefValue)
                .putOptionalNumber(
                    SettingsStore.KEY_LLM_FREQUENCY_PENALTY,
                    settings.frequencyPenalty
                )
                .putOptionalNumber(
                    SettingsStore.KEY_LLM_PRESENCE_PENALTY,
                    settings.presencePenalty
                )
            val enableThinking = settings.enableThinking
            if (enableThinking == null) remove(SettingsStore.KEY_LLM_ENABLE_THINKING)
            else putBoolean(SettingsStore.KEY_LLM_ENABLE_THINKING, enableThinking)
        }
    }
}
