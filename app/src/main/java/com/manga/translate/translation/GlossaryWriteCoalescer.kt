package com.manga.translate.translation

import com.manga.translate.storage.GlossaryStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class GlossaryWriteCoalescer(
    private val glossaryStore: GlossaryStore,
    private val targetKeyProvider: () -> String,
    private val throttleMillis: Long = DEFAULT_THROTTLE_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class ScopeKey(val folderPath: String, val targetKey: String)

    private class ScopeState {
        val mutex = Mutex()
        val pending = linkedMapOf<String, String>()
        var lastWriteAt = 0L
    }

    private val states = ConcurrentHashMap<ScopeKey, ScopeState>()

    private fun scopeKey(folder: File): ScopeKey = ScopeKey(
        folder.absolutePath,
        targetKeyProvider().trim().lowercase()
    )

    private fun stateFor(key: ScopeKey): ScopeState =
        states.computeIfAbsent(key) { ScopeState() }

    /** Queues throttled additions; use flush to persist them, or throttleMillis = 0 for write-through. */
    suspend fun submit(folder: File, additions: Map<String, String>): Map<String, String>? {
        if (additions.isEmpty()) return null
        val key = scopeKey(folder)
        val state = stateFor(key)
        return state.mutex.withLock {
            additions.forEach { (entry, translation) ->
                if (entry.isNotBlank() && translation.isNotBlank()) state.pending.putIfAbsent(entry, translation)
            }
            if (clock() - state.lastWriteAt >= throttleMillis) writeLocked(key, state) else null
        }
    }

    suspend fun writeNow(folder: File, snapshot: Map<String, String>) {
        val key = scopeKey(folder)
        val state = stateFor(key)
        state.mutex.withLock {
            state.pending.clear()
            state.pending.putAll(snapshot)
            writeLocked(key, state)
        }
    }

    suspend fun flush(folder: File) = flush(scopeKey(folder))

    private suspend fun flush(key: ScopeKey) {
        val state = states[key] ?: return
        state.mutex.withLock { writeLocked(key, state) }
    }

    suspend fun flushAll() {
        for (key in states.keys.toList()) flush(key)
    }

    private suspend fun writeLocked(key: ScopeKey, state: ScopeState): Map<String, String>? {
        if (state.pending.isEmpty()) return null
        val snapshot = withContext(Dispatchers.IO) {
            glossaryStore.mergeAdditions(File(key.folderPath), state.pending, key.targetKey)
        }
        state.pending.clear()
        state.lastWriteAt = clock()
        return snapshot
    }

    companion object { private const val DEFAULT_THROTTLE_MILLIS = 3_000L }
}
