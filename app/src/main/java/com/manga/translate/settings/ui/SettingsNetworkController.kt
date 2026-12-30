package com.manga.translate.settings.ui

import com.manga.translate.app.UpdateChecker
import com.manga.translate.app.UpdateInfo
import com.manga.translate.network.LlmClient
import com.manga.translate.network.LlmBubbleTranslationRequestItem
import com.manga.translate.network.PayloadBuilder
import com.manga.translate.settings.ApiSettings
import com.manga.translate.network.TextAttemptBudget
import kotlinx.coroutines.withContext

/**
 * Network-facing operations for the settings UI: short translation tests and update checks.
 *
 * Keeps all network calls out of [SettingsFragment] and the dialog classes so
 * the UI layer only orchestrates dialogs and delegates the actual requests to
 * [LlmClient] / [UpdateChecker].
 */
internal class SettingsNetworkController(
    private val llmClient: LlmClient
) {
    /** Single explicit attempt. No library, OCR, glossary, fallback selection or translation writes. */
    suspend fun testTranslation(api: ApiSettings) {
        require(api.isValid())
        val response = withContext(TextAttemptBudget(1)) {
            llmClient.translateBubbleItems(
                items = listOf(LlmBubbleTranslationRequestItem(1, "Hello!")),
                glossary = emptyMap(), promptAsset = PayloadBuilder.PROMPT_CONFIG_ASSET,
                requestTimeoutMs = 30_000, retryCount = 1, apiSettings = api, glossaryProcessingEnabled = false
            )
        }
        val item = response?.items?.singleOrNull()
        check(item != null && item.id == 1 && item.translation.isNotBlank())
    }

    suspend fun fetchUpdateInfo(
        timeoutMs: Int,
        includePreview: Boolean,
        languageKey: String
    ): UpdateInfo? = UpdateChecker.fetchUpdateInfo(
        timeoutMs = timeoutMs,
        includePreview = includePreview,
        languageKey = languageKey
    )
}
