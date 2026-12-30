package com.manga.translate.translation

import com.manga.translate.model.PageOcrResult
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.network.LlmErrorCode
import com.manga.translate.network.LlmRequestException
import com.manga.translate.platform.AppLogger
import com.manga.translate.settings.SettingsStore
import com.manga.translate.storage.PageProgressStatus
import com.manga.translate.storage.TranslationProgressStore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

/** Schedules bounded AI requests, commits page results, and records failures. */
internal class FolderTranslationScheduler(
    private val translationPipeline: TranslationPipeline,
    private val settingsStore: SettingsStore,
    private val progressStore: TranslationProgressStore,
    private val ocrPreparation: FolderOcrPreparation,
    private val pageExecutor: FolderPageTranslationExecutor,
    private val glossaryLifecycle: FolderTranslationGlossary
) {
    private val resultCommitter = PageResultCommitter(translationPipeline, progressStore, pageExecutor::refreshImages)

    suspend fun executePreparedStandardPages(
        pages: List<File>,
        preparedPages: List<PreparedStandardPage?>,
        folder: File,
        force: Boolean,
        glossaryProcessingEnabled: Boolean,
        useVlDirectTranslate: Boolean,
        fullVisual: Boolean = false,
        language: TranslationLanguage,
        onlyTranslateBubbles: Boolean = false,
        glossary: MutableMap<String, String>,
        glossaryMutex: Mutex,
        onCountUpdated: suspend (processedCount: Int, failedCount: Int) -> Unit
    ): PageExecutionSummary {
        if (settingsStore.loadTranslationBatchPages() > 1) {
            return executeMergedPages(
                pages = pages,
                preparedPages = preparedPages,
                folder = folder,
                force = force,
                glossaryProcessingEnabled = glossaryProcessingEnabled,
                promptAsset = STANDARD_PROMPT_ASSET,
                mode = TranslationMetadata.MODE_STANDARD,
                language = language,
                glossary = glossary,
                glossaryMutex = glossaryMutex,
                onCountUpdated = onCountUpdated,
                fullVisual = fullVisual,
                useVlDirectTranslate = useVlDirectTranslate
            ) { image, page, semaphore, requestException ->
                if (useVlDirectTranslate) pageExecutor.executeGuardedTranslation(
                    apiSemaphore = semaphore,
                    execute = {
                        requestException.get()?.let { throw it }
                        pageExecutor.executeVlPageTranslation(
                            image, language, glossary, glossaryMutex, folder,
                            glossaryProcessingEnabled, force, fullVisual
                        )
                    },
                    onSkipPage = { PageTranslationExecutionResult.Preserve(skipped = true) },
                    shouldAbort = { requestException.get() != null }
                ) else pageExecutor.executeStandardPageWithModelErrorResolution(
                    semaphore, folder, image, page, force, glossaryProcessingEnabled,
                    language, onlyTranslateBubbles, glossary, glossaryMutex,
                    shouldAbort = { requestException.get() != null }
                )
            }
        }
        val maxConcurrency = settingsStore.loadMaxConcurrency()
        val apiSemaphore = Semaphore(maxConcurrency)
        val processedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val progressUpdateMutex = Mutex()
        val hasFailures = AtomicBoolean(false)
        val requestFailed = AtomicBoolean(false)
        val requestException = AtomicReference<LlmRequestException?>(null)

        supervisorScope {
            suspend fun reportPageProcessed(failed: Boolean) {
                progressUpdateMutex.withLock {
                    if (failed) {
                        failedCount.incrementAndGet()
                    }
                    onCountUpdated(processedCount.incrementAndGet(), failedCount.get())
                }
            }

            pages.forEachScheduled(maxConcurrency, useVlDirectTranslate) { index, image ->
                val prepared = preparedPages.getOrNull(index)
                currentCoroutineContext().ensureActive()

                if (prepared == null) {
                    hasFailures.set(true)
                    resultCommitter.recordFailure(folder, image, null)
                    reportPageProcessed(failed = true)
                    return@forEachScheduled
                }
                if (prepared.ocrResult != null) {
                    progressStore.update(folder, image.name, PageProgressStatus.OCR_DONE)
                }

                if (requestFailed.get()) {
                    markPageAborted(folder, image, hasFailures, requestException)
                    reportPageProcessed(failed = true)
                    return@forEachScheduled
                }
                progressStore.update(folder, image.name, PageProgressStatus.PENDING)
                if (requestFailed.get()) {
                    markPageAborted(folder, image, hasFailures, requestException)
                    reportPageProcessed(failed = true)
                    return@forEachScheduled
                }
                var failureMessage: String? = null
                val execution = try {
                    if (useVlDirectTranslate) {
                        // VL errors must reach the shared model-error dialog instead of
                        // being converted into a silent failed page.
                        pageExecutor.executeGuardedTranslation(
                            apiSemaphore = apiSemaphore,
                            execute = {
                                requestException.get()?.let { throw it }
                                pageExecutor.executeVlPageTranslation(
                                    image, language, glossary, glossaryMutex, folder,
                                    glossaryProcessingEnabled, force, fullVisual
                                )
                            },
                            onSkipPage = { PageTranslationExecutionResult.Preserve(skipped = true) },
                            shouldAbort = { requestException.get() != null }
                        )
                    } else {
                        pageExecutor.executeStandardPageWithModelErrorResolution(
                            apiSemaphore = apiSemaphore,
                            folder = folder,
                            image = image,
                            page = prepared.ocrResult,
                            force = force,
                            glossaryProcessingEnabled = glossaryProcessingEnabled,
                            language = language,
                            onlyTranslateBubbles = onlyTranslateBubbles,
                            glossary = glossary,
                            glossaryMutex = glossaryMutex,
                            shouldAbort = { requestException.get() != null }
                        )
                    }
                } catch (e: LlmRequestException) {
                    requestException.compareAndSet(null, e)
                    requestFailed.set(true)
                    AppLogger.log("Library", "Translation aborted for ${image.name}", e)
                    failureMessage = e.message
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.log("Library", "Translation failed for ${image.name}", e)
                    failureMessage = e.message
                    null
                }
                val pageFailed = resultCommitter.commit(
                    folder, image, abortSafeExecution(execution, requestException.get() != null),
                    failureMessage ?: requestException.get()?.message,
                    shouldAbort = { requestException.get() != null }
                )
                if (pageFailed) {
                    hasFailures.set(true)
                }
                reportPageProcessed(pageFailed)
            }
        }
        requestException.get()?.let { throw it }
        return PageExecutionSummary(
            hasFailures = hasFailures.get(),
            failedCount = failedCount.get()
        )
    }

    suspend fun executeConcurrentFullPages(
        pages: List<PreparedStandardPage>,
        folder: File,
        force: Boolean,
        promptAsset: String,
        language: TranslationLanguage,
        glossary: MutableMap<String, String>,
        glossaryMutex: Mutex,
        onCountUpdated: suspend (processedCount: Int, failedCount: Int) -> Unit
    ): PageExecutionSummary {
        if (settingsStore.loadTranslationBatchPages() > 1) {
            return executeMergedPages(
                pages = pages.map { it.image },
                preparedPages = pages,
                folder = folder,
                force = force,
                glossaryProcessingEnabled = true,
                promptAsset = promptAsset,
                mode = TranslationMetadata.MODE_FULL_PAGE,
                language = language,
                glossary = glossary,
                glossaryMutex = glossaryMutex,
                onCountUpdated = onCountUpdated
            ) { image, page, semaphore, requestException ->
                pageExecutor.executeFullPageWithModelErrorResolution(
                    semaphore, folder, image, page, force, promptAsset, language,
                    glossary, glossaryMutex,
                    shouldAbort = { requestException.get() != null }
                )
            }
        }
        val maxConcurrency = settingsStore.loadMaxConcurrency()
        val semaphore = Semaphore(maxConcurrency)
        val processedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val progressUpdateMutex = Mutex()
        val hasFailures = AtomicBoolean(false)
        val requestFailed = AtomicBoolean(false)
        val requestException = AtomicReference<LlmRequestException?>(null)
        onCountUpdated(0, 0)
        supervisorScope {
            suspend fun reportPageProcessed(failed: Boolean) {
                progressUpdateMutex.withLock {
                    if (failed) {
                        failedCount.incrementAndGet()
                    }
                    onCountUpdated(processedCount.incrementAndGet(), failedCount.get())
                }
            }

            pages.forEachBounded(maxConcurrency) { _, prepared ->
                val image = prepared.image
                currentCoroutineContext().ensureActive()
                if (requestFailed.get()) {
                    markPageAborted(folder, image, hasFailures, requestException)
                    reportPageProcessed(failed = true)
                    return@forEachBounded
                }
                progressStore.update(folder, image.name, PageProgressStatus.PENDING)
                if (requestFailed.get()) {
                    markPageAborted(folder, image, hasFailures, requestException)
                    reportPageProcessed(failed = true)
                    return@forEachBounded
                }
                var failureMessage: String? = null
                val execution = try {
                    pageExecutor.executeFullPageWithModelErrorResolution(
                        apiSemaphore = semaphore,
                        folder = folder,
                        image = image,
                        page = prepared.ocrResult,
                        force = force,
                        promptAsset = promptAsset,
                        language = language,
                        glossary = glossary,
                        glossaryMutex = glossaryMutex,
                        shouldAbort = { requestException.get() != null }
                    )
                } catch (e: LlmRequestException) {
                    requestException.compareAndSet(null, e)
                    requestFailed.set(true)
                    AppLogger.log("Library", "Full-page translation aborted for ${image.name}", e)
                    failureMessage = e.message
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.log("Library", "Full-page translation failed for ${image.name}", e)
                    failureMessage = e.message
                    null
                }
                val pageFailed = resultCommitter.commit(
                    folder, image, abortSafeExecution(execution, requestException.get() != null),
                    failureMessage ?: requestException.get()?.message,
                    shouldAbort = { requestException.get() != null }
                )
                if (pageFailed) {
                    hasFailures.set(true)
                }
                reportPageProcessed(pageFailed)
            }
        }
        requestException.get()?.let { throw it }
        return PageExecutionSummary(
            hasFailures = hasFailures.get(),
            failedCount = failedCount.get()
        )
    }

    suspend fun executeMergedPages(
        pages: List<File>,
        preparedPages: List<PreparedStandardPage?>,
        folder: File,
        force: Boolean,
        glossaryProcessingEnabled: Boolean,
        promptAsset: String,
        mode: String,
        language: TranslationLanguage,
        glossary: MutableMap<String, String>,
        glossaryMutex: Mutex,
        onCountUpdated: suspend (processedCount: Int, failedCount: Int) -> Unit,
        requestException: AtomicReference<LlmRequestException?> = AtomicReference(null),
        useVlDirectTranslate: Boolean = false,
        fullVisual: Boolean = false,
        executeSinglePage: suspend (File, PageOcrResult?, Semaphore, AtomicReference<LlmRequestException?>) -> PageTranslationExecutionResult
    ): PageExecutionSummary {
        val semaphore = Semaphore(settingsStore.loadMaxConcurrency())
        val progressMutex = Mutex()
        var processedCount = 0
        var failedCount = 0
        val batchSize = settingsStore.loadTranslationBatchPages(useVlDirectTranslate)
        val batchable = pages.indices.map { index ->
            val partial = !force && ocrPreparation.hasRefillablePartialTranslation(
                pages[index]
            )
            if (useVlDirectTranslate) {
                preparedPages.getOrNull(index) != null && (force || translationPipeline.loadAnyTranslation(pages[index]) == null)
            } else preparedPages.getOrNull(index)?.ocrResult != null && !partial
        }
        val groups = buildPageTranslationBatches(batchable, batchSize)
        onCountUpdated(0, 0)
        supervisorScope {
            groups.forEachScheduled(settingsStore.loadMaxConcurrency(), useVlDirectTranslate) { _, indices ->
                var failureMessage: String? = null
                val executions = try {
                    currentCoroutineContext().ensureActive()
                    requestException.get()?.let { throw it }
                    indices.forEach { index ->
                        progressStore.update(folder, pages[index].name, PageProgressStatus.PENDING)
                    }
                    if (indices.size == 1) {
                        val index = indices.single()
                        val prepared = preparedPages.getOrNull(index)
                        listOf(
                            if (prepared == null) PageTranslationExecutionResult.Failed else
                                executeSinglePage(pages[index], prepared.ocrResult, semaphore, requestException)
                        )
                    } else if (useVlDirectTranslate) {
                        var skippedByUser = false
                        val outcomes = pageExecutor.executeGuardedTranslation<List<FolderVlTranslateOutcome>?>(
                            apiSemaphore = semaphore,
                            execute = {
                                requestException.get()?.let { throw it }
                                val snapshot = glossaryLifecycle.snapshot(glossary, glossaryMutex)
                                translationPipeline.translateImagesWithVl(
                                    indices.map { pages[it] }, language, snapshot, glossaryProcessingEnabled, fullVisual
                                )
                            },
                            onSkipPage = {
                                skippedByUser = true
                                null
                            },
                            shouldAbort = { requestException.get() != null }
                        )
                        if (outcomes != null && glossaryProcessingEnabled) {
                            outcomes.forEach { glossaryLifecycle.mergeGlossary(glossary, it.glossaryUsed, glossaryMutex, folder) }
                        }
                        indices.indices.map { position ->
                            if (skippedByUser) {
                                PageTranslationExecutionResult.Preserve(skipped = true)
                            } else {
                                val outcome = outcomes?.getOrNull(position)
                                if (outcome?.timedOut == true) throw LlmRequestException(LlmErrorCode.Timeout, pages[indices[position]].name)
                                if (outcome?.requiresVlModel == true) throw LlmRequestException(LlmErrorCode.VlModelRequired, pages[indices[position]].name)
                                outcome?.result?.let { PageTranslationExecutionResult.Replace(it) }
                                    ?: PageTranslationExecutionResult.Failed
                            }
                        }
                    } else {
                        val batch = indices.map { requireNotNull(preparedPages[it]?.ocrResult) }
                        pageExecutor.executeGuardedTranslation(
                            apiSemaphore = semaphore,
                            execute = {
                                requestException.get()?.let { throw it }
                                val snapshot = glossaryLifecycle.snapshot(glossary, glossaryMutex)
                                val outcomes = translationPipeline.translatePagesWithGlossary(
                                    batch, snapshot, promptAsset, language, mode, glossaryProcessingEnabled
                                )
                                if (outcomes != null && glossaryProcessingEnabled) {
                                    glossaryLifecycle.mergeGlossary(
                                        glossary, outcomes.first().glossaryUsed, glossaryMutex, folder
                                    )
                                }
                                batch.indices.map { index ->
                                    outcomes?.get(index)?.result?.let { PageTranslationExecutionResult.Replace(it) }
                                        ?: PageTranslationExecutionResult.Failed
                                }
                            },
                            onSkipPage = {
                                batch.map { page -> pageExecutor.skipImage(page, mode, promptAsset, language) }
                            },
                            shouldAbort = { requestException.get() != null }
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    if (error is LlmRequestException) requestException.compareAndSet(null, error)
                    failureMessage = error.message
                    AppLogger.log("Library", "Merged page translation failed", error)
                    emptyList()
                }
                indices.forEachIndexed { position, index ->
                    currentCoroutineContext().ensureActive()
                    val image = pages[index]
                    val execution = executions.getOrNull(position)
                    // An abort may arrive after a skip result was prepared but before
                    // it is committed; record that page as failed instead of SKIPPED.
                    val committable = abortSafeExecution(execution, requestException.get() != null)
                    val failed = resultCommitter.commit(
                        folder, image, committable, failureMessage,
                        shouldAbort = { requestException.get() != null }
                    )
                    progressMutex.withLock {
                        if (failed) failedCount++
                        onCountUpdated(++processedCount, failedCount)
                    }
                }
            }
        }
        requestException.get()?.let { throw it }
        return PageExecutionSummary(hasFailures = failedCount > 0, failedCount = failedCount)
    }

    suspend fun recordPageFailure(folder: File, image: File, errorMessage: String?) {
        resultCommitter.recordFailure(folder, image, errorMessage)
    }

    suspend fun commitPageResult(
        folder: File,
        image: File,
        execution: PageTranslationExecutionResult?,
        errorMessage: String?,
        shouldAbort: () -> Boolean = { false }
    ): Boolean {
        val committable = abortSafeExecution(execution, shouldAbort())
        return resultCommitter.commit(folder, image, committable, errorMessage, shouldAbort)
    }

    /** An abort must not persist a page as skipped; report it as failed instead. */
    private fun abortSafeExecution(
        execution: PageTranslationExecutionResult?,
        aborted: Boolean
    ): PageTranslationExecutionResult? {
        if (!aborted) return execution
        return when {
            execution is PageTranslationExecutionResult.SkipIfAbsent -> null
            execution is PageTranslationExecutionResult.Preserve && execution.skipped -> null
            else -> execution
        }
    }

    suspend fun markPageAborted(
        folder: File,
        image: File,
        hasFailures: AtomicBoolean,
        requestException: AtomicReference<LlmRequestException?>
    ) {
        hasFailures.set(true)
        recordPageFailure(folder, image, requestException.get()?.message)
    }

    /**
     * Lands the throttled progress and glossary state for a finished folder.
     *
     * Called at every folder-completion site, so a batch or collection task
     * persists each chapter as it finishes instead of deferring every folder's
     * writes to task teardown.
     */
    suspend fun finalizeFolderProgress(folder: File, failed: Boolean) {
        glossaryLifecycle.flush(folder)
        if (failed) {
            progressStore.flush(folder)
            return
        }
        val progress = progressStore.load(folder)
        val keep = progress.values.any {
            it.status == PageProgressStatus.SKIPPED || it.status == PageProgressStatus.FAILED
        }
        if (keep) {
            progressStore.flush(folder)
        } else {
            progressStore.clear(folder)
        }
    }


}

// Pipelined text batches already hold a permit. Webtoon and full translation stop at window boundaries.
private suspend fun <T> List<T>.forEachScheduled(
    concurrency: Int, vl: Boolean, action: suspend (Int, T) -> Unit
) = forEachBounded(concurrency) { index, item ->
    if (vl) translationUnit { action(index, item) } else action(index, item)
}
