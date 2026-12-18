package com.manga.translate.settings

import com.manga.translate.model.BubbleLayoutMode
import android.content.Context
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.manga.translate.R
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.AppLanguage
import com.manga.translate.model.FloatingBallGestureAction
import com.manga.translate.model.FloatingOverlayMode
import com.manga.translate.model.LinkSource
import com.manga.translate.model.OcrApiFormat
import com.manga.translate.model.ReadingDisplayMode
import com.manga.translate.model.ReadingPageAnimationMode
import com.manga.translate.model.ThemeMode
import com.manga.translate.model.ThinkingLength
import com.manga.translate.rendering.BubbleFont
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

const val PRIMARY_PROVIDER_ID = "primary"
const val OCR_PROVIDER_ID = "ocr"

data class ApiSettings(
    val apiUrl: String,
    val apiKey: String,
    val modelName: String,
    val apiFormat: ApiFormat = ApiFormat.OPENAI_COMPATIBLE,
    val providerId: String = PRIMARY_PROVIDER_ID,
    val translationStyle: String? = null
) {
    fun isValid(): Boolean {
        return apiUrl.isNotBlank() && apiKey.isNotBlank() && modelName.isNotBlank()
    }
}

data class CustomThemeColors(
    val background: Int,
    val surface: Int,
    val surfaceAlt: Int,
    val accent: Int,
    val accentContent: Int,
    val foreground: Int,
    val mutedForeground: Int,
    val outline: Int,
    val buttonFill: Int,
    val buttonPressed: Int,
    val buttonText: Int,
    val heroStart: Int,
    val heroEnd: Int
) {
    companion object {
        val DEFAULT = fromBaseColors(
            background = 0xFFFFFFFF.toInt(),
            surface = 0xFFFFFFFF.toInt(),
            accent = 0xFF245FC2.toInt(),
            foreground = 0xFF243247.toInt(),
            mutedForeground = 0xFF56677E.toInt()
        ).copy(
            surfaceAlt = 0xFFF0F6FF.toInt(),
            buttonFill = 0xFFF0F6FF.toInt()
        )

        fun fromBaseColors(
            background: Int,
            surface: Int,
            accent: Int,
            foreground: Int = bestContrastingColor(opaque(surface)),
            mutedForeground: Int = ColorUtils.blendARGB(
                bestContrastingColor(opaque(surface)),
                opaque(surface),
                0.38f
            )
        ): CustomThemeColors {
            val opaqueBackground = opaque(background)
            val opaqueSurface = opaque(surface)
            val opaqueAccent = opaque(accent)
            val readableForeground = ensureContrast(opaque(foreground), opaqueSurface, 4.5)
            val surfaceAlt = ColorUtils.blendARGB(opaqueSurface, opaqueAccent, 0.12f)
            val accentContent = ensureContrast(opaqueAccent, opaqueSurface, 4.5)
            val readableMutedForeground = ensureContrast(opaque(mutedForeground), opaqueSurface, 3.0)
            val outline = ColorUtils.blendARGB(readableForeground, opaqueSurface, 0.78f)
            val buttonFill = surfaceAlt
            return CustomThemeColors(
                background = opaqueBackground,
                surface = opaqueSurface,
                surfaceAlt = surfaceAlt,
                accent = opaqueAccent,
                accentContent = accentContent,
                foreground = readableForeground,
                mutedForeground = readableMutedForeground,
                outline = outline,
                buttonFill = buttonFill,
                buttonPressed = opaqueAccent,
                buttonText = bestContrastingColor(buttonFill),
                heroStart = opaqueAccent,
                heroEnd = ColorUtils.blendARGB(opaqueAccent, readableForeground, 0.22f)
            )
        }

        private fun opaque(color: Int): Int = color or 0xFF000000.toInt()

        private fun bestContrastingColor(background: Int): Int {
            val black = Color.rgb(20, 24, 32)
            val white = Color.rgb(248, 250, 252)
            return if (
                ColorUtils.calculateContrast(black, background) >=
                ColorUtils.calculateContrast(white, background)
            ) black else white
        }

        private fun ensureContrast(color: Int, background: Int, minimum: Double): Int {
            if (ColorUtils.calculateContrast(color, background) >= minimum) return color
            val target = bestContrastingColor(background)
            var low = 0f
            var high = 1f
            repeat(12) {
                val amount = (low + high) / 2f
                val candidate = ColorUtils.blendARGB(color, target, amount)
                if (ColorUtils.calculateContrast(candidate, background) >= minimum) {
                    high = amount
                } else {
                    low = amount
                }
            }
            return ColorUtils.blendARGB(color, target, high)
        }
    }
}

data class OcrApiSettings(
    val useLocalOcr: Boolean,
    val apiUrl: String,
    val apiKey: String,
    val modelName: String,
    val timeoutSeconds: Int,
    val apiOcrConcurrencyLimit: Int = 1,
    // 0 = auto (determined by device performance); positive = manual override
    val localOcrConcurrencyLimit: Int = 0,
    val ocrApiFormat: OcrApiFormat = OcrApiFormat.OPENAI_COMPATIBLE,
    val apiSupplementEnabled: Boolean = false,
    val manualBubblesUseApi: Boolean = false,
    // Keep the old enabled setting independent; existing enabled profiles retain medium strength.
    val apiSupplementLevel: Int = 2,
    val format: ApiFormat = ApiFormat.OPENAI_COMPATIBLE,
    val providerId: String = OCR_PROVIDER_ID
) {
    internal fun cacheIdentity(): String {
        val identity = listOf(providerId, format.prefValue, apiUrl, modelName).joinToString("\u0000")
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun hasApiCredentials(): Boolean = apiUrl.isNotBlank() && apiKey.isNotBlank() && modelName.isNotBlank()

    fun isValid(): Boolean {
        return (useLocalOcr && !apiSupplementEnabled && !manualBubblesUseApi) || hasApiCredentials()
    }
}

data class FloatingTranslateApiSettings(
    val apiUrl: String,
    val apiKey: String,
    val modelName: String,
    val timeoutSeconds: Int,
    val useVlDirectTranslate: Boolean,
    val ocrConcurrencyLimit: Int,
    val aiApiConcurrencyLimit: Int,
    val proofreadingModeEnabled: Boolean,
    val autoCloseOnScreenChangeEnabled: Boolean,
    val singleTapAction: FloatingBallGestureAction,
    val doubleTapAction: FloatingBallGestureAction,
    val longPressAction: FloatingBallGestureAction,
    val tripleTapAction: FloatingBallGestureAction,
    val detectionTopInsetPercent: Int = 0,
    val detectionBottomInsetPercent: Int = 0,
    val overlayMode: FloatingOverlayMode = SettingsStore.DEFAULT_FLOATING_OVERLAY_MODE
) {
    val gestureActions: List<FloatingBallGestureAction>
        get() = listOf(singleTapAction, doubleTapAction, longPressAction, tripleTapAction)

    /** Imported settings without a clear-screen gesture must not freeze the screen. */
    fun effectiveOverlayMode(): FloatingOverlayMode {
        return if (FloatingOverlayMode.isAllowed(overlayMode, gestureActions)) {
            overlayMode
        } else {
            FloatingOverlayMode.TRANSLUCENT_PASSTHROUGH
        }
    }
}

data class NormalBubbleRenderSettings(
    // Positive values shrink both axes around the bubble center.
    val shrinkPercent: Int,
    val opacityPercent: Int,
    // Positive values expand; negative values shrink.
    val freeBubbleSizeAdjustPercent: Int,
    val freeBubbleOpacityPercent: Int,
    val autoAdaptBubbleColor: Boolean = false,
    val autoAdaptFreeBubbleColor: Boolean = SettingsStore.DEFAULT_NORMAL_FREE_BUBBLE_AUTO_ADAPT_COLOR,
    val font: BubbleFont = BubbleFont.SYSTEM_DEFAULT,
    val customFontUrl: String = "",
    val customFontFileName: String = "",
    val isBold: Boolean = false,
    val textFillPercent: Int = 100,
    val freeBubbleTextFillPercent: Int = 100
)

data class BubbleFontSettings(
    val font: BubbleFont = BubbleFont.SYSTEM_DEFAULT,
    val customFontFileName: String = "",
    val isBold: Boolean = false
)

enum class FloatingBubbleShape(val prefValue: String, val labelRes: Int) {
    RECTANGLE("rectangle", R.string.floating_bubble_shape_rectangle),
    INSCRIBED_ELLIPSE("inscribed_ellipse", R.string.floating_bubble_shape_inscribed_ellipse);

    companion object {
        fun fromPref(value: String?): FloatingBubbleShape {
            return entries.firstOrNull { it.prefValue == value } ?: RECTANGLE
        }
    }
}

data class FloatingBubbleRenderSettings(
    val sizeAdjustPercent: Int,
    val opacityPercent: Int,
    val shape: FloatingBubbleShape,
    val layoutMode: BubbleLayoutMode,
    val autoAdaptBubbleColor: Boolean = true,
    val font: BubbleFont = BubbleFont.SYSTEM_DEFAULT,
    val customFontUrl: String = "",
    val customFontFileName: String = "",
    val isBold: Boolean = false,
    val textFillPercent: Int = 100
)

data class CustomRequestParameter(
    val key: String,
    val value: String,
    val enabled: Boolean = true
)

data class AiProviderProfile(
    val name: String,
    val mainSettings: ApiSettings,
    val apiTimeoutSeconds: Int,
    val apiRetryCount: Int,
    val maxConcurrency: Int,
    val ocrSettings: OcrApiSettings,
    val floatingTranslateSettings: FloatingTranslateApiSettings,
    val llmParameters: LlmParameterSettings,
    val customRequestParameters: List<CustomRequestParameter>,
    val modelContextEntries: List<ModelContextEntry> = emptyList()
)

data class AiProviderProfilesState(
    val activeProfileName: String?,
    val profiles: List<AiProviderProfile>
)

internal data class SettingsMainForm(
    val apiUrl: String,
    val apiKey: String,
    val modelName: String,
    val apiFormat: ApiFormat,
    val apiTimeoutSeconds: Int,
    val apiRetryCount: Int,
    val maxConcurrency: Int
)

internal data class SettingsPersistenceResult(
    val apiTimeoutSeconds: Int,
    val apiRetryCount: Int,
    val maxConcurrency: Int
)

class SettingsStore(context: Context) {
    private val storage = SettingsStoreStorage(context)
    private val apiSettingsStore = ApiSettingsStore(storage)
    private val ocrSettingsStore = OcrSettingsStore(storage)
    private val renderSettingsStore = RenderSettingsStore(storage)
    private val appSettingsStore = AppSettingsStore(storage)
    private val llmParameterStore = LlmParameterStore(storage)
    private val providerProfileStore = ProviderProfileStore(
        storage = storage,
        apiSettingsStore = apiSettingsStore,
        ocrSettingsStore = ocrSettingsStore,
        llmParameterStore = llmParameterStore
    )

    internal val aiCatalog = AiModelCatalogStore(storage) {
        migrateAiCatalog(providerProfileStore.captureCurrentAiProviderProfile(""),
            providerProfileStore.loadAiProviderProfilesState(),
            listOf(KEY_MODEL_NAME, KEY_API_KEY, KEY_API_URL).any(storage.prefs::contains))
    }
    private val missingModel = ApiSettings("", "", "")
    internal fun visualTranslationModel(): ApiSettings? = aiCatalog.load().let { it.visionApi(it.vl ?: it.main)?.takeIf(ApiSettings::isValid) }
    internal fun providerFor(settings: ApiSettings) = aiCatalog.existing()?.provider(settings.providerId)
    internal fun timeoutMs(settings: ApiSettings) = providerFor(settings)?.let { it.timeout * 1000 } ?: loadApiTimeoutMs()
    internal fun retries(settings: ApiSettings) = providerFor(settings)?.retries ?: loadApiRetryCount()

    val settingsVersion: StateFlow<Long>
        get() = storage.settingsObserver.version

    val settingChanges: SharedFlow<Set<String>>
        get() = storage.settingsObserver.changes

    fun load(): ApiSettings = aiCatalog.existing()?.let { it.api(it.main) ?: missingModel } ?: apiSettingsStore.load()

    fun save(settings: ApiSettings) {
        apiSettingsStore.save(settings)
    }

    fun loadFloatingDetectionHorizontalInsets(): Pair<Int, Int> =
        apiSettingsStore.loadFloatingDetectionHorizontalInsets()

    fun saveFloatingDetectionHorizontalInsets(left: Int, right: Int) =
        apiSettingsStore.saveFloatingDetectionHorizontalInsets(left, right)

    fun loadFloatingTranslateApiSettings(): FloatingTranslateApiSettings {
        return apiSettingsStore.loadFloatingTranslateApiSettings()
    }

    fun loadResolvedFloatingTranslateApiSettings(): ApiSettings {
        val floating = loadFloatingTranslateApiSettings()
        val main = load()
        return main.copy(apiUrl = floating.apiUrl.ifBlank { main.apiUrl }, apiKey = floating.apiKey.ifBlank { main.apiKey },
            modelName = floating.modelName.ifBlank { main.modelName })
    }

    fun saveFloatingTranslateApiSettings(settings: FloatingTranslateApiSettings) {
        apiSettingsStore.saveFloatingTranslateApiSettings(settings)
    }

    fun loadOcrApiSettings(): OcrApiSettings = ocrSettingsStore.loadOcrApiSettings()

    fun loadResolvedOcrApiSettings(): OcrApiSettings {
        val ocrSettings = loadOcrApiSettings()
        val catalog = aiCatalog.load()
        val api = catalog.visionApi(catalog.ocr) ?: missingModel
        return ocrSettings.copy(apiUrl = api.apiUrl, apiKey = api.apiKey, modelName = api.modelName,
            format = api.apiFormat, providerId = api.providerId,
            timeoutSeconds = catalog.provider(api.providerId)?.timeout ?: ocrSettings.timeoutSeconds)
    }

    fun saveOcrApiSettings(settings: OcrApiSettings) {
        ocrSettingsStore.saveOcrApiSettings(settings)
    }

    fun loadNormalBubbleRenderSettings(): NormalBubbleRenderSettings {
        return renderSettingsStore.loadNormalBubbleRenderSettings()
    }

    fun saveNormalBubbleRenderSettings(settings: NormalBubbleRenderSettings) {
        renderSettingsStore.saveNormalBubbleRenderSettings(settings)
    }

    fun loadFloatingBubbleRenderSettings(): FloatingBubbleRenderSettings {
        return renderSettingsStore.loadFloatingBubbleRenderSettings()
    }

    fun saveFloatingBubbleRenderSettings(settings: FloatingBubbleRenderSettings) {
        renderSettingsStore.saveFloatingBubbleRenderSettings(settings)
    }

    fun loadBubbleFontSettings(): BubbleFontSettings {
        return renderSettingsStore.loadBubbleFontSettings()
    }

    fun saveBubbleFontSettings(settings: BubbleFontSettings) {
        renderSettingsStore.saveBubbleFontSettings(settings)
    }

    fun loadModelIoLogging(): Boolean = apiSettingsStore.loadModelIoLogging()

    fun saveModelIoLogging(enabled: Boolean) {
        apiSettingsStore.saveModelIoLogging(enabled)
    }

    internal fun persistMainSettings(form: SettingsMainForm): SettingsPersistenceResult {
        return apiSettingsStore.persistMainSettings(form)
    }

    fun loadApiRetryCount(): Int = aiCatalog.existing()?.let { it.provider(it.model(it.main)?.provider)?.retries } ?: apiSettingsStore.loadApiRetryCount()

    fun saveApiRetryCount(value: Int) {
        apiSettingsStore.saveApiRetryCount(value)
    }

    fun loadMaxConcurrency(): Int = apiSettingsStore.loadMaxConcurrency()

    fun loadTranslationBatchPages(useVlDirectTranslate: Boolean = false): Int =
        apiSettingsStore.loadTranslationBatchPages().coerceAtMost(
            if (useVlDirectTranslate) MAX_VL_TRANSLATION_BATCH_PAGES else MAX_TRANSLATION_BATCH_PAGES
        )

    fun saveTranslationBatchPages(value: Int) = apiSettingsStore.saveTranslationBatchPages(value)

    fun saveMaxConcurrency(value: Int) {
        apiSettingsStore.saveMaxConcurrency(value)
    }

    fun loadApiTimeoutSeconds(): Int = aiCatalog.existing()?.let { it.provider(it.model(it.main)?.provider)?.timeout } ?: apiSettingsStore.loadApiTimeoutSeconds()

    fun loadApiTimeoutMs(): Int = loadApiTimeoutSeconds() * 1000

    fun saveApiTimeoutSeconds(value: Int) {
        apiSettingsStore.saveApiTimeoutSeconds(value)
    }

    fun loadFloatingOnlyRecognizeBubbles(): Boolean = appSettingsStore.loadFloatingOnlyRecognizeBubbles()

    fun saveFloatingOnlyRecognizeBubbles(enabled: Boolean) = appSettingsStore.saveFloatingOnlyRecognizeBubbles(enabled)

    fun loadThemeMode(): ThemeMode = appSettingsStore.loadThemeMode()

    fun loadCustomThemeColors(): CustomThemeColors = appSettingsStore.loadCustomThemeColors()

    fun loadTranslationTargetLanguage(): String? = appSettingsStore.loadTranslationTargetLanguage()

    fun saveTranslationTargetLanguage(language: String) =
        appSettingsStore.saveTranslationTargetLanguage(language)

    fun loadAppLanguage(): AppLanguage = appSettingsStore.loadAppLanguage()

    fun saveAppLanguage(language: AppLanguage) {
        appSettingsStore.saveAppLanguage(language)
    }

    fun saveThemeMode(mode: ThemeMode) {
        appSettingsStore.saveThemeMode(mode)
    }

    fun saveCustomThemeColors(colors: CustomThemeColors) {
        appSettingsStore.saveCustomThemeColors(colors)
    }

    fun loadReadingDisplayMode(): ReadingDisplayMode = appSettingsStore.loadReadingDisplayMode()

    fun saveReadingDisplayMode(mode: ReadingDisplayMode) {
        appSettingsStore.saveReadingDisplayMode(mode)
    }

    fun loadReadingPageAnimationMode(): ReadingPageAnimationMode {
        return appSettingsStore.loadReadingPageAnimationMode()
    }

    fun saveReadingPageAnimationMode(mode: ReadingPageAnimationMode) {
        appSettingsStore.saveReadingPageAnimationMode(mode)
    }

    fun loadBubbleConfThresholdPercent(): Int = renderSettingsStore.loadBubbleConfThresholdPercent()

    fun saveBubbleConfThresholdPercent(value: Int) {
        renderSettingsStore.saveBubbleConfThresholdPercent(value)
    }

    fun loadTranslationBubbleOpacityPercent(): Int {
        return renderSettingsStore.loadTranslationBubbleOpacityPercent()
    }

    fun loadTranslationBubbleOpacity(): Float = renderSettingsStore.loadTranslationBubbleOpacity()

    fun saveTranslationBubbleOpacityPercent(value: Int) {
        renderSettingsStore.saveTranslationBubbleOpacityPercent(value)
    }

    fun loadTranslationStyle(): String = appSettingsStore.loadTranslationStyle()

    fun saveTranslationStyle(style: String) {
        appSettingsStore.saveTranslationStyle(style)
    }

    fun loadLinkSource(): LinkSource = appSettingsStore.loadLinkSource()

    fun saveLinkSource(source: LinkSource) {
        appSettingsStore.saveLinkSource(source)
    }

    fun loadAutoUpdateCheckState(): AutoUpdateCheckState = appSettingsStore.loadAutoUpdateCheckState()

    fun saveAutoUpdateCheckState(state: AutoUpdateCheckState) = appSettingsStore.saveAutoUpdateCheckState(state)

    fun hasShownTutorialPrompt(): Boolean = appSettingsStore.hasShownTutorialPrompt()

    fun markTutorialPromptShown() = appSettingsStore.markTutorialPromptShown()

    fun loadLlmParameters(settings: ApiSettings = load()): LlmParameterSettings =
        aiCatalog.existing()?.let { it.find(settings)?.parameters ?: LlmParameterSettings() } ?: llmParameterStore.loadLlmParameters()

    fun saveLlmParameters(settings: LlmParameterSettings) {
        llmParameterStore.saveLlmParameters(settings)
    }

    fun loadCustomRequestParameters(): List<CustomRequestParameter> {
        return aiCatalog.existing()?.let { it.provider(it.model(it.main)?.provider)?.custom.orEmpty() } ?: providerProfileStore.loadCustomRequestParameters()
    }

    fun saveCustomRequestParameters(parameters: List<CustomRequestParameter>) {
        if (aiCatalog.existing() != null) {
            aiCatalog.update { catalog ->
                val id = catalog.model(catalog.main)?.provider
                catalog.copy(providers = catalog.providers.map { if (it.id == id) it.copy(custom = parameters) else it })
            }
        } else providerProfileStore.saveCustomRequestParameters(parameters)
    }

    internal fun notifyImportedSettings() {
        storage.notifyImportedSettings()
    }

    fun loadAiProviderProfilesState(): AiProviderProfilesState {
        return providerProfileStore.loadAiProviderProfilesState()
    }

    fun saveCurrentAsAiProviderProfile(name: String): Boolean {
        return providerProfileStore.saveCurrentAsAiProviderProfile(name)
    }

    fun overwriteActiveAiProviderProfile(): Boolean {
        return providerProfileStore.overwriteActiveAiProviderProfile()
    }

    fun applyAiProviderProfile(name: String): Boolean {
        return providerProfileStore.applyAiProviderProfile(name)
    }

    fun loadModelContextSettings(settings: ApiSettings = load()): ModelContextSettings =
        aiCatalog.existing()?.let { catalog ->
            ModelContextSettings(catalog.provider(settings.providerId)?.domain, ModelContextIdentity.from(settings),
                catalog.find(settings)?.capabilities?.limits ?: ModelContextLimits())
        } ?: providerProfileStore.loadModelContextSettings(settings)

    fun saveModelContextSettings(settings: ModelContextSettings): Boolean =
        providerProfileStore.saveModelContextSettings(settings)

    fun deleteAiProviderProfile(name: String): Boolean {
        return providerProfileStore.deleteAiProviderProfile(name)
    }

    companion object {
        internal const val PREFS_NAME = "manga_translate_settings"
        internal const val AI_PROVIDER_PROFILES_FILE_NAME = "ai_provider_profiles.json"
        internal const val KEY_API_URL = "api_url"
        internal const val KEY_API_KEY = "api_key"
        internal const val KEY_MODEL_NAME = "model_name"
        internal const val KEY_API_FORMAT = "api_format"
        internal const val KEY_OCR_USE_LOCAL = "ocr_use_local"
        internal const val KEY_OCR_API_SUPPLEMENT = "ocr_api_supplement"
        internal const val KEY_OCR_API_SUPPLEMENT_LEVEL = "ocr_api_supplement_level"
        internal const val KEY_OCR_MANUAL_API = "ocr_manual_api"
        internal const val KEY_OCR_API_URL = "ocr_api_url"
        internal const val KEY_OCR_API_KEY = "ocr_api_key"
        internal const val KEY_OCR_MODEL_NAME = "ocr_model_name"
        internal const val KEY_FLOATING_API_URL = "floating_api_url"
        internal const val KEY_FLOATING_API_KEY = "floating_api_key"
        internal const val KEY_FLOATING_MODEL_NAME = "floating_model_name"
        internal const val KEY_FLOATING_TIMEOUT_SECONDS = "floating_timeout_seconds"
        internal const val KEY_FLOATING_USE_VL_DIRECT_TRANSLATE = "floating_use_vl_direct_translate"
        internal const val KEY_FLOATING_VL_TRANSLATE_CONCURRENCY = "floating_vl_translate_concurrency"
        internal const val KEY_FLOATING_OCR_CONCURRENCY = "floating_ocr_concurrency"
        internal const val KEY_FLOATING_PROOFREADING_MODE_ENABLED =
            "floating_proofreading_mode_enabled"
        internal const val KEY_FLOATING_AUTO_CLOSE_ON_SCREEN_CHANGE_ENABLED =
            "floating_auto_close_on_screen_change_enabled"
        internal const val KEY_FLOATING_SINGLE_TAP_ACTION = "floating_single_tap_action"
        internal const val KEY_FLOATING_DOUBLE_TAP_ACTION = "floating_double_tap_action"
        internal const val KEY_FLOATING_LONG_PRESS_ACTION = "floating_long_press_action"
        internal const val KEY_FLOATING_TRIPLE_TAP_ACTION = "floating_triple_tap_action"
        internal const val KEY_FLOATING_OVERLAY_MODE = "floating_overlay_mode"
        internal const val KEY_FLOATING_ONLY_RECOGNIZE_BUBBLES = "floating_only_recognize_bubbles"
        internal const val KEY_FLOATING_DETECTION_TOP_INSET_PERCENT =
            "floating_detection_top_inset_percent"
        internal const val KEY_FLOATING_DETECTION_BOTTOM_INSET_PERCENT =
            "floating_detection_bottom_inset_percent"
        internal const val KEY_FLOATING_BUBBLE_SIZE_ADJUST_PERCENT =
            "floating_bubble_size_adjust_percent"
        internal const val KEY_FLOATING_BUBBLE_OPACITY_PERCENT = "floating_bubble_opacity_percent"
        internal const val KEY_FLOATING_BUBBLE_SHAPE = "floating_bubble_shape"
        internal const val KEY_FLOATING_BUBBLE_LAYOUT_MODE = "floating_bubble_layout_preference"
        internal const val KEY_FLOATING_BUBBLE_AUTO_ADAPT_COLOR =
            "floating_bubble_auto_adapt_color"
        internal const val KEY_OCR_API_TIMEOUT_SECONDS = "ocr_api_timeout_seconds"
        internal const val KEY_OCR_API_CONCURRENCY = "ocr_api_concurrency"
        internal const val KEY_LOCAL_OCR_CONCURRENCY = "local_ocr_concurrency"
        internal const val KEY_OCR_API_FORMAT = "ocr_api_format"
        internal const val KEY_NORMAL_BUBBLE_TEXT_FILL_PERCENT = "normal_bubble_text_fill_percent"
        internal const val KEY_NORMAL_FREE_BUBBLE_TEXT_FILL_PERCENT = "normal_free_bubble_text_fill_percent"
        internal const val KEY_FLOATING_BUBBLE_TEXT_FILL_PERCENT = "floating_bubble_text_fill_percent"
        // Keep the former outward-only preferences intact; they cannot represent an inset.
        internal const val KEY_NORMAL_BUBBLE_SHRINK_PERCENT = "normal_bubble_inset_percent"
        // Retain the stored horizontal adjustment, whose positive values already expanded.
        internal const val KEY_NORMAL_FREE_BUBBLE_SIZE_ADJUST_PERCENT =
            "normal_free_bubble_shrink_percent_v2"
        internal const val KEY_NORMAL_FREE_BUBBLE_OPACITY_PERCENT =
            "normal_free_bubble_opacity_percent"
        internal const val KEY_NORMAL_FREE_BUBBLE_AUTO_ADAPT_COLOR =
            "normal_free_bubble_auto_adapt_color"
        internal const val KEY_NORMAL_BUBBLE_AUTO_ADAPT_COLOR =
            "normal_bubble_auto_adapt_color"
        internal const val KEY_BUBBLE_FONT = "bubble_font"
        internal const val KEY_BUBBLE_CUSTOM_FONT_FILE = "bubble_custom_font_file"
        internal const val KEY_BUBBLE_FONT_BOLD = "bubble_font_bold"
        internal const val KEY_MODEL_IO_LOGGING = "model_io_logging"
        internal const val KEY_API_RETRY_COUNT = "api_retry_count"
        internal const val KEY_MAX_CONCURRENCY = "max_concurrency"
        internal const val KEY_TRANSLATION_BATCH_PAGES = "translation_batch_pages"
        internal const val MAX_TRANSLATION_BATCH_PAGES = 500
        internal const val MAX_VL_TRANSLATION_BATCH_PAGES = 50
        internal const val KEY_API_TIMEOUT_SECONDS = "api_timeout_seconds"
        internal const val KEY_APP_LANGUAGE = "app_language"
        internal const val KEY_THEME_MODE = "theme_mode"
        internal const val KEY_CUSTOM_THEME_BACKGROUND = "custom_theme_background"
        internal const val KEY_CUSTOM_THEME_SURFACE = "custom_theme_surface"
        internal const val KEY_CUSTOM_THEME_SURFACE_ALT = "custom_theme_surface_alt"
        internal const val KEY_CUSTOM_THEME_ACCENT = "custom_theme_accent"
        internal const val KEY_CUSTOM_THEME_ACCENT_CONTENT = "custom_theme_accent_content"
        internal const val KEY_CUSTOM_THEME_FOREGROUND = "custom_theme_foreground"
        internal const val KEY_CUSTOM_THEME_MUTED_FOREGROUND = "custom_theme_muted_foreground"
        internal const val KEY_CUSTOM_THEME_OUTLINE = "custom_theme_outline"
        internal const val KEY_CUSTOM_THEME_BUTTON_FILL = "custom_theme_button_fill"
        internal const val KEY_CUSTOM_THEME_BUTTON_PRESSED = "custom_theme_button_pressed"
        internal const val KEY_CUSTOM_THEME_BUTTON_TEXT = "custom_theme_button_text"
        internal const val KEY_CUSTOM_THEME_HERO_START = "custom_theme_hero_start"
        internal const val KEY_CUSTOM_THEME_HERO_END = "custom_theme_hero_end"
        internal const val KEY_READING_DISPLAY_MODE = "reading_display_mode"
        internal const val KEY_READING_PAGE_ANIMATION_MODE = "reading_page_animation_mode"
        internal const val KEY_TRANSLATION_BUBBLE_OPACITY_PERCENT =
            "translation_bubble_opacity_percent"
        internal const val KEY_BUBBLE_CONF_THRESHOLD_PERCENT =
            "comic_bubble_conf_threshold_percent_v3"
        internal const val KEY_LINK_SOURCE = "link_source"
        internal const val KEY_TRANSLATION_TARGET_LANGUAGE = "translation_target_language"
        internal const val KEY_TUTORIAL_PROMPT_SHOWN = "tutorial_prompt_shown"
        internal const val KEY_LLM_TEMPERATURE = "llm_temperature"
        internal const val KEY_LLM_TOP_P = "llm_top_p"
        internal const val KEY_LLM_TOP_K = "llm_top_k"
        internal const val KEY_LLM_MAX_OUTPUT_TOKENS = "llm_max_output_tokens"
        internal const val KEY_LLM_ENABLE_THINKING = "llm_enable_thinking"
        internal const val KEY_LLM_THINKING_BUDGET = "llm_thinking_budget"
        internal const val KEY_LLM_THINKING_LENGTH = "llm_thinking_length"
        internal const val KEY_LLM_FREQUENCY_PENALTY = "llm_frequency_penalty"
        internal const val KEY_LLM_PRESENCE_PENALTY = "llm_presence_penalty"
        internal const val KEY_CUSTOM_REQUEST_PARAMETERS = "custom_request_parameters"
        internal const val KEY_TRANSLATION_STYLE = "translation_style"
        // 仅作变更通知 topic id 使用，实际数据存于 ai_provider_profiles.json
        internal const val KEY_AI_PROVIDER_PROFILES_STATE = "ai_provider_profiles_state"
        internal const val LEGACY_SETTINGS_JSON_VERSION = 1
        internal const val SETTINGS_JSON_SCHEMA_VERSION = 2
        internal const val DEFAULT_TRANSLATION_STYLE =
            "请以普通日漫翻译风格翻译，语言自然流畅，符合中文漫画阅读习惯。"
        internal const val DEFAULT_TRANSLATION_STYLE_HANT =
            "請以普通日漫翻譯風格翻譯，語言自然流暢，符合中文漫畫閱讀習慣。"
        internal const val DEFAULT_API_URL = "https://api.siliconflow.cn/v1"
        internal const val DEFAULT_MODEL = "Qwen/Qwen3.5-35B-A3B"
        internal const val DEFAULT_OCR_API_URL = ""
        internal const val DEFAULT_OCR_MODEL_NAME = ""
        internal const val DEFAULT_OCR_API_TIMEOUT_SECONDS = 300
        const val MIN_OCR_API_TIMEOUT_SECONDS = 30
        const val MAX_OCR_API_TIMEOUT_SECONDS = 1200
        internal const val DEFAULT_OCR_API_CONCURRENCY = 3
        const val MIN_OCR_API_CONCURRENCY = 1
        const val MAX_OCR_API_CONCURRENCY = 50
        internal const val DEFAULT_LOCAL_OCR_CONCURRENCY = 0
        internal const val MIN_LOCAL_OCR_CONCURRENCY = 0
        internal const val MAX_LOCAL_OCR_CONCURRENCY = 8
        internal const val DEFAULT_FLOATING_OCR_CONCURRENCY = 1
        internal const val MIN_FLOATING_OCR_CONCURRENCY = 1
        internal const val MAX_FLOATING_OCR_CONCURRENCY = 50
        internal const val DEFAULT_FLOATING_AI_API_CONCURRENCY = 20
        internal const val MIN_FLOATING_AI_API_CONCURRENCY = 1
        internal const val MAX_FLOATING_AI_API_CONCURRENCY = 50
        internal val DEFAULT_FLOATING_SINGLE_TAP_ACTION = FloatingBallGestureAction.START_TRANSLATE
        internal val DEFAULT_FLOATING_DOUBLE_TAP_ACTION = FloatingBallGestureAction.CLEAR_SCREEN
        internal val DEFAULT_FLOATING_LONG_PRESS_ACTION = FloatingBallGestureAction.OPEN_MENU
        internal val DEFAULT_FLOATING_TRIPLE_TAP_ACTION = FloatingBallGestureAction.NONE
        internal val DEFAULT_FLOATING_OVERLAY_MODE = FloatingOverlayMode.TRANSLUCENT_PASSTHROUGH
        internal const val DEFAULT_FLOATING_API_TIMEOUT_SECONDS = 300
        const val MIN_FLOATING_API_TIMEOUT_SECONDS = 30
        const val MAX_FLOATING_API_TIMEOUT_SECONDS = 1200
        internal const val DEFAULT_FLOATING_BUBBLE_SIZE_ADJUST_PERCENT = 0
        internal const val DEFAULT_FLOATING_BUBBLE_OPACITY_PERCENT = 100
        internal const val MIN_FLOATING_BUBBLE_SIZE_ADJUST_PERCENT = -30
        internal const val MAX_FLOATING_BUBBLE_SIZE_ADJUST_PERCENT = 30
        internal const val DEFAULT_FLOATING_BUBBLE_AUTO_ADAPT_COLOR = true
        internal const val DEFAULT_NORMAL_BUBBLE_SHRINK_PERCENT = 10
        internal const val MIN_NORMAL_BUBBLE_SHRINK_PERCENT = 0
        internal const val MAX_NORMAL_BUBBLE_SHRINK_PERCENT = 30
        internal const val DEFAULT_NORMAL_FREE_BUBBLE_SIZE_ADJUST_PERCENT = 10
        internal const val DEFAULT_NORMAL_FREE_BUBBLE_OPACITY_PERCENT = 100
        internal const val DEFAULT_NORMAL_FREE_BUBBLE_AUTO_ADAPT_COLOR = false
        internal const val DEFAULT_NORMAL_BUBBLE_AUTO_ADAPT_COLOR = false
        internal const val DEFAULT_MAX_CONCURRENCY = 8
        internal const val MIN_MAX_CONCURRENCY = 1
        internal const val MAX_MAX_CONCURRENCY = 100
        internal const val DEFAULT_API_RETRY_COUNT = 3
        internal const val MIN_API_RETRY_COUNT = 1
        internal const val MAX_API_RETRY_COUNT = 50
        internal const val DEFAULT_API_TIMEOUT_SECONDS = 300
        internal const val MIN_API_TIMEOUT_SECONDS = 30
        internal const val MAX_API_TIMEOUT_SECONDS = 1200
        internal const val DEFAULT_TRANSLATION_BUBBLE_OPACITY_PERCENT = 100
        internal const val MIN_TRANSLATION_BUBBLE_OPACITY_PERCENT = 0
        internal const val MAX_TRANSLATION_BUBBLE_OPACITY_PERCENT = 100
        internal const val DEFAULT_BUBBLE_CONF_THRESHOLD_PERCENT = 10
        internal const val MIN_BUBBLE_CONF_THRESHOLD_PERCENT = 1
        internal const val MAX_BUBBLE_CONF_THRESHOLD_PERCENT = 95
    }
}

data class LlmParameterSettings(
    val temperature: Double? = null,
    val topP: Double? = null,
    val topK: Int? = null,
    val maxOutputTokens: Int? = null,
    val enableThinking: Boolean? = null,
    val thinkingLength: ThinkingLength = ThinkingLength.DEFAULT,
    val frequencyPenalty: Double? = null,
    val presencePenalty: Double? = null,
    val effort: String? = null
)
