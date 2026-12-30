package com.manga.translate.library

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import com.manga.translate.R
import com.manga.translate.background.translationQueue
import com.manga.translate.databinding.DialogTranslationStatusBinding
import com.manga.translate.databinding.StatusHeaderBinding
import com.manga.translate.databinding.StatusRowBinding
import com.manga.translate.translation.Recovery
import java.io.File
import kotlinx.coroutines.launch

internal class TranslationStatusDialog(
    context: Context,
    private val owner: LifecycleOwner,
    private val model: LibraryViewModel,
    private val root: File?,
    private val recover: (File, Recovery) -> Unit,
    private val open: (File) -> Unit
) : DefaultLifecycleObserver {
    private val builder = AlertDialog.Builder(context)
    private val inflater = LayoutInflater.from(builder.context)
    private val content = DialogTranslationStatusBinding.inflate(inflater)
    private val list = content.statusDetails
    private val queue = TranslationQueueList(content.statusQueue, owner.lifecycleScope)
    private val header = StatusHeaderBinding.inflate(inflater, list, false)
    private val adapter = DetailAdapter()
    private val dialog = builder.setTitle(R.string.translation_status).setView(content.root)
        .setPositiveButton(R.string.close_action, null)
        .setNegativeButton(R.string.status_refresh, null).create()
    private var recoveryDialog: AlertDialog? = null
    private var folder = root
    private var collection: TranslationReport.Collection? = null
    private var selected: TranslationCategory? = null

    private fun text(id: Int, vararg args: Any) = list.context.getString(id, *args)

    fun show() {
        list.addHeaderView(header.root, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val index = position - list.headerViewsCount
            adapter.chapters.getOrNull(index)?.let {
                selected = null
                folder = it.folder
                model.scanStatus(it.folder)
            } ?: adapter.pages.getOrNull(index)?.let {
                dialog.dismiss()
                open(it.image)
            }
        }
        dialog.show()
        val tabs = content.statusTabs
        tabs.isVisible = root != null
        val queueTab = tabs.newTab().setText(R.string.queue_title)
        if (root != null) {
            tabs.addTab(tabs.newTab().setText(R.string.status_folder))
            tabs.addTab(queueTab)
            tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) = showQueue(tab == queueTab)
                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
        }
        showQueue(root == null)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { folder?.let { model.scanStatus(it) } }
        header.back.setOnClickListener {
            model.closeStatus()
            folder = root
            collection?.let(::render)
        }
        owner.lifecycle.addObserver(this)
        root?.let { model.scanStatus(it) }
        val observer = owner.lifecycleScope.launch {
            if (root != null) launch {
                model.translationReport.collect { if (it != null) render(it) }
            }
            kotlinx.coroutines.flow.combine(translationQueue.state, com.manga.translate.platform.GlobalTaskProgressStore.state) {
                state, _ -> state
            }.collect { state ->
                queue.render(state)
                if (root != null) queueTab.text = state.countedLabel(list.context, R.string.queue_title)
            }
        }
        dialog.setOnDismissListener {
            owner.lifecycle.removeObserver(this)
            recoveryDialog?.dismiss()
            queue.dismissMenu()
            observer.cancel()
            if (root != null) model.closeStatus()
        }
    }

    override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()

    private fun showQueue(show: Boolean) {
        content.statusQueue.isVisible = show
        list.isVisible = !show
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isVisible = !show
    }

    private fun render(report: TranslationReport) = with(header) {
        val folder = this@TranslationStatusDialog.folder ?: return@with
        val action = statusRecovery
        val actions = report.actions
        val unchecked = report is TranslationReport.Collection && report.chapters.any { !it.checked }
        action.isVisible = unchecked || actions.isNotEmpty()
        action.setText(when {
            unchecked -> R.string.check_candidates
            actions.size > 1 -> R.string.status_recover
            Recovery.FAILED in actions -> R.string.queue_retry
            else -> R.string.queue_missing
        })
        action.setOnClickListener {
            if (unchecked) {
                model.scanStatus(folder, checkCandidates = true)
                return@setOnClickListener
            }
            fun submit(recovery: Recovery) {
                dialog.dismiss()
                recover(folder, recovery)
            }
            if (actions.size > 1) {
                val choices = arrayOf(text(R.string.queue_retry), text(R.string.queue_missing))
                recoveryDialog = AlertDialog.Builder(list.context).setTitle(folder.name)
                    .setItems(choices) { _, index -> submit(if (index == 0) Recovery.FAILED else Recovery.MISSING) }.show()
            } else actions.singleOrNull()?.let(::submit)
        }
        back.isVisible = folder != this@TranslationStatusDialog.root
        name.text = folder.name
        categories.removeAllViews()
        selection.isVisible = report is TranslationReport.Pages
        summary.isVisible = report is TranslationReport.Pages || report is TranslationReport.Collection
        progress.isVisible = report !is TranslationReport.Error
        progress.isIndeterminate = report is TranslationReport.Checking && report.total == 0
        adapter.pages = emptyList()
        adapter.chapters = emptyList()
        when (report) {
            TranslationReport.Error -> progressLabel.setText(R.string.status_error)
            is TranslationReport.Checking -> {
                progressLabel.text = text(R.string.status_checking, report.checked, report.total)
                progress.max = report.total.coerceAtLeast(1)
                progress.progress = report.checked
            }
            is TranslationReport.Collection -> {
                collection = report
                adapter.chapters = report.chapters
                val total = report.chapters.sumOf { it.total }
                showProgress(report.chapters.sumOf { it.completed ?: 0 }, total)
                summary.append("\n" + text(R.string.status_collection, report.chapters.size, total))
                if (!unchecked && actions.isEmpty() && report.chapters.any { it.completed != it.total }) {
                    summary.append("\n" + text(R.string.no_candidates))
                }
            }
            is TranslationReport.Pages -> {
                collection = collection?.let { previous ->
                    TranslationReport.Collection(previous.chapters.map {
                        if (it.folder == folder) ChapterSummary(folder, report.total, report.completed, report.actions, checked = true) else it
                    })
                }
                showProgress(report.completed, report.total)
                val active = selected?.takeIf { it in report.groups } ?: TranslationCategory.entries.firstOrNull {
                    it != TranslationCategory.COMPLETE && it in report.groups
                } ?: TranslationCategory.COMPLETE
                for (category in report.groups.keys.sortedBy { it == TranslationCategory.COMPLETE }) {
                    val row = StatusRowBinding.inflate(inflater, categories, true)
                    row.root.tag = category
                    row.label.text = text(category.label())
                    val dotSize = (8 * list.resources.displayMetrics.density).toInt()
                    val dot = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setSize(dotSize, dotSize)
                        setColor(list.context.getColor(category.color()))
                    }
                    row.label.compoundDrawablePadding = dotSize
                    row.label.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
                    row.count.text = text(R.string.status_pages, report.groups[category].orEmpty().size)
                    row.root.setOnClickListener {
                        select(report, category)
                        list.setSelectionFromTop(0, minOf(0, list.height / 2 - selection.top))
                    }
                }
                select(report, active)
            }
        }
        adapter.notifyDataSetChanged()
        list.setSelection(0)
    }

    private fun select(report: TranslationReport.Pages, category: TranslationCategory) {
        selected = category
        for (i in 0 until header.categories.childCount) {
            val child = StatusRowBinding.bind(header.categories.getChildAt(i))
            child.root.isSelected = child.root.tag == category
            child.label.setTypeface(null, if (child.root.isSelected) Typeface.BOLD else Typeface.NORMAL)
        }
        adapter.pages = report.groups[category].orEmpty()
        header.selection.text = text(category.label()) + " · " + text(R.string.status_pages, adapter.pages.size)
        adapter.notifyDataSetChanged()
    }

    private fun showProgress(done: Int, total: Int) = with(header) {
        progressLabel.text = text(R.string.status_progress, 100.0 * done / total.coerceAtLeast(1))
        progress.max = total.coerceAtLeast(1)
        progress.progress = done
        summary.text = text(R.string.status_count, done, total)
    }

    private fun TranslationCategory.color() = when (this) {
        TranslationCategory.COMPLETE -> R.color.status_complete
        TranslationCategory.PARTIAL -> R.color.status_partial
        TranslationCategory.FAILED, TranslationCategory.UNREADABLE -> R.color.status_failed
        TranslationCategory.SKIPPED -> R.color.status_skipped
        TranslationCategory.MISSING -> R.color.status_missing
    }

    private fun TranslationCategory.label() = when (this) {
        TranslationCategory.COMPLETE -> R.string.status_complete
        TranslationCategory.PARTIAL -> R.string.status_partial
        TranslationCategory.FAILED -> R.string.status_failed
        TranslationCategory.SKIPPED -> R.string.status_skipped
        TranslationCategory.MISSING -> R.string.status_missing
        TranslationCategory.UNREADABLE -> R.string.status_unreadable
    }

    private fun StatusPage.description() = buildList {
        add(text(R.string.status_page, number, image.name))
        when (category) {
            TranslationCategory.COMPLETE -> add(text(R.string.status_bubbles, translated))
            TranslationCategory.PARTIAL -> add(text(R.string.status_bubbles, translated) + " · " + text(R.string.status_pending, pending))
            TranslationCategory.FAILED -> add(error ?: text(R.string.status_unknown))
            TranslationCategory.UNREADABLE -> add(text(R.string.status_read_error))
            else -> Unit
        }
        if (retryFailed) add(text(R.string.status_retry_failed))
        if (sourceChanged) add(text(R.string.status_changed))
    }.joinToString("\n")

    private fun ChapterSummary.description(): String {
        val status = when (completed) {
            null -> R.string.image_status_pending
            total -> R.string.status_complete
            else -> when {
                !checked -> R.string.image_status_pending
                Recovery.FAILED in actions -> R.string.status_failed
                Recovery.MISSING in actions -> R.string.queue_missing
                else -> R.string.no_candidates
            }
        }
        val count = if (completed == null) text(R.string.status_pages, total) else text(R.string.status_count, completed, total)
        return folder.name + "\n" + count + " · " + text(status)
    }

    private inner class DetailAdapter : BaseAdapter() {
        var chapters = emptyList<ChapterSummary>()
        var pages = emptyList<StatusPage>()
        override fun getCount() = chapters.size + pages.size
        override fun getItem(position: Int) = chapters.getOrNull(position)?.description() ?: pages[position].description()
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView?.let(StatusRowBinding::bind) ?: StatusRowBinding.inflate(inflater, parent, false).apply {
                val inset = header.root.paddingStart
                root.setPaddingRelative(inset, root.paddingTop, inset, root.paddingBottom)
                count.isVisible = false
            }
            row.label.text = getItem(position)
            return row.root
        }
    }
}
