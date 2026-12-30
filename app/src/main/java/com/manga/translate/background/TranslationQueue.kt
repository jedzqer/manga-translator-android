package com.manga.translate.background

import com.manga.translate.storage.TranslationTaskDescriptor
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class QueueItem(
    val id: String,
    val descriptor: TranslationTaskDescriptor,
    val detail: String = "",
    val languageEvidence: com.manga.translate.ocr.LanguageEvidence = com.manga.translate.ocr.LanguageEvidence()
)
internal enum class QueuePhase { RUNNING, PAUSING, PAUSED, AWAITING_ACK }
internal data class QueueRun(val item: QueueItem, val taskId: String, val phase: QueuePhase = QueuePhase.RUNNING)
internal enum class QueueResult { DONE, FAILED, CANCELED }
internal data class QueueSnapshot(
    val waiting: List<QueueItem> = emptyList(),
    val active: QueueRun? = null,
    val hold: Boolean = false,
    val history: List<Pair<QueueItem, QueueResult>> = emptyList()
)

/** Only process-local ordering and outcomes. Live progress belongs to GlobalTaskProgressStore. */
internal class TranslationQueue {
    private val mutable = MutableStateFlow(QueueSnapshot())
    val state = mutable.asStateFlow()
    private var current by mutable::value

    @Synchronized fun append(item: QueueItem) {
        current = current.copy(waiting = current.waiting + item)
    }

    @Synchronized fun remove(id: String) {
        current = current.copy(waiting = current.waiting.filterNot { it.id == id })
    }

    @Synchronized fun promote(id: String) {
        val item = current.waiting.find { it.id == id } ?: return
        current = current.copy(waiting = listOf(item) + current.waiting.filterNot { it.id == id })
    }

    @Synchronized fun clearWaiting() {
        current = current.copy(waiting = emptyList())
    }

    private var backup = false
    private val writers = mutableSetOf<kotlinx.coroutines.Job>()

    @Synchronized fun trackWriter(job: kotlinx.coroutines.Job) {
        writers.add(job)
        job.invokeOnCompletion { synchronized(this) { writers.remove(job) } }
    }

    @Synchronized private fun idle() = writers.isEmpty() &&
        (current.active == null || current.active?.phase == QueuePhase.AWAITING_ACK)

    suspend fun withBackupPaused(timeoutMs: Long, cancel: (String) -> Unit, operation: suspend () -> Unit): Boolean {
        val held = synchronized(this) {
            if (backup) return false
            backup = true
            val held = current.hold
            current = current.copy(hold = true)
            held
        }
        try {
            val stopped = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                var poll = 0
                while (!idle()) {
                    if (poll++ % 20 == 0) current.active?.let { cancel(it.taskId) }
                    kotlinx.coroutines.delay(100)
                }
                true
            }
            if (stopped != true) return false
            operation()
            return true
        } finally {
            synchronized(this) {
                backup = false
                current = current.copy(hold = held || current.waiting.isNotEmpty())
            }
        }
    }

    @Synchronized fun hold(value: Boolean) {
        if (backup) return
        current = current.copy(hold = value)
    }

    @Synchronized fun claim(): QueueRun? {
        if (current.hold || current.active != null) return null
        val item = current.waiting.firstOrNull() ?: return null
        val run = QueueRun(item, UUID.randomUUID().toString())
        current = current.copy(waiting = current.waiting.drop(1), active = run)
        return run
    }

    @Synchronized fun phase(taskId: String, phase: QueuePhase) {
        val run = current.active?.takeIf { it.taskId == taskId } ?: return
        current = current.copy(active = run.copy(phase = phase))
    }

    @Synchronized fun finish(taskId: String, result: QueueResult, detail: String = "") {
        val run = current.active?.takeIf { it.taskId == taskId } ?: return
        // History can be resubmitted only after fresh confirmation. Drop potentially large per-page snapshots.
        val descriptor = run.item.descriptor
        val historyTask = if (descriptor.imageApproval == null && descriptor.retranslation == null) descriptor
            else descriptor.copy(imageApproval = null, retranslation = null)
        val entry = run.item.copy(descriptor = historyTask, detail = detail) to result
        current = current.copy(active = null, history = (listOf(entry) + current.history).take(12))
    }
}

internal val translationQueue = TranslationQueue()
