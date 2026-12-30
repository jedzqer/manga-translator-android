package com.manga.translate.settings.ui.dialogs

import android.view.View
import android.widget.SeekBar
import androidx.appcompat.app.AlertDialog
import com.manga.translate.R
import com.manga.translate.databinding.DialogOcrSettingsBinding
import com.manga.translate.platform.AppLogger
import com.manga.translate.settings.OcrApiSettings
import com.manga.translate.settings.SettingsStore
import com.manga.translate.settings.ui.SettingsFragment
import java.util.Locale

/**
 * OCR API settings editing dialog.
 */
internal class OcrSettingsDialog(
    private val fragment: SettingsFragment,
    private val settingsStore: SettingsStore
) {
    fun show() {
        val currentSettings = settingsStore.loadOcrApiSettings()
        val dialogBinding = DialogOcrSettingsBinding.inflate(fragment.layoutInflater)
        dialogBinding.useLocalOcrSwitch.isChecked = currentSettings.useLocalOcr
        val supplementLabels = listOf(R.string.ocr_supplement_off, R.string.ocr_supplement_low,
            R.string.ocr_supplement_medium, R.string.ocr_supplement_high)
        val supplementDescriptions = listOf(R.string.ocr_supplement_off_description,
            R.string.ocr_supplement_low_description, R.string.ocr_supplement_medium_description,
            R.string.ocr_supplement_high_description)
        dialogBinding.apiOcrSupplementSlider.progress =
            if (currentSettings.apiSupplementEnabled) currentSettings.apiSupplementLevel.coerceIn(1, 3) else 0
        dialogBinding.manualBubblesApiOcrSwitch.isChecked = currentSettings.manualBubblesUseApi
        dialogBinding.ocrApiConcurrencyInput.setText(
            String.format(Locale.getDefault(), "%d", currentSettings.apiOcrConcurrencyLimit)
        )
        val catalog = settingsStore.aiCatalog.load()
        var selected = catalog.model(catalog.ocr)
        fun refreshModel() {
            dialogBinding.ocrModelButton.text = selected?.let(settingsStore.aiCatalog.load()::label) ?: fragment.getString(R.string.ai_ocr_model)
        }
        refreshModel()
        dialogBinding.ocrModelButton.setOnClickListener {
            val latest = settingsStore.aiCatalog.load()
            val models = latest.models.filter { it.capabilities.vision == true }
            val picker = AlertDialog.Builder(fragment.requireContext()).setTitle(R.string.ai_ocr_model)
            if (models.isEmpty()) {
                picker.setMessage(R.string.ai_no_visual)
                    .setPositiveButton(R.string.ai_catalog_button) { _, _ ->
                        fragment.fragmentBinding.aiCatalogButton.performClick()
                    }
            } else picker.setItems(models.map(latest::label).toTypedArray()) { _, index ->
                selected = models[index]
                refreshModel()
            }
            picker.setNegativeButton(android.R.string.cancel, null).show()
        }

        fun updateInputsEnabled(useLocalOcr: Boolean) {
            val level = dialogBinding.apiOcrSupplementSlider.progress
            dialogBinding.apiOcrSupplementLabel.text = fragment.getString(R.string.ocr_supplement_level_label,
                fragment.getString(supplementLabels[level]))
            dialogBinding.apiOcrSupplementDescription.setText(supplementDescriptions[level])
            androidx.core.view.ViewCompat.setStateDescription(dialogBinding.apiOcrSupplementSlider,
                fragment.getString(supplementLabels[level]))
            val enabled = !useLocalOcr || level > 0 ||
                dialogBinding.manualBubblesApiOcrSwitch.isChecked
            dialogBinding.apiOcrSupplementSlider.isEnabled = useLocalOcr
            dialogBinding.manualBubblesApiOcrSwitch.isEnabled = useLocalOcr
            dialogBinding.ocrModelButton.visibility = if (enabled) View.VISIBLE else View.GONE
            dialogBinding.ocrApiConcurrencyLayout.visibility =
                if (enabled) View.VISIBLE else View.GONE
            dialogBinding.ocrSettingsNote.setText(
                if (useLocalOcr) R.string.ocr_settings_note_local else R.string.ocr_settings_note_api
            )
        }

        updateInputsEnabled(currentSettings.useLocalOcr)
        dialogBinding.apiOcrSupplementSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updateInputsEnabled(dialogBinding.useLocalOcrSwitch.isChecked)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        dialogBinding.manualBubblesApiOcrSwitch.setOnCheckedChangeListener { _, _ ->
            updateInputsEnabled(dialogBinding.useLocalOcrSwitch.isChecked)
        }
        dialogBinding.useLocalOcrSwitch.setOnCheckedChangeListener { _, isChecked ->
            updateInputsEnabled(isChecked)
        }
        AlertDialog.Builder(fragment.requireContext())
            .setTitle(R.string.ocr_settings_title)
            .setView(dialogBinding.root)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val concurrencyInput = dialogBinding.ocrApiConcurrencyInput.text?.toString()?.trim()
                val apiOcrConcurrencyLimit = fragment.parseIntInput(concurrencyInput)
                    ?.coerceIn(SettingsStore.MIN_OCR_API_CONCURRENCY, SettingsStore.MAX_OCR_API_CONCURRENCY)
                    ?: currentSettings.apiOcrConcurrencyLimit
                val settings = currentSettings.copy(
                    useLocalOcr = dialogBinding.useLocalOcrSwitch.isChecked,
                    apiSupplementEnabled = dialogBinding.apiOcrSupplementSlider.progress > 0,
                    apiSupplementLevel = dialogBinding.apiOcrSupplementSlider.progress.takeIf { it > 0 }
                        ?: currentSettings.apiSupplementLevel,
                    manualBubblesUseApi = dialogBinding.manualBubblesApiOcrSwitch.isChecked,
                    apiOcrConcurrencyLimit = apiOcrConcurrencyLimit,
                )
                fragment.saveSecurely {
                    settingsStore.aiCatalog.update { state -> state.copy(ocr = selected?.id?.takeIf { state.visionApi(it) != null }) }
                    saveOcrSettings(settings)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun saveOcrSettings(settings: OcrApiSettings) {
        settingsStore.saveOcrApiSettings(settings)
        AppLogger.log("Settings", "Local OCR enabled: ${settings.useLocalOcr}")
    }
}
