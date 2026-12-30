package com.manga.translate.settings.ui

import android.content.Context
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.manga.translate.R
import com.manga.translate.di.appContainer
import com.manga.translate.settings.FallbackRole
import com.manga.translate.settings.destinationLabel

private fun Context.dialogBody() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val padding = (20 * resources.displayMetrics.density).toInt()
    setPadding(padding, padding, padding, padding)
}

private fun LinearLayout.note(value: String) = TextView(context).also {
    it.text = value
    it.setPadding(0, 0, 0, (12 * resources.displayMetrics.density).toInt())
    addView(it)
}

private fun LinearLayout.scrollable() = ScrollView(context).also {
    it.clipToPadding = false
    it.addView(this)
}

internal fun Fragment.showTextFallbackSettings() {
    val choices = listOf(FallbackRole.TEXT to R.string.fallback_text, FallbackRole.VL to R.string.fallback_vl,
        FallbackRole.OCR to R.string.fallback_ocr)
    AlertDialog.Builder(requireContext()).setTitle(R.string.text_fallback_settings)
        .setItems(choices.map { getString(it.second) }.toTypedArray()) { _, index ->
            val (role, title) = choices[index]
            editFallbackOrder(role, title)
        }.show()
}

private fun Fragment.editFallbackOrder(role: FallbackRole, title: Int) {
    val context = requireContext()
    val settings = context.appContainer.settingsStore
    val catalog = settings.aiCatalog.load()
    val store = settings.textFallback
    val body = context.dialogBody()
    body.note(getString(if (role == FallbackRole.TEXT) R.string.fallback_privacy else R.string.fallback_image_note))
    store.lastAttempt?.let { body.note(getString(R.string.fallback_last, it)) }
    val primary = if (role == FallbackRole.TEXT) catalog.api(catalog.main) else catalog.visionApi(role.primary(catalog))
    val choices = store.candidates(catalog, role).filter { primary?.isValid() == true }
    if (choices.isEmpty()) body.note(getString(R.string.fallback_empty))
    val order = store.selected(catalog, role).filter { it in choices }.toMutableList()
    val buttons = choices.associateWith { model ->
        CheckBox(context).apply {
            isChecked = model in order
            body.addView(this)
        }
    }
    fun updateLabels() = buttons.forEach { (model, button) ->
        val index = order.indexOf(model)
        val prefix = if (index < 0) "" else "${index + 1}. "
        button.text = prefix + requireNotNull(catalog.api(model.id)).destinationLabel()
    }
    updateLabels()
    buttons.forEach { (model, button) ->
        button.setOnCheckedChangeListener { _, checked ->
            if (checked) order.add(model) else order.remove(model)
            updateLabels()
        }
    }
    AlertDialog.Builder(context).setTitle(title)
        .setView(body.scrollable()).setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ -> store.save(catalog, order, role) }.show()
}
