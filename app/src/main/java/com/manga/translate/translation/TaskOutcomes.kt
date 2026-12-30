package com.manga.translate.translation

import android.content.Context
import com.manga.translate.R
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Count committed outcomes once per source. Unstarted work is absent on cancellation. */
internal class TaskOutcomes : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TaskOutcomes>
    enum class Outcome { SAVED, KEPT, FAILED }
    private val pages = mutableMapOf<File, Outcome>()
    private val fallback = linkedSetOf<String>()

    @Synchronized fun record(image: File, outcome: Outcome) { pages[image] = outcome }
    @Synchronized fun used(label: String) { fallback.add(label) }

    @Synchronized fun describe(context: Context, detail: String) = buildList {
        add(detail)
        val counts = pages.values.groupingBy { it }.eachCount()
        add(context.getString(R.string.task_counts, counts[Outcome.SAVED] ?: 0,
            counts[Outcome.KEPT] ?: 0, counts[Outcome.FAILED] ?: 0))
        if (fallback.isNotEmpty()) add(context.getString(R.string.task_fallback, fallback.joinToString(" · ")))
    }.joinToString("\n")
}
