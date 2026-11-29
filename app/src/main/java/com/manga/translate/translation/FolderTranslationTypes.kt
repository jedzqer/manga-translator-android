package com.manga.translate.translation

import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.PageOcrResult
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationResult
import com.manga.translate.model.deriveStatus
import java.io.File

internal const val STANDARD_PROMPT_ASSET = "prompts/llm_prompts.json"

internal data class PageExecutionSummary(
        val hasFailures: Boolean,
        val failedCount: Int
)

internal sealed interface PageTranslationExecutionResult {
    data class Replace(val result: TranslationResult) : PageTranslationExecutionResult
    data class Refill(val changes: PendingBubbleChanges) : PageTranslationExecutionResult
    data class Preserve(val skipped: Boolean = false) : PageTranslationExecutionResult
    data class SkipIfAbsent(val result: TranslationResult) : PageTranslationExecutionResult
    data object Failed : PageTranslationExecutionResult
}

internal data class PendingBubbleChanges(
    val additions: Map<Int, BubbleTranslation>,
    val removedIds: Set<Int>
)

internal fun TranslationResult.canRefillPendingBubbles(): Boolean =
    metadata.status == PageTranslationStatus.PARTIAL ||
        (metadata.status == PageTranslationStatus.FAILED && deriveStatus() == PageTranslationStatus.PARTIAL)

internal data class PreparedStandardPage(
        val image: File,
        val ocrResult: PageOcrResult?
)

internal data class PipelinedStandardPage(
        val image: File,
        val ocrResult: PageOcrResult?,
        val preparationFailed: Boolean = false
)

