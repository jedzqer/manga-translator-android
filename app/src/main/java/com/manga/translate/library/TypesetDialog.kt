package com.manga.translate.library

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.manga.translate.R
import com.manga.translate.background.TranslationKeepAliveService
import com.manga.translate.di.appContainer
import com.manga.translate.rendering.TypesetStrategy
import com.manga.translate.storage.TranslationTaskPersistence
import java.io.File

internal fun showTypesetDialog(context: Context, folder: File, image: File? = null,
                              candidates: List<TypesetCandidate> = emptyList()) {
    val prefs = context.appContainer.libraryPreferencesGateway
    val enabled = prefs.isTypesettingEnabled(folder)
    val title = context.getString(when {
        image != null -> R.string.typeset_page
        enabled -> R.string.typeset_again
        else -> R.string.folder_typeset
    })
    val originals = mutableSetOf<TypesetCandidate>()
    fun submit(strategy: TypesetStrategy?) {
        val options = TypesetOptions(image, strategy, originals.toSet())
        TranslationKeepAliveService.startTranslationTask(
            context, TranslationTaskPersistence.forTypesetting(folder).copy(typesetOptions = options),
            title = title, message = title, content = context.getString(R.string.typeset_rebuilding)
        )
    }
    if (image == null && !enabled) {
        submit(null)
        return
    }
    val dialog = AlertDialog.Builder(context).setTitle(title)
        .setPositiveButton(R.string.typeset_smart) { _, _ -> submit(TypesetStrategy.SMART) }
        .setNeutralButton(R.string.typeset_fast) { _, _ -> submit(TypesetStrategy.FAST) }
    if (image == null) {
        dialog.setMessage(R.string.typeset_hint)
            .setNegativeButton(R.string.folder_typeset_disable) { _, _ -> prefs.setTypesettingEnabled(folder, false) }
    } else {
        val labels = candidates.map { "#${it.id}  ${it.text}" }.toTypedArray()
        dialog.setTitle(R.string.typeset_keep_hint)
            .setMultiChoiceItems(labels, BooleanArray(labels.size)) { _, index, checked ->
                val item = candidates[index]
                if (checked) originals.add(item) else originals.remove(item)
            }
            .setNegativeButton(android.R.string.cancel, null)
    }
    val shown = dialog.show()
    if (image != null) {
        shown.findViewById<android.widget.TextView>(androidx.appcompat.R.id.alertTitle)?.apply {
            setSingleLine(false)
            maxLines = Int.MAX_VALUE
            ellipsize = null
        }
    }
}
