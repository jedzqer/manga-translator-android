package com.manga.translate.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.manga.translate.R
import com.manga.translate.di.appContainer
import com.manga.translate.platform.AppLogger
import com.manga.translate.rendering.TypesetOverlays
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** View-owned work. A changed source or region cancels publication of its old patch. */
internal class ReaderTypesetOverlays<K>(private val context: Context, private val redraw: () -> Unit) {
    private class Entry(val region: RectF, var patch: TypesetOverlays.Patch? = null, var job: Job? = null)
    private val entries = mutableMapOf<K, Entry>()

    fun draw(canvas: Canvas, page: RectF, key: K, region: RectF, file: File, scope: CoroutineScope, editing: Boolean) {
        val old = entries[key]
        if (old?.region == region) {
            old.patch?.draw(canvas, page)
            return
        }
        // Only a confirmed region may start a rebuild. Keep the prior entry for cancel.
        if (editing) return
        old?.job?.cancel()
        val entry = Entry(region)
        entries[key] = entry
        entry.job = scope.launch {
            var dialog: AlertDialog? = null
            val indicator = if (old != null) launch {
                delay(250)
                dialog = AlertDialog.Builder(context).setMessage(R.string.typeset_rebuilding)
                    .setCancelable(false).show()
            } else null
            try {
                entry.patch = context.appContainer.typesetOverlays.patch(file, region)
                redraw()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure(e)
            } catch (e: LinkageError) {
                reportFailure(e)
            } finally {
                indicator?.cancel()
                dialog?.dismiss()
            }
        }
    }

    private fun reportFailure(error: Throwable) {
        AppLogger.log("Typesetting", "Could not rebuild reader overlay", error)
        Toast.makeText(context, R.string.typeset_failed, Toast.LENGTH_SHORT).show()
    }

    fun ink(key: K) = entries[key]?.patch?.ink

    fun retain(keys: Set<K>) {
        entries.keys.filterNot { it in keys }.forEach { entries.remove(it)?.job?.cancel() }
    }

    fun clear() {
        entries.values.forEach { it.job?.cancel() }
        entries.clear()
    }
}
