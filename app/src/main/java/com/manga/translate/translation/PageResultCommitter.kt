package com.manga.translate.translation

import com.manga.translate.storage.PageProgressStatus
import com.manga.translate.storage.TranslationProgressStore
import java.io.File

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
        val status = when (execution) {
            is PageTranslationExecutionResult.Replace -> {
                translationPipeline.saveResult(image, execution.result)
                PageProgressStatus.SAVED
            }
            is PageTranslationExecutionResult.Refill -> {
                if (translationPipeline.mergePendingResult(image, execution.changes) == null) {
                    PageProgressStatus.FAILED
                } else {
                    PageProgressStatus.SAVED
                }
            }
            is PageTranslationExecutionResult.Preserve ->
                if (execution.skipped) PageProgressStatus.SKIPPED else PageProgressStatus.SAVED
            is PageTranslationExecutionResult.SkipIfAbsent -> {
                if (translationPipeline.saveResultIfAbsent(image, execution.result)) refreshImages(folder)
                if (shouldAbort()) {
                    recordFailure(folder, image, errorMessage)
                    return true
                }
                PageProgressStatus.SKIPPED
            }
            PageTranslationExecutionResult.Failed, null -> PageProgressStatus.FAILED
        }
        if (status == PageProgressStatus.FAILED) recordFailure(folder, image, errorMessage)
        else progressStore.update(folder, image.name, status)
        return status == PageProgressStatus.FAILED
    }

    suspend fun recordFailure(folder: File, image: File, errorMessage: String?) {
        progressStore.update(folder, image.name, PageProgressStatus.FAILED, errorMessage)
    }
}
