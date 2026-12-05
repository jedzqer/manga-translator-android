package com.manga.translate.reader

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.manga.translate.R
import com.manga.translate.di.appContainer
import com.manga.translate.platform.AppLogger
import com.manga.translate.rendering.TypesetOverlays
import com.manga.translate.rendering.TypesetRegion
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** View-owned work. A changed source or region cancels publication of its old patch. */
internal class ReaderTypesetOverlays<K>(private val context: Context, private val redraw: () -> Unit) {
    private class Entry(var region: TypesetRegion, var patch: TypesetOverlays.Patch? = null, var job: Job? = null)
    private val entries = mutableMapOf<K, Entry>()

    fun resolve(key: K, region: TypesetRegion, file: File, scope: CoroutineScope, editing: Boolean): TypesetOverlays.Patch? {
        val old = entries[key]
        if (old?.region == region) {
            old.region = region
            return old.patch
        }
        // Only a confirmed region may start a rebuild. Keep the prior entry for cancel.
        if (editing) return null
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
                val patch = context.appContainer.typesetOverlays.patch(file, region)
                if (entries[key] === entry) {
                    entry.patch = patch
                    redraw()
                }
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
        return entry.patch
    }

    private fun reportFailure(error: Throwable) {
        AppLogger.log("Typesetting", "Could not rebuild reader overlay", error)
        Toast.makeText(context, R.string.typeset_failed, Toast.LENGTH_SHORT).show()
    }

    fun patch(key: K, region: TypesetRegion) = entries[key]?.takeIf { it.region == region }?.patch

    private fun remove(key: K) {
        entries.remove(key)?.job?.cancel()
    }

    fun retain(keys: Set<K>) {
        entries.keys.filterNot { it in keys }.forEach(::remove)
    }

    fun clear() {
        entries.values.forEach { it.job?.cancel() }
        entries.clear()
    }
}
