package com.manga.translate.library

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import com.manga.translate.R
import com.manga.translate.databinding.QueueRowBinding
import com.manga.translate.background.QueueItem
import com.manga.translate.background.QueuePhase
import com.manga.translate.background.QueueResult
import com.manga.translate.background.QueueSnapshot
import com.manga.translate.background.TranslationKeepAliveService
import com.manga.translate.background.translationQueue
import com.manga.translate.storage.TranslationTaskPersistence
import com.manga.translate.translation.Recovery
import java.io.File
import com.manga.translate.di.appContainer
import com.manga.translate.platform.GlobalTaskProgressStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun QueueSnapshot.countedLabel(context: Context, label: Int): String {
    val count = waiting.size + if (active != null) 1 else 0
    val title = context.getString(label)
    return if (count == 0) title else context.getString(R.string.queue_count, title, count)
}

internal class TranslationQueueList(private val list: ListView, private val scope: CoroutineScope) {
    private val ui = list.context
    private data class Row(val title: String?, val detail: String?, val action: (() -> Unit)?)

    private val rows = mutableListOf<Row>()
    private var menu: AlertDialog? = null
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = getItem(position).action != null

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView?.let(QueueRowBinding::bind)
                ?: QueueRowBinding.inflate(LayoutInflater.from(ui), parent, false)
            val row = getItem(position)
            view.title.text = row.title
            val arrow = if (row.action != null && row.detail != null) R.drawable.ic_status_chevron else 0
            view.title.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, arrow, 0)
            view.title.isVisible = row.title != null
            view.detail.text = row.detail
            view.detail.isVisible = row.detail != null
            return view.root
        }
    }

    init {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> rows.getOrNull(position)?.action?.invoke() }
    }

    fun dismissMenu() = menu?.dismiss()

    private fun row(title: String?, detail: String? = null, enabled: Boolean = true, action: (() -> Unit)? = null) {
        rows.add(Row(title, detail, action.takeIf { enabled }))
    }

    private fun options(title: String, choices: List<Pair<Int, () -> Unit>>) {
        menu = AlertDialog.Builder(ui).setTitle(title)
            .setItems(choices.map { ui.getString(it.first) }.toTypedArray()) { _, index -> choices[index].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun QueueItem.label(): String {
        val folder = descriptor.collectionFolderPath ?: descriptor.tasks.firstOrNull()?.folderPath.orEmpty()
        val title = listOfNotNull(File(folder).name, descriptor.typesetOptions.page?.name).joinToString(" / ")
        val mode = when {
            descriptor.typesetOptions.page != null -> R.string.typeset_page
            descriptor.mode == TranslationTaskPersistence.MODE_TYPESET -> R.string.folder_typeset
            descriptor.recovery == Recovery.FAILED -> R.string.queue_retry
            descriptor.recovery == Recovery.MISSING -> R.string.queue_missing
            descriptor.tasks.any { it.force } -> R.string.retranslate_selected
            else -> R.string.folder_translate
        }
        return title + " · " + ui.getString(mode)
    }

    fun render(state: QueueSnapshot) {
        rows.clear()
        val active = state.active
        if (active == null && state.waiting.isEmpty()) {
            row(ui.getString(R.string.queue_empty), ui.getString(R.string.queue_lifetime))
        }
        if (active == null && state.waiting.isNotEmpty()) row(null, ui.getString(R.string.queue_hint))
        if (active != null) {
            val phase = when (active.phase) {
                QueuePhase.RUNNING -> R.string.queue_running
                QueuePhase.PAUSING -> R.string.queue_pausing
                QueuePhase.PAUSED -> R.string.queue_paused
                QueuePhase.AWAITING_ACK -> R.string.queue_ack
            }
            val label = active.item.label()
            val live = GlobalTaskProgressStore.state.value.takeIf { it.taskId == active.taskId }
            val detail = listOfNotNull(ui.getString(phase), live?.detail,
                live?.progress?.let { done -> live.total?.let { "$done / $it" } }).distinct().joinToString(" · ")
            row(label, detail, enabled = active.phase != QueuePhase.AWAITING_ACK) {
                options(label, buildList {
                    if (active.item.descriptor.mode != TranslationTaskPersistence.MODE_TYPESET) {
                        val pause = active.phase == QueuePhase.RUNNING
                        add((if (pause) R.string.queue_pause else R.string.queue_resume) to {
                            TranslationKeepAliveService.pauseTranslation(ui, active.taskId, pause)
                        })
                    }
                    add(R.string.translation_cancel_action to {
                        TranslationKeepAliveService.requestCancelTranslation(ui, active.taskId)
                    })
                })
            }
        }
        if (state.hold) {
            row(ui.getString(R.string.queue_continue)) { TranslationKeepAliveService.continueQueue(ui) }
        } else if (active != null) {
            row(ui.getString(R.string.queue_hold)) { translationQueue.hold(true) }
        }
        state.waiting.forEachIndexed { index, item ->
            val label = item.label()
            row(label, ui.getString(R.string.queue_waiting) + " · " + (index + 1)) {
                options(label, listOf(
                    R.string.queue_top to { translationQueue.promote(item.id) },
                    R.string.queue_remove to { translationQueue.remove(item.id) }
                ))
            }
        }
        if (state.waiting.isNotEmpty()) row(ui.getString(R.string.queue_clear)) { translationQueue.clearWaiting() }
        if (state.history.isNotEmpty()) row(ui.getString(R.string.queue_recent))
        state.history.sortedBy { it.second != QueueResult.FAILED }.forEach { (item, result) ->
            val status = when (result) {
                QueueResult.DONE -> R.string.translation_done
                QueueResult.FAILED -> R.string.translation_failed
                QueueResult.CANCELED -> R.string.translation_canceled
            }
            val label = item.label()
            val detail = item.detail.ifBlank { ui.getString(status) }
            row(label, detail, enabled = item.descriptor.mode != TranslationTaskPersistence.MODE_TYPESET) {
                scope.launch {
                    val app = ui.appContainer
                    val choices = try {
                        withContext(Dispatchers.IO) {
                            val missing = item.descriptor.candidates(app.translationStore, app.translationProgressStore, Recovery.MISSING)
                            val failed = missing?.candidates(app.translationStore, app.translationProgressStore, Recovery.FAILED)
                            buildList<Pair<Int, () -> Unit>> {
                                fun choice(id: Int, descriptor: com.manga.translate.storage.TranslationTaskDescriptor) {
                                    add(id to { confirmOcrRoute(ui, listOf(descriptor)) { TranslationKeepAliveService.startTranslationTask(ui, it) } })
                                }
                                if (failed != null) choice(R.string.queue_retry, failed)
                                if (missing != null && missing.tasks != failed?.tasks) choice(R.string.queue_missing, missing)
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        LibraryUiBridge.showToast(R.string.status_error)
                        return@launch
                    }
                    if (!list.isAttachedToWindow) return@launch
                    if (choices.isEmpty()) LibraryUiBridge.showToast(R.string.no_candidates) else options(label, choices)
                }
            }
        }
        adapter.notifyDataSetChanged()
    }
}
