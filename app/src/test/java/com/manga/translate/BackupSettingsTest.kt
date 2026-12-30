package com.manga.translate

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.model.ThinkingLength
import com.manga.translate.settings.BackupSettings
import com.manga.translate.settings.SettingsStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)

    @Test fun upgradeSplitsSharedDefaultsOnceAndKeepsExplicitChoices() {
        val old = mapOf(
            "floating_vl_translate_concurrency" to 7,
            "translation_bubble_opacity_percent" to 64,
            "llm_thinking_budget" to "8192",
            "setup_guide_seen" to true,
            "custom_theme_background" to 42
        )
        val upgraded = BackupSettings.upgrade(old)
        assertEquals(7, upgraded["floating_ai_api_concurrency"])
        assertEquals(7, upgraded["floating_ocr_concurrency"])
        assertEquals(64, upgraded["floating_bubble_opacity_percent"])
        assertEquals("high", upgraded["llm_thinking_length"])
        assertEquals(true, upgraded["tutorial_prompt_shown"])
        assertEquals(42, upgraded["custom_theme_background"])
        assertFalse(upgraded.containsKey("llm_thinking_budget"))
        assertFalse(upgraded.containsKey("floating_vl_translate_concurrency"))
        assertFalse(upgraded.containsKey("setup_guide_seen"))
        assertEquals(upgraded, BackupSettings.upgrade(upgraded))
        val mixed = old + mapOf("floating_ocr_concurrency" to 2, "floating_bubble_opacity_percent" to 0,
            "llm_thinking_length" to "auto")
        val converted = BackupSettings.upgrade(mixed)
        assertEquals(7, converted["floating_ai_api_concurrency"])
        assertEquals(2, converted["floating_ocr_concurrency"])
        assertEquals(0, converted["floating_bubble_opacity_percent"])
        assertEquals("auto", converted["llm_thinking_length"])
        assertTrue(BackupSettings.upgrade(emptyMap()).isEmpty())
    }

    @Test fun requestParameterArraysAndFirstVersionObjectsBecomeCurrentDocuments() {
        val key = SettingsStore.KEY_CUSTOM_REQUEST_PARAMETERS
        val items = """[{"key":"count","value":"001","enabled":false}]"""
        for (raw in listOf(items, """{"items":$items}""", """{"version":1,"items":$items}""")) {
            val upgraded = BackupSettings.upgrade(mapOf(key to raw))
            val document = upgraded[key] as String
            assertEquals(2, JSONObject(document).getInt("version"))
            assertEquals(upgraded, BackupSettings.upgrade(upgraded))
            prefs.edit().putString(key, document).commit()
            val param = SettingsStore(context).loadCustomRequestParameters().single()
            assertEquals("count", param.key)
            assertEquals("001", param.value)
            assertFalse(param.enabled)
        }
        for (raw in listOf("[", """{"version":99,"items":[]}""")) {
            assertEquals(raw, BackupSettings.upgrade(mapOf(key to raw))[key])
        }
    }

    @Test fun oldPromptAssetNamesStayInTheirOwnInterfaceLanguage() {
        val old = mapOf(
            "custom_prompt:zh_hant:prompts/ocr_prompts_hant.json" to "繁中",
            "custom_prompt:ru:prompts/ocr_prompts_ru.json" to "RU",
            "custom_prompt:pt_br:prompts/ocr_prompts_pt_br.json" to "PT",
            "custom_prompt:en:prompts/ocr_prompts_en.json" to "EN"
        )
        val currentRuKey = "custom_prompt:ru:prompts/ocr_prompts_en.json"
        val converted = BackupSettings.upgrade(old)
        assertEquals("繁中", converted["custom_prompt:zh_hant:prompts/ocr_prompts.json"])
        assertEquals("RU", converted[currentRuKey])
        assertEquals("PT", converted["custom_prompt:pt_br:prompts/ocr_prompts_en.json"])
        assertEquals("EN", converted["custom_prompt:en:prompts/ocr_prompts_en.json"])
        assertEquals(old.size, converted.size)
        val conflict = BackupSettings.upgrade(old + (currentRuKey to "new"))
        assertEquals("new", conflict[currentRuKey])
        assertEquals("RU", conflict["custom_prompt:ru:prompts/ocr_prompts_ru.json"])
        assertEquals(conflict, BackupSettings.upgrade(conflict))
    }

    @Test fun profileUpgradePreservesOverridesAndUnknownFields() {
        val file = context.filesDir.resolve(SettingsStore.AI_PROVIDER_PROFILES_FILE_NAME)
        file.writeText("""{"version":2,"profiles":[{"name":"old","other":true,
            "llmParameters":{"thinkingBudget":4096},
            "floatingTranslateSettings":{"vlTranslateConcurrency":9,"ocrConcurrencyLimit":1}}]}""")
        file.writeText(JSONObject(file.readText()).also(BackupSettings::upgradeProfiles).toString())
        val profile = SettingsStore(context).loadAiProviderProfilesState().profiles.single()
        assertEquals(ThinkingLength.MEDIUM, profile.llmParameters.thinkingLength)
        assertEquals(1, profile.floatingTranslateSettings.ocrConcurrencyLimit)
        assertEquals(9, profile.floatingTranslateSettings.aiApiConcurrencyLimit)
        val raw = file.readText()
        val root = JSONObject(raw)
        assertEquals(3, root.getInt("version"))
        assertTrue(root.getJSONArray("profiles").getJSONObject(0).getBoolean("other"))
        assertFalse(raw.contains("thinkingBudget"))
        assertFalse(raw.contains("vlTranslateConcurrency"))
        file.writeText(JSONObject(file.readText()).also(BackupSettings::upgradeProfiles).toString())
        assertEquals(raw, file.readText())
    }
}
