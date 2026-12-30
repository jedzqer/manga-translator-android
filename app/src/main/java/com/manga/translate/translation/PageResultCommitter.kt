package com.manga.translate.translation

import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationResult
import com.manga.translate.storage.PageProgressStatus
import com.manga.translate.storage.TranslationProgressStore
import java.io.File
import kotlinx.coroutines.currentCoroutineContext

internal class RetranslationSnapshot(val ids: Map<File, Long>) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<RetranslationSnapshot>
}

internal class PageResultCommitter(
    private val translationPipeline: TranslationPipeline,
    private val progressStore: TranslationProgressStore,
    private val refreshImages: suspend (File) -> Unit
) {
    suspend fun commit(
        folder: File,
        image: File,
        execution: PageTranslationExecutionResult?,
        errorMessage: String?,
        shouldAbort: () -> Boolean = { false }
    ): Boolean {
        val recovery = currentCoroutineContext()[TranslationPause]?.recovery ?: Recovery.NORMAL
        val recovering = recovery != Recovery.NORMAL
        var written = false
        val status = when (execution) {
            is PageTranslationExecutionResult.Replace -> {
                if (recovering) {
                    written = translationPipeline.saveResultIfAbsent(image, execution.result)
                    val result = if (written) execution.result
                    else translationPipeline.inspectTranslation(image)
                    recoveryStatus(result)
                } else {
                    val expected = currentCoroutineContext()[RetranslationSnapshot]?.ids?.get(image)
                    written = translationPipeline.saveResponse(image, execution.result, expected)
                    if (written) PageProgressStatus.SAVED
                    else recoveryStatus(translationPipeline.inspectTranslation(image))
                }
            }
            is PageTranslationExecutionResult.Refill -> {
                val result = translationPipeline.mergePendingResult(image, execution.changes, recovering) { written = true }
                when {
                    recovering -> recoveryStatus(result)
                    result == null -> PageProgressStatus.FAILED
                    else -> PageProgressStatus.SAVED
                }
            }
            is PageTranslationExecutionResult.Preserve -> when {
                execution.skipped -> PageProgressStatus.SKIPPED
                recovering -> recoveryStatus(translationPipeline.inspectTranslation(image))
                else -> PageProgressStatus.SAVED
            }
            is PageTranslationExecutionResult.SkipIfAbsent -> {
                val saved = translationPipeline.saveResultIfAbsent(image, execution.result)
                if (saved) refreshImages(folder)
                if (shouldAbort()) {
                    recordFailure(folder, image, errorMessage)
                    return true
                }
                if (recovering && !saved) recoveryStatus(translationPipeline.inspectTranslation(image))
                else PageProgressStatus.SKIPPED
            }
            PageTranslationExecutionResult.Failed, null -> PageProgressStatus.FAILED
        }
        if (status == PageProgressStatus.FAILED) recordFailure(folder, image, errorMessage)
        else {
            currentCoroutineContext()[TaskOutcomes]?.record(image,
                if (written) TaskOutcomes.Outcome.SAVED else TaskOutcomes.Outcome.KEPT)
            progressStore.update(folder, image.name, status)
        }
        return status == PageProgressStatus.FAILED
    }

    private fun recoveryStatus(result: TranslationResult?): PageProgressStatus = when {
        result == null -> PageProgressStatus.FAILED
        result.metadata.isManual() -> PageProgressStatus.SAVED
        result.metadata.status == PageTranslationStatus.SKIPPED -> PageProgressStatus.SKIPPED
        result.metadata.status == PageTranslationStatus.SUCCESS -> PageProgressStatus.SAVED
        else -> PageProgressStatus.FAILED
    }

    suspend fun recordFailure(folder: File, image: File, errorMessage: String?) {
        currentCoroutineContext()[TaskOutcomes]?.record(image, TaskOutcomes.Outcome.FAILED)
        progressStore.update(folder, image.name, PageProgressStatus.FAILED, errorMessage)
    }
}
