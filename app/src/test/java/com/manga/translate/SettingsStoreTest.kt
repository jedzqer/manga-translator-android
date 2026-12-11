package com.manga.translate

import com.manga.translate.translation.resolveTranslationProcessingLimit
import com.manga.translate.model.BubbleLayoutMode
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.library.LibraryPreferencesGateway
import com.manga.translate.library.LibraryRepository
import com.manga.translate.translation.FolderTranslationTaskFactory
import com.manga.translate.model.OcrApiFormat
import com.manga.translate.model.FolderStatus
import com.manga.translate.model.ThemeMode
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.settings.AiProviderProfilesFileWriter
import com.manga.translate.settings.ApiSettingsStore
import com.manga.translate.settings.ApiSettings
import com.manga.translate.settings.CustomThemeColors
import com.manga.translate.settings.LlmParameterStore
import com.manga.translate.settings.NormalBubbleRenderSettings
import com.manga.translate.settings.OcrSettingsStore
import com.manga.translate.settings.ProviderProfileStore
import com.manga.translate.settings.SettingsStore
import com.manga.translate.settings.SettingsStoreStorage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test @org.robolectric.annotation.Config(qualifiers = "zh-rCN")
    fun floatingLayoutStartsFreshAfterUpgradeAndRemembersNewSelection() {
        context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("floating_bubble_horizontal_text", false).apply()
        val store = SettingsStore(context)
        val initial = store.loadFloatingBubbleRenderSettings()
        assertEquals(BubbleLayoutMode.AUTO, initial.layoutMode)
        store.saveFloatingBubbleRenderSettings(initial.copy(layoutMode = BubbleLayoutMode.VERTICAL))
        assertEquals(BubbleLayoutMode.VERTICAL, SettingsStore(context).loadFloatingBubbleRenderSettings().layoutMode)
    }

    @Test @org.robolectric.annotation.Config(qualifiers = "en")
    fun horizontalTargetLocksExistingPreferenceToAuto() {
        val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(SettingsStore.KEY_FLOATING_BUBBLE_LAYOUT_MODE, "VERTICAL").apply()
        val store = SettingsStore(context)
        val settings = store.loadFloatingBubbleRenderSettings()
        assertEquals(BubbleLayoutMode.AUTO, settings.layoutMode)
        store.saveFloatingBubbleRenderSettings(settings)
        assertEquals("VERTICAL", prefs.getString(SettingsStore.KEY_FLOATING_BUBBLE_LAYOUT_MODE, null))
    }

    @Before
    fun setUp() {
        context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val profileFile = context.filesDir.resolve("ai_provider_profiles.json")
        profileFile.delete()
        context.filesDir.resolve("ai_provider_profiles.json.bak").delete()
        context.filesDir.resolve("ai_provider_profiles.json.new").delete()
        context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `bubble text fill defaults persists independently and clamps invalid values`() {
        val store = SettingsStore(context)
        val normal = store.loadNormalBubbleRenderSettings()
        val floating = store.loadFloatingBubbleRenderSettings()
        assertEquals(100, normal.textFillPercent)
        assertEquals(100, normal.freeBubbleTextFillPercent)
        assertEquals(100, floating.textFillPercent)
        store.saveNormalBubbleRenderSettings(normal.copy(textFillPercent = 70, freeBubbleTextFillPercent = 40))
        store.saveFloatingBubbleRenderSettings(floating.copy(textFillPercent = 20))
        val reloaded = SettingsStore(context)
        assertEquals(70, reloaded.loadNormalBubbleRenderSettings().textFillPercent)
        assertEquals(40, reloaded.loadNormalBubbleRenderSettings().freeBubbleTextFillPercent)
        assertEquals(20, reloaded.loadFloatingBubbleRenderSettings().textFillPercent)
        store.saveNormalBubbleRenderSettings(normal.copy(textFillPercent = 0, freeBubbleTextFillPercent = 101))
        store.saveFloatingBubbleRenderSettings(floating.copy(textFillPercent = -1))
        assertEquals(20, store.loadNormalBubbleRenderSettings().textFillPercent)
        assertEquals(100, store.loadNormalBubbleRenderSettings().freeBubbleTextFillPercent)
        assertEquals(20, store.loadFloatingBubbleRenderSettings().textFillPercent)
        context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE).edit()
            .putInt(SettingsStore.KEY_NORMAL_BUBBLE_TEXT_FILL_PERCENT, 999)
            .putInt(SettingsStore.KEY_NORMAL_FREE_BUBBLE_TEXT_FILL_PERCENT, -1)
            .putInt(SettingsStore.KEY_FLOATING_BUBBLE_TEXT_FILL_PERCENT, 999).commit()
        assertEquals(100, store.loadNormalBubbleRenderSettings().textFillPercent)
        assertEquals(20, store.loadNormalBubbleRenderSettings().freeBubbleTextFillPercent)
        assertEquals(100, store.loadFloatingBubbleRenderSettings().textFillPercent)
    }

    @Test
    fun `OCR supplement and manual API preferences default off and persist independently`() {
        val store = SettingsStore(context)
        val defaults = store.loadOcrApiSettings()
        assertEquals("", defaults.apiUrl)
        assertEquals("", defaults.apiKey)
        assertEquals("", defaults.modelName)
        assertFalse(defaults.apiSupplementEnabled)
        assertFalse(defaults.manualBubblesUseApi)
        for (supplement in listOf(false, true)) {
            for (manual in listOf(false, true)) {
                val value = defaults.copy(apiSupplementEnabled = supplement, manualBubblesUseApi = manual)
                store.saveOcrApiSettings(value)
                assertEquals(value, SettingsStore(context).loadOcrApiSettings())
            }
        }
    }

    @Test
    fun `blank OCR API fields reuse corresponding main API settings independently`() {
        val store = SettingsStore(context)
        store.save(
            store.load().copy(
                apiUrl = "https://main.example/v1",
                apiKey = "main-key",
                modelName = "main-model"
            )
        )
        store.saveOcrApiSettings(
            store.loadOcrApiSettings().copy(
                useLocalOcr = false,
                apiUrl = "",
                apiKey = "ocr-key",
                modelName = ""
            )
        )

        val raw = SettingsStore(context).loadOcrApiSettings()
        assertEquals("", raw.apiUrl)
        assertEquals("ocr-key", raw.apiKey)
        assertEquals("", raw.modelName)

        val resolved = SettingsStore(context).loadResolvedOcrApiSettings()
        assertEquals("https://main.example/v1", resolved.apiUrl)
        assertEquals("ocr-key", resolved.apiKey)
        assertEquals("main-model", resolved.modelName)
        assertTrue(resolved.hasApiCredentials())
    }

    @Test
    fun `supplement strength preserves legacy preferences and clamps persisted levels`() {
        val prefs = context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("ocr_api_supplement", true).commit()
        val store = SettingsStore(context)
        assertTrue(store.loadOcrApiSettings().apiSupplementEnabled)
        assertEquals(2, store.loadOcrApiSettings().apiSupplementLevel)
        for (level in listOf(-1, 1, 2, 3, 9)) {
            store.saveOcrApiSettings(store.loadOcrApiSettings().copy(apiSupplementLevel = level))
            assertEquals(level.coerceIn(1, 3), SettingsStore(context).loadOcrApiSettings().apiSupplementLevel)
        }
    }

    @Test
    fun `floating horizontal region defaults to full width and persists clamped margins`() {
        val store = SettingsStore(context)
        assertEquals(0 to 0, store.loadFloatingDetectionHorizontalInsets())
        store.saveFloatingDetectionHorizontalInsets(20, 30)
        assertEquals(20 to 30, SettingsStore(context).loadFloatingDetectionHorizontalInsets())
        store.saveFloatingTranslateApiSettings(store.loadFloatingTranslateApiSettings().copy(modelName = "test"))
        assertEquals(20 to 30, store.loadFloatingDetectionHorizontalInsets())
        store.saveFloatingDetectionHorizontalInsets(80, 60)
        assertEquals(80 to 10, store.loadFloatingDetectionHorizontalInsets())
    }

    @Test
    fun `translation page batching defaults off persists and clamps its range`() {
        val store = SettingsStore(context)
        assertEquals(1, store.loadTranslationBatchPages())
        store.saveTranslationBatchPages(5)
        assertEquals(5, SettingsStore(context).loadTranslationBatchPages())
        store.saveTranslationBatchPages(0)
        assertEquals(1, store.loadTranslationBatchPages())
        store.saveTranslationBatchPages(Int.MAX_VALUE)
        assertEquals(500, store.loadTranslationBatchPages())
        assertEquals(50, store.loadTranslationBatchPages(useVlDirectTranslate = true))
        assertEquals(500, SettingsStore(context).loadTranslationBatchPages())
        assertEquals(500, store.resolveTranslationProcessingLimit())
        assertTrue(store.resolveTranslationProcessingLimit(useVlDirectTranslate = true) in 50..100)
        store.saveTranslationBatchPages(49)
        assertEquals(49, store.loadTranslationBatchPages(useVlDirectTranslate = true))
        store.saveTranslationBatchPages(50)
        assertEquals(50, store.loadTranslationBatchPages(useVlDirectTranslate = true))
        store.saveTranslationBatchPages(51)
        assertEquals(50, store.loadTranslationBatchPages(useVlDirectTranslate = true))
        assertEquals(SettingsStore.DEFAULT_MAX_CONCURRENCY, store.loadMaxConcurrency())
        assertEquals(SettingsStore.DEFAULT_API_TIMEOUT_SECONDS, store.loadApiTimeoutSeconds())
    }

    @Test
    fun `translation language availability follows ocr mode`() {
        val localLanguages = TranslationLanguage.supportedForOcr(useLocalOcr = true)
        assertTrue(localLanguages.contains(TranslationLanguage.JA_TO_ZH))
        assertTrue(localLanguages.contains(TranslationLanguage.EN_TO_ZH))
        assertTrue(localLanguages.contains(TranslationLanguage.KO_TO_ZH))
        assertFalse(localLanguages.contains(TranslationLanguage.RU_TO_ZH))

        assertTrue(
            TranslationLanguage.supportedForOcr(useLocalOcr = false)
                .contains(TranslationLanguage.RU_TO_ZH)
        )
    }

    @Test
    fun `legacy local ocr concurrency preference no longer controls settings`() {
        val prefs = context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("local_ocr_concurrency", 8).commit()

        val settings = SettingsStore(context).loadOcrApiSettings()

        assertEquals(SettingsStore.DEFAULT_LOCAL_OCR_CONCURRENCY, settings.localOcrConcurrencyLimit)
    }

    @Test
    fun `settings store exposes observable change flows`() = runBlocking {
        val store = SettingsStore(context)
        val initialVersion = store.settingsVersion.value
        val changeDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) {
                store.settingChanges.first()
            }
        }

        store.saveThemeMode(ThemeMode.PASTEL)

        val changedKeys = changeDeferred.await()
        assertTrue(changedKeys.isNotEmpty())
        assertTrue(store.settingsVersion.value > initialVersion)
    }

    @Test
    fun `unsupported legacy ocr settings fall back to local ocr`() {
        val prefs = context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("ocr_use_local", false)
            .putString("ocr_api_format", "baidu_ai")
            .putString("ocr_api_url", "https://api.siliconflow.cn/v1")
            .putString("ocr_api_key", "old-baidu-key")
            .putString("ocr_model_name", "Qwen/Qwen3-VL-8B-Instruct")
            .putString("ocr_secret_key", "old-baidu-secret")
            .commit()

        val settings = SettingsStore(context).loadOcrApiSettings()

        assertTrue(settings.useLocalOcr)
        assertEquals(OcrApiFormat.OPENAI_COMPATIBLE, settings.ocrApiFormat)
        assertTrue(settings.isValid())
        assertEquals("", settings.apiUrl)
        assertEquals("", settings.apiKey)
        assertEquals("", settings.modelName)
        assertEquals(false, prefs.getBoolean("ocr_use_local", true))
        assertEquals("baidu_ai", prefs.getString("ocr_api_format", null))
        assertEquals("old-baidu-key", prefs.getString("ocr_api_key", null))
        assertEquals("old-baidu-secret", prefs.getString("ocr_secret_key", null))
    }

    @Test
    fun `unsupported future ocr format falls back to local ocr`() {
        val prefs = context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("ocr_use_local", false)
            .putString("ocr_api_format", "future_ocr_provider")
            .putString("ocr_api_key", "future-provider-key")
            .commit()

        val settings = SettingsStore(context).loadOcrApiSettings()

        assertTrue(settings.useLocalOcr)
        assertEquals(OcrApiFormat.OPENAI_COMPATIBLE, settings.ocrApiFormat)
        assertEquals("", settings.apiKey)
        assertEquals("future_ocr_provider", prefs.getString("ocr_api_format", null))
        assertEquals("future-provider-key", prefs.getString("ocr_api_key", null))
    }

    @Test
    fun `custom theme colors persist as opaque rgb values`() {
        val store = SettingsStore(context)
        val colors = CustomThemeColors.DEFAULT.copy(
            background = 0xFF123456.toInt(),
            surface = 0xFFABCDEF.toInt(),
            surfaceAlt = 0xFF223344.toInt(),
            accent = 0xFFCC5500.toInt(),
            accentContent = 0xFF112233.toInt(),
            foreground = 0xFF334455.toInt(),
            mutedForeground = 0xFF556677.toInt(),
            outline = 0xFF778899.toInt(),
            buttonFill = 0xFF99AABB.toInt(),
            buttonPressed = 0xFFBBAA99.toInt(),
            buttonText = 0xFF102030.toInt(),
            heroStart = 0xFF405060.toInt(),
            heroEnd = 0xFF607080.toInt()
        )

        store.saveCustomThemeColors(colors)

        assertEquals(colors, SettingsStore(context).loadCustomThemeColors())
    }

    @Test
    fun `provider profile restores retry and concurrency settings`() {
        val store = SettingsStore(context)
        store.saveApiRetryCount(9)
        store.saveMaxConcurrency(7)
        store.saveOcrApiSettings(store.loadOcrApiSettings().copy(apiSupplementEnabled = true, apiSupplementLevel = 3, manualBubblesUseApi = true))
        val profileName = "request_controls_${System.nanoTime()}"

        assertTrue(store.saveCurrentAsAiProviderProfile(profileName))
        val profile = store.loadAiProviderProfilesState().profiles.single()
        assertEquals(9, profile.apiRetryCount)
        assertEquals(7, profile.maxConcurrency)

        store.saveApiRetryCount(2)
        store.saveMaxConcurrency(3)
        store.saveOcrApiSettings(store.loadOcrApiSettings().copy(apiSupplementEnabled = false, manualBubblesUseApi = false))

        assertTrue(store.applyAiProviderProfile(profileName))
        assertEquals(9, store.loadApiRetryCount())
        assertEquals(7, store.loadMaxConcurrency())
        assertTrue(store.loadOcrApiSettings().apiSupplementEnabled)
        assertEquals(3, store.loadOcrApiSettings().apiSupplementLevel)
        assertTrue(store.loadOcrApiSettings().manualBubblesUseApi)
    }

    @Test
    fun `profile write failure preserves the previous json`() {
        val storage = SettingsStoreStorage(context)
        val oldJson = """{"version":2,"activeProfileName":"old","profiles":[]}"""
        storage.aiProviderProfilesFile.writeText(oldJson)
        val failingWriter = AiProviderProfilesFileWriter { _, _ -> false }
        val profileStore = ProviderProfileStore(
            storage = storage,
            apiSettingsStore = ApiSettingsStore(storage),
            ocrSettingsStore = OcrSettingsStore(storage),
            llmParameterStore = LlmParameterStore(storage),
            profileFileWriter = failingWriter
        )

        assertFalse(profileStore.saveCurrentAsAiProviderProfile("new"))
        assertEquals(oldJson, storage.aiProviderProfilesFile.readText())
    }

    @Test
    fun `floating opacity migrates once and then stays independent`() {
        val prefs = context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("translation_bubble_opacity_percent", 64).commit()
        val store = SettingsStore(context)

        assertEquals(64, store.loadFloatingBubbleRenderSettings().opacityPercent)
        assertEquals(64, prefs.getInt("floating_bubble_opacity_percent", -1))

        prefs.edit().putInt("translation_bubble_opacity_percent", 21).commit()
        assertEquals(21, store.loadNormalBubbleRenderSettings().opacityPercent)
        assertEquals(64, store.loadFloatingBubbleRenderSettings().opacityPercent)
    }

    @Test
    fun `free bubble shrink ignores legacy value and defaults to zero`() {
        val prefs = context.getSharedPreferences("manga_translate_settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("normal_free_bubble_shrink_percent", 24).commit()

        val settings = SettingsStore(context).loadNormalBubbleRenderSettings()

        assertEquals(10, settings.freeBubbleSizeAdjustPercent)
        assertEquals(24, prefs.getInt("normal_free_bubble_shrink_percent", -1))
    }

    @Test
    fun `normal bubble adaptive color setting persists independently`() {
        val store = SettingsStore(context)

        assertFalse(store.loadNormalBubbleRenderSettings().autoAdaptBubbleColor)
        assertFalse(store.loadNormalBubbleRenderSettings().autoAdaptFreeBubbleColor)

        val enabled = store.loadNormalBubbleRenderSettings().copy(
            autoAdaptBubbleColor = true,
            autoAdaptFreeBubbleColor = true
        )
        store.saveNormalBubbleRenderSettings(enabled)

        assertTrue(SettingsStore(context).loadNormalBubbleRenderSettings().autoAdaptBubbleColor)
        assertTrue(SettingsStore(context).loadNormalBubbleRenderSettings().autoAdaptFreeBubbleColor)
    }

    @Test
    fun `clear folder settings removes standalone folder preferences`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val folder = repository.createFolder("standalone_${System.nanoTime()}")!!

        try {
            gateway.setTranslationLanguage(folder, TranslationLanguage.KO_TO_ZH)
            gateway.setFullTranslateEnabled(folder, false)

            gateway.clearFolderSettings(folder)

            assertEquals(TranslationLanguage.JA_TO_ZH, gateway.getTranslationLanguage(folder))
            assertTrue(gateway.isFullTranslateEnabled(folder))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `only-bubbles preference defaults off and follows folder rename and deletion`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val folder = repository.createFolder("bubble_only_${System.nanoTime()}")!!
        var renamed: java.io.File? = null

        try {
            assertFalse(gateway.isOnlyTranslateBubblesEnabled(folder))
            gateway.setOnlyTranslateBubblesEnabled(folder, true)
            assertTrue(LibraryPreferencesGateway(context, prefs, repository).isOnlyTranslateBubblesEnabled(folder))

            renamed = repository.renameFolder(folder, "bubble_only_renamed_${System.nanoTime()}")!!
            gateway.migrateFolderSettings(folder, renamed)
            assertFalse(gateway.isOnlyTranslateBubblesEnabled(folder))
            assertTrue(gateway.isOnlyTranslateBubblesEnabled(renamed))

            gateway.clearFolderSettings(renamed)
            assertFalse(gateway.isOnlyTranslateBubblesEnabled(renamed))
        } finally {
            (renamed ?: folder).deleteRecursively()
        }
    }

    @Test
    fun `folder task uses bubble-only mode only with local OCR and VL disabled`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val settings = SettingsStore(context)
        val folder = repository.createFolder("bubble_only_task_${System.nanoTime()}")!!
        val factory = FolderTranslationTaskFactory(repository, gateway, settings)

        try {
            gateway.setOnlyTranslateBubblesEnabled(folder, true)
            val localOcr = settings.loadOcrApiSettings().copy(
                apiUrl = "https://example.test/v1",
                apiKey = "test-key",
                modelName = "test-model",
                apiSupplementEnabled = true,
                manualBubblesUseApi = true
            )
            settings.saveOcrApiSettings(localOcr)
            assertTrue(factory.buildFolderTask(folder, emptyList(), false).onlyTranslateBubbles)

            settings.aiCatalog.update { it.copy(vl = requireNotNull(it.ocr)) }
            gateway.setVlDirectTranslateEnabled(folder, true)
            assertFalse(factory.buildFolderTask(folder, emptyList(), false).onlyTranslateBubbles)

            gateway.setVlDirectTranslateEnabled(folder, false)
            settings.saveOcrApiSettings(localOcr.copy(useLocalOcr = false))
            assertFalse(factory.buildFolderTask(folder, emptyList(), false).onlyTranslateBubbles)
            assertTrue(gateway.isOnlyTranslateBubblesEnabled(folder))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `clear folder settings preserves collection-scoped preferences for member folders`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val collection = repository.createCollection("collection_${System.nanoTime()}")!!
        val child = repository.createChildFolder(collection, "child_${System.nanoTime()}")!!

        try {
            gateway.setTranslationLanguage(child, TranslationLanguage.EN_TO_ZH)
            gateway.setFullTranslateEnabled(child, false)

            gateway.clearFolderSettings(child)

            assertEquals(TranslationLanguage.EN_TO_ZH, gateway.getTranslationLanguage(child))
            assertFalse(gateway.isFullTranslateEnabled(child))
        } finally {
            collection.deleteRecursively()
        }
    }

    @Test
    fun `folder tags persist migrate and clear with root folder`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val folder = repository.createFolder("tagged_${System.nanoTime()}")!!
        var renamed: java.io.File? = null

        try {
            gateway.setFolderTags(folder, setOf("Favorite", "Unread"))
            assertEquals(setOf("Favorite", "Unread"), gateway.getFolderTags(folder))

            renamed = repository.renameFolder(folder, "renamed_${System.nanoTime()}")!!
            gateway.migrateFolderSettings(folder, renamed)
            assertTrue(gateway.getFolderTags(folder).isEmpty())
            assertEquals(setOf("Favorite", "Unread"), gateway.getFolderTags(renamed))

            gateway.clearFolderSettings(renamed)
            assertTrue(gateway.getFolderTags(renamed).isEmpty())
        } finally {
            (renamed ?: folder).deleteRecursively()
        }
    }

    @Test
    fun `cached folder status persists migrates and clears with root folder`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val folder = repository.createFolder("status_${System.nanoTime()}")!!
        var renamed: java.io.File? = null

        try {
            gateway.setCachedFolderStatus(folder, FolderStatus.TRANSLATED)
            assertEquals(FolderStatus.TRANSLATED, gateway.getCachedFolderStatus(folder))

            renamed = repository.renameFolder(folder, "status_renamed_${System.nanoTime()}")!!
            gateway.migrateFolderSettings(folder, renamed)
            assertEquals(FolderStatus.TRANSLATED, gateway.getCachedFolderStatus(renamed))

            gateway.clearFolderSettings(renamed)
            assertEquals(null, gateway.getCachedFolderStatus(renamed))
        } finally {
            (renamed ?: folder).deleteRecursively()
        }
    }

    @Test
    fun `cached folder stats persist migrate and clear with folder tree`() {
        val repository = LibraryRepository(context)
        val prefs = context.getSharedPreferences("library_prefs_test", Context.MODE_PRIVATE)
        val gateway = LibraryPreferencesGateway(context, prefs, repository)
        val folder = repository.createCollection("stats_${System.nanoTime()}")!!
        val chapter = repository.createChildFolder(folder, "chapter")!!
        var renamed: java.io.File? = null

        try {
            gateway.setCachedFolderStats(folder, imageCount = 12, chapterCount = 1)
            gateway.setCachedFolderStats(chapter, imageCount = 12)
            assertEquals(12, gateway.getCachedFolderStats(folder)?.imageCount)
            assertEquals(1, gateway.getCachedFolderStats(folder)?.chapterCount)
            gateway.invalidateCachedFolderStats(folder)
            assertEquals(null, gateway.getCachedFolderStats(folder))
            gateway.setCachedFolderStats(folder, imageCount = 12, chapterCount = 1)

            renamed = repository.renameFolder(folder, "stats_renamed_${System.nanoTime()}")!!
            gateway.migrateFolderSettings(folder, renamed)
            assertEquals(12, gateway.getCachedFolderStats(renamed)?.imageCount)
            assertEquals(
                12,
                gateway.getCachedFolderStats(java.io.File(renamed, chapter.name))?.imageCount
            )

            gateway.clearFolderSettings(renamed)
            assertEquals(null, gateway.getCachedFolderStats(renamed))
            assertEquals(null, gateway.getCachedFolderStats(java.io.File(renamed, chapter.name)))
        } finally {
            (renamed ?: folder).deleteRecursively()
        }
    }
}
