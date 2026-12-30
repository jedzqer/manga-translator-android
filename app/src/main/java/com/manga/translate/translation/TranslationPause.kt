package com.manga.translate.translation

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class Recovery { NORMAL, FAILED, MISSING }

/** Shared by OCR producers and AI workers. No channel or semaphore permits held while waiting. */
internal class TranslationPause(
    val recovery: Recovery,
    private val onDrained: suspend (isCurrentPause: () -> Boolean) -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TranslationPause>

    private class Stop {
        val drained = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        val flush = Mutex()
        var flushed = false
    }
    private var stop: Stop? = null
    private var busy = 0

    @Synchronized fun pause() {
        if (stop == null) stop = Stop().also { if (busy == 0) it.drained.complete(Unit) }
    }

    @Synchronized fun resume() {
        val old = stop
        stop = null
        old?.resumed?.complete(Unit)
        old?.drained?.complete(Unit)
    }

    suspend fun enter() {
        while (true) {
            currentCoroutineContext().ensureActive()
            val blocked = synchronized(this) { stop ?: run { busy++; return } }
            blocked.drained.await()
            blocked.flush.withLock {
                if (!blocked.flushed && !blocked.resumed.isCompleted) {
                    // A resume and a second pause can race the first asynchronous flush.
                    onDrained { synchronized(this) { stop === blocked } }
                    blocked.flushed = true
                }
            }
            blocked.resumed.await()
        }
    }

    @Synchronized fun leave() {
        check(busy > 0)
        if (--busy == 0) stop?.drained?.complete(Unit)
    }
}

internal suspend inline fun <T> translationUnit(block: () -> T): T {
    val gate = currentCoroutineContext()[TranslationPause] ?: return block()
    gate.enter()
    return try { block() } finally { gate.leave() }
}
