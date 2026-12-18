package com.manga.translate.platform

import android.content.Context
import androidx.annotation.StringRes
import com.manga.translate.R
import com.manga.translate.settings.SettingsStore
import java.util.Locale

object PromptAssetResolver {
    private data class PromptLocaleVariant(
        val key: String,
        val suffix: String,
        @param:StringRes val targetLabelRes: Int
    )

    fun resolve(context: Context, assetName: String): String {
        val locale = runCatching { context.resources.configuration.locales[0] }.getOrNull() ?: Locale.getDefault()
        val suffix = if (locale.language.equals(Locale.CHINESE.language, ignoreCase = true)) "" else "_en"
        if (suffix.isBlank()) return assetName
        val candidate = assetName.toVariantName(suffix)
        if (candidate == assetName) return assetName
        return if (assetExists(context, candidate)) candidate else assetName
    }

    fun promptInterfaceLanguageKey(context: Context): String {
        val locale = runCatching { context.resources.configuration.locales[0] }.getOrNull() ?: Locale.getDefault()
        return when {
            locale.language == "zh" && isTraditionalChineseLocale(locale) -> "zh_hant"
            locale.language == "zh" -> "zh_hans"
            locale.language == "pt" && locale.country.equals("BR", true) -> "pt_br"
            locale.language in setOf("en", "ru") -> locale.language
            else -> "en"
        }
    }

    fun translationTargetKey(context: Context): String {
        val saved = SettingsStore(context).loadTranslationTargetLanguage()
        if (saved.isNullOrBlank()) return promptLocaleVariant(context).key
        val target = saved
        return when (target.lowercase(Locale.ROOT)) {
            "简体中文", "simplified chinese", "简体中文（中国大陆）", context.getString(R.string.language_simplified_chinese).lowercase(Locale.ROOT) -> "zh_hans"
            "繁体中文", "traditional chinese", "繁體中文", "繁體中文（台灣）", context.getString(R.string.language_traditional_chinese).lowercase(Locale.ROOT) -> "zh_hant"
            context.getString(R.string.language_english).lowercase(Locale.ROOT) -> "en"
            context.getString(R.string.language_russian).lowercase(Locale.ROOT) -> "ru"
            context.getString(R.string.language_portuguese_brazil).lowercase(Locale.ROOT) -> "pt_br"
            else -> target.lowercase(Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
                .trim('_').take(64).ifBlank { "custom" }
        }
    }

    @StringRes
    fun translationTargetLabelRes(context: Context): Int = promptLocaleVariant(context).targetLabelRes

    fun translationTargetDisplayName(context: Context): String {
        val saved = SettingsStore(context).loadTranslationTargetLanguage()
        return saved?.takeIf { it.isNotEmpty() } ?: context.getString(translationTargetLabelRes(context))
    }

    fun saveTranslationTargetLanguage(context: Context, language: String) {
        SettingsStore(context).saveTranslationTargetLanguage(language)
    }

    private fun assetExists(context: Context, assetName: String): Boolean {
        return try {
            context.assets.open(assetName).close()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isTraditionalChinese(context: Context): Boolean {
        val saved = SettingsStore(context).loadTranslationTargetLanguage()
        return if (saved.isNullOrBlank()) promptLocaleVariant(context) == HANT_VARIANT
        else translationTargetKey(context) == "zh_hant"
    }

    private fun promptLocaleVariant(context: Context): PromptLocaleVariant {
        val locale = runCatching {
            context.resources.configuration.locales[0]
        }.getOrNull() ?: Locale.getDefault()
        val normalizedLanguage = locale.language.lowercase(Locale.ROOT)
        return when {
            isTraditionalChineseLocale(locale) -> HANT_VARIANT
            normalizedLanguage == "ru" -> RU_VARIANT
            normalizedLanguage == "pt" -> PT_BR_VARIANT
            normalizedLanguage == "en" -> EN_VARIANT
            else -> DEFAULT_VARIANT
        }
    }

    private fun isTraditionalChineseLocale(locale: Locale): Boolean {
        val script = locale.script.orEmpty()
        return script.equals("Hant", ignoreCase = true) ||
            locale.country.uppercase(Locale.US) in TRADITIONAL_CHINESE_REGIONS
    }

    private fun String.toVariantName(suffix: String): String {
        val dotIndex = lastIndexOf('.')
        if (dotIndex <= 0) return this
        return substring(0, dotIndex) + suffix + substring(dotIndex)
    }

    private val DEFAULT_VARIANT = PromptLocaleVariant(
        key = "zh_hans",
        suffix = "",
        targetLabelRes = R.string.language_simplified_chinese
    )
    private val HANT_VARIANT = PromptLocaleVariant(
        key = "zh_hant",
        suffix = "",
        targetLabelRes = R.string.language_traditional_chinese
    )
    private val EN_VARIANT = PromptLocaleVariant(
        key = "en",
        suffix = "_en",
        targetLabelRes = R.string.language_english
    )
    private val RU_VARIANT = PromptLocaleVariant(
        key = "ru",
        suffix = "_en",
        targetLabelRes = R.string.language_russian
    )
    private val PT_BR_VARIANT = PromptLocaleVariant(
        key = "pt_br",
        suffix = "_en",
        targetLabelRes = R.string.language_portuguese_brazil
    )
    private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")
}
