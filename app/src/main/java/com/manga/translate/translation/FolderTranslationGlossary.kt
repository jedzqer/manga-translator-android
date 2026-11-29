package com.manga.translate.translation

import com.manga.translate.model.PageOcrResult
import com.manga.translate.network.LlmClient
import com.manga.translate.network.LlmResponseException
import com.manga.translate.platform.AppLogger
import com.manga.translate.storage.ExtractStateStore
import com.manga.translate.storage.GlossaryStore
import com.manga.translate.storage.SynopsisStore
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns folder-scoped glossary and extraction state for the lifetime of a task. */
internal class FolderTranslationGlossary(
    private val glossaryStore: GlossaryStore,
    private val extractStateStore: ExtractStateStore,
    private val llmClient: LlmClient,
    private val synopsisStore: SynopsisStore = SynopsisStore(),
    private val targetKeyProvider: () -> String
) {
    private val translationTargetKey: String get() = targetKeyProvider()

    fun loadScopedGlossary(folder: File): MutableMap<String, String> {
        return glossaryStore.load(folder, translationTargetKey).toMutableMap()
    }

    // 词条增量在对应页面落盘前提交。
    private val glossaryWriter = GlossaryWriteCoalescer(
        glossaryStore = glossaryStore,
        targetKeyProvider = { translationTargetKey },
        throttleMillis = 0L
    )

    suspend fun saveScopedGlossary(
        folder: File,
        glossary: MutableMap<String, String>,
        additions: Map<String, String>
    ) {
        val committed = glossaryWriter.submit(folder, additions) ?: return
        glossary.clear()
        glossary.putAll(committed)
    }

    /** Lands any coalesced glossary write still pending. Survives cancellation. */
    suspend fun flushPendingGlossary() {
        withContext(NonCancellable) {
            try {
                glossaryWriter.flushAll()
            } catch (e: Exception) {
                AppLogger.log("Library", "Failed to flush glossary", e)
            }
        }
    }

    fun loadScopedExtractState(folder: File): MutableSet<String> {
        return extractStateStore.load(folder, translationTargetKey)
    }

    suspend fun <T> withSynopsis(folder: File, action: suspend () -> T): T =
        synopsisStore.withUpdate(folder, translationTargetKey) { initial, save ->
            withContext(FullTranslationSynopsis(initial) { snapshot, _ -> save(snapshot) }) { action() }
        }

    fun saveScopedExtractState(folder: File, extracted: Set<String>) {
        extractStateStore.save(folder, extracted, translationTargetKey)
    }

    suspend fun flush(folder: File) = glossaryWriter.flush(folder)

    suspend fun snapshot(glossary: MutableMap<String, String>, mutex: Mutex): Map<String, String> =
        mutex.withLock { LinkedHashMap(glossary) }

    /** Complete extraction for every chunk before recording the window as extracted. */
    suspend fun extractWindow(
        folder: File,
        pages: List<PageOcrResult>,
        glossary: MutableMap<String, String>,
        extractState: MutableSet<String>,
        shouldSkip: (PageOcrResult) -> Boolean,
        onProgress: suspend (String) -> Unit,
        onInvalidResponse: suspend (String) -> Boolean
    ): Boolean {
        val glossaryPages = pages.filterNot(shouldSkip)
        var extractionComplete = true
        var hadModelError = false
        val glossaryImage = glossaryPages.firstOrNull()?.imageFile?.name.orEmpty()
        val units = glossaryPageUnits(glossaryPages)
        currentCoroutineContext().ensureActive()
        onProgress(glossaryImage)
        while (units.isNotEmpty()) {
            try {
                val extracted = llmClient.extractGlossaryPages(units, glossary,
                    "prompts/llm_prompts_abstract.json") { additions ->
                    saveScopedGlossary(folder, glossary, additions)
                }
                if (extracted == null) extractionComplete = false
                break
            } catch (e: LlmResponseException) {
                AppLogger.log("Library", "Full-page glossary response invalid", e)
                if (onInvalidResponse(e.responseContent)) {
                    extractionComplete = false
                    hadModelError = true
                    break
                }
            }
        }
        // Only complete windows are marked extracted. Successful additions survive later failure.
        if (extractionComplete && glossaryPages.isNotEmpty()) {
            glossaryPages.forEach { extractState.add(it.imageFile.name) }
            saveScopedExtractState(folder, extractState)
        }
        return hadModelError
    }

    /** Serializes glossary commits and publishes the persisted snapshot to the task. */
    suspend fun mergeGlossary(
        glossary: MutableMap<String, String>,
        additions: Map<String, String>,
        glossaryMutex: Mutex,
        folder: File
    ) {
        if (additions.isEmpty()) return
        glossaryMutex.withLock {
            saveScopedGlossary(folder, glossary, additions)
        }
    }

}
