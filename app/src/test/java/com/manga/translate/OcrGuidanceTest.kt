package com.manga.translate

import android.content.Context
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.di.appContainer
import com.manga.translate.model.OcrBubble
import com.manga.translate.model.OcrMetadata
import com.manga.translate.model.PageOcrResult
import com.manga.translate.model.TranslationLanguage.*
import com.manga.translate.ocr.*
import com.manga.translate.settings.OcrApiSettings
import com.manga.translate.translation.cachedLanguageSample
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OcrGuidanceTest {
    private val local = OcrApiSettings(true, "", "", "", 30)
    private val japanese = listOf("明日はどこへ行きますか", "あなたのことが知りたい", "それではまた会いましょう")
    private val korean = listOf("어디에 가고 있습니까", "오늘은 날씨가 좋습니다", "다음에 다시 만나요")

    @Test fun unsupportedOcrNeverOffersVlForFullTranslationOrUnknownVision() {
        val capabilities = OcrCapabilities(local, true)
        assertEquals(OcrRoute.UNSUPPORTED, capabilities.route(RU_TO_ZH, true, full = true))
        assertEquals(OcrRoute.NEED_API_OR_VL, capabilities.route(RU_TO_ZH, false))
        assertEquals(OcrRoute.VL, capabilities.route(RU_TO_ZH, true))
        assertEquals(OcrRoute.KOREAN, capabilities.route(KO_TO_ZH, false))
        assertEquals(OcrRoute.LOCAL, capabilities.route(JA_TO_ZH, false))
        assertEquals(OcrRoute.UNSUPPORTED, OcrCapabilities(local, false).route(RU_TO_ZH, false))
        assertEquals(OcrRoute.MISSING_VL, OcrCapabilities(local, false).route(EN_TO_ZH, true))
    }

    @Test fun readerManualOptInIsLimitedToManualBoxes() {
        val configured = local.copy(manualBubblesUseApi = true, apiUrl = "http://127.0.0.1", apiKey = "test", modelName = "ocr")
        val caps = OcrCapabilities(configured, false)
        assertEquals(OcrRoute.API, caps.refillRoute(RU_TO_ZH, manualOnly = true))
        assertEquals(OcrRoute.UNSUPPORTED, caps.refillRoute(RU_TO_ZH, manualOnly = false))
        assertEquals(OcrRoute.UNSUPPORTED, OcrCapabilities(local, false).refillRoute(RU_TO_ZH, manualOnly = true))
        assertEquals(OcrRoute.MISSING_API, OcrCapabilities(local.copy(manualBubblesUseApi = true), false)
            .refillRoute(RU_TO_ZH, manualOnly = true))
    }

    @Test fun requireConfiguredApiAndConfirmSupplementaryUploads() {
        val remote = local.copy(useLocalOcr = false)
        assertEquals(OcrRoute.MISSING_API, OcrCapabilities(remote, true).route(RU_TO_ZH, false))
        val valid = remote.copy(apiUrl = "https://example.test", apiKey = "key", modelName = "m")
        assertEquals(OcrRoute.API, OcrCapabilities(valid, false).route(RU_TO_ZH, false))
        val mixed = OcrCapabilities(valid.copy(useLocalOcr = true, apiSupplementEnabled = true), false)
        assertTrue(mixed.route(EN_TO_ZH, false).uploads)
        assertFalse(OcrCapabilities(local.copy(apiSupplementEnabled = true), false).route(EN_TO_ZH, false).available)
    }

    @Test fun requireStrongScriptEvidenceAndNeverSwitchBasedOnCyrillicAlone() {
        assertEquals(LanguageHint.JAPANESE, languageHint(japanese.asSequence(), KO_TO_ZH))
        assertEquals(LanguageHint.KOREAN, languageHint(korean.asSequence(), EN_TO_ZH))
        assertNull(languageHint(japanese.asSequence(), JA_TO_ZH))
        assertNull(languageHint((japanese + korean).asSequence(), EN_TO_ZH))
        assertNull(languageHint(japanese.take(2).asSequence(), EN_TO_ZH))
        assertNull(languageHint((japanese + "�").asSequence(), EN_TO_ZH))
        assertNull(languageHint(emptySequence(), JA_TO_ZH))
        assertNull(languageHint(sequenceOf("今日は何曜日ですか", "明日は晴れますか", "English and French"), EN_TO_ZH))
        assertNull(languageHint(sequenceOf("明天可能晴天也可能下雨", "希望大家都平平安安", "一起出去看電影怎麼樣"), EN_TO_ZH))
        assertNull(languageHint(sequenceOf("Bonjour madame", "Do you want a book", "Comment allez-vous"), EN_TO_ZH))
        assertNull(languageHint(sequenceOf("ドン！", "あああああ", "12345", "バン！！"), EN_TO_ZH))
        val ru = sequenceOf("Доброе утро", "Привет мир", "всё хорошо")
        assertEquals(LanguageHint.CYRILLIC, languageHint(ru, JA_TO_ZH))
        assertNull(LanguageHint.CYRILLIC.language)
    }

    @Test fun evidenceSurvivesSuccessfulOcrCacheCleanupWithoutKeepingText() {
        val evidence = LanguageEvidence()
        japanese.forEach { evidence.include(sequenceOf(it), EN_TO_ZH) }
        assertEquals(LanguageHint.JAPANESE, evidence.suggest(EN_TO_ZH))
        assertNull(evidence.suggest(KO_TO_ZH))
        evidence.include(korean.asSequence(), EN_TO_ZH)
        assertNull(evidence.suggest(EN_TO_ZH))
    }

    @Test fun sampleAppearsAfterFirstRecognitionAndOnlyForMatchingMetadata() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("ocr-hint", ".jpg", context.cacheDir)
        val store = context.appContainer.ocrStore
        try {
            assertTrue(context.cachedLanguageSample(file, EN_TO_ZH, local, false).isEmpty())
            assertFalse(store.ocrFileFor(file).exists())
            val mode = "local_ppocrv6_small_rec|det_full_yolo26nseg1472_paddle_blocks_v3|bubbles_and_text"
            val metadata = OcrMetadata(file.lastModified(), file.length(), mode, EN_TO_ZH.name, "local:$mode")
            store.save(file, PageOcrResult(file, 200, 200, japanese.mapIndexed { index, text ->
                OcrBubble(index, RectF(1f, 2f, 10f, 10f), text)
            }, mode, metadata))
            val sample = context.cachedLanguageSample(file, EN_TO_ZH, local, false)
            assertEquals(LanguageHint.JAPANESE, languageHint(sample.asSequence(), EN_TO_ZH))
            assertTrue(context.cachedLanguageSample(file, EN_TO_ZH, local, true).isEmpty())
            assertTrue(context.cachedLanguageSample(file, JA_TO_ZH, local, false).isEmpty())
            file.appendText("change")
            assertTrue(context.cachedLanguageSample(file, EN_TO_ZH, local, false).isEmpty())
        } finally {
            store.ocrFileFor(file).delete()
            file.delete()
        }
    }
}
