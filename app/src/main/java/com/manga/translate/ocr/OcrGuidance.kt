package com.manga.translate.ocr

import android.content.Context
import com.manga.translate.R
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.settings.OcrApiSettings
import com.manga.translate.settings.SettingsStore

internal enum class OcrRoute(val label: Int, val available: Boolean = true, val uploads: Boolean = false) {
    LOCAL(R.string.ocr_path_local),
    KOREAN(R.string.ocr_path_korean),
    API(R.string.ocr_path_api, uploads = true),
    SUPPLEMENT(R.string.ocr_path_supplement, uploads = true),
    VL(R.string.ocr_path_vl, uploads = true),
    MISSING_VL(R.string.ocr_path_no_vl, false),
    MISSING_API(R.string.ocr_path_no_api, false),
    UNSUPPORTED(R.string.ocr_path_unsupported, false),
    NEED_API_OR_VL(R.string.ocr_path_alternative, false)
}

internal data class OcrCapabilities(val settings: OcrApiSettings, val vision: Boolean) {
    constructor(store: SettingsStore) : this(store.loadResolvedOcrApiSettings(), store.visualTranslationModel() != null)

    fun route(language: TranslationLanguage, vl: Boolean, full: Boolean = false): OcrRoute = when {
        vl && !full -> if (vision) OcrRoute.VL else OcrRoute.MISSING_VL
        settings.useLocalOcr && !language.supportsLocalOcr() ->
            if (vision && !full) OcrRoute.NEED_API_OR_VL else OcrRoute.UNSUPPORTED
        (!settings.useLocalOcr || settings.apiSupplementEnabled) && !settings.hasApiCredentials() -> OcrRoute.MISSING_API
        !settings.useLocalOcr -> OcrRoute.API
        settings.apiSupplementEnabled -> OcrRoute.SUPPLEMENT
        language == TranslationLanguage.KO_TO_ZH -> OcrRoute.KOREAN
        else -> OcrRoute.LOCAL
    }

    fun refillRoute(language: TranslationLanguage, manualOnly: Boolean): OcrRoute {
        if (manualOnly && settings.manualBubblesUseApi) {
            return if (settings.hasApiCredentials()) OcrRoute.API else OcrRoute.MISSING_API
        }
        return route(language, vl = false, full = true)
    }

    fun describe(context: Context, language: TranslationLanguage, route: OcrRoute): String =
        language.displayName(context) + " · " + context.getString(route.label)
}

internal enum class LanguageHint(val language: TranslationLanguage?) {
    JAPANESE(TranslationLanguage.JA_TO_ZH), KOREAN(TranslationLanguage.KO_TO_ZH), CYRILLIC(null);

    fun message(context: Context): String = if (language == null) context.getString(R.string.ocr_hint_cyrillic)
        else context.getString(R.string.ocr_hint_change, context.getString(language.sourceNameResId))
}

/** Require several independent words. Never infer a language from Han or Latin alone. */
internal fun languageHint(texts: Sequence<String>, selected: TranslationLanguage): LanguageHint? {
    val evidence = LanguageEvidence()
    evidence.include(texts, selected)
    return evidence.suggest(selected)
}

/** The queue retains counts only. Success normally removes the corresponding OCR cache. */
internal class LanguageEvidence : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<LanguageEvidence>
    private var source: TranslationLanguage? = null
    private var invalid = false
    private var inspected = 0
    private var kana = 0
    private var hangul = 0
    private var cyrillic = 0
    private var han = 0
    private var other = 0
    private var samples = 0

    @Synchronized fun include(texts: Sequence<String>, selected: TranslationLanguage) {
        if (source != null && source != selected) return
        source = selected
        for (text in texts.take(64 - inspected)) {
            inspected++
            if ('�' in text) {
                invalid = true
                return
            }
            val letters = text.take(256).filter(Char::isLetter)
            if (letters.length < 5 || letters.toSet().size < 3) continue
            samples++
            for (c in letters) when (c) {
                in 'ぁ'..'ゖ', in 'ァ'..'ヺ' -> kana++
                in '가'..'힣' -> hangul++
                in '一'..'鿿' -> han++
                in 'Ѐ'..'ӿ' -> cyrillic++
                else -> other++
            }
        }
    }

    @Synchronized fun suggest(selected: TranslationLanguage): LanguageHint? {
        if (invalid || source != selected) return null
        val total = kana + hangul + cyrillic + han + other
        if (samples < 3 || total < 24 || other * 10 > total) return null
        return when {
            kana >= 12 && kana * 3 >= total && hangul + cyrillic == 0 -> LanguageHint.JAPANESE
            hangul * 10 >= total * 9 && kana + cyrillic == 0 -> LanguageHint.KOREAN
            cyrillic * 10 >= total * 9 && kana + hangul == 0 && selected != TranslationLanguage.RU_TO_ZH -> LanguageHint.CYRILLIC
            else -> null
        }?.takeUnless { it.language == selected }
    }
}
