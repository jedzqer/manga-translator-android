package com.manga.translate.settings.ui.dialogs

import com.manga.translate.platform.setScrollableMessage
import androidx.appcompat.app.AlertDialog
import com.manga.translate.R
import com.manga.translate.network.LlmErrorCode
import com.manga.translate.platform.ErrorDialogFormatter
import com.manga.translate.platform.showWithScrollableMessage
import com.manga.translate.settings.ui.SettingsFragment

/**
 * Model list selection dialog and model-fetch error dialog.
 */
internal class ModelSelectionDialog(
    private val fragment: SettingsFragment
) {
    fun showFetchError(code: LlmErrorCode, detail: String? = null) {
        showFetchError(code.value, detail)
    }

    fun showFetchError(code: String, detail: String? = null) {
        AlertDialog.Builder(fragment.requireContext())
            .setTitle(R.string.fetch_models_failed_title)
            .setScrollableMessage(
                fragment.getString(
                    R.string.fetch_models_failed_message,
                    ErrorDialogFormatter.formatApiErrorMessage(fragment.requireContext(), code, detail)
                )
            )
            .setPositiveButton(android.R.string.ok, null)
            .showWithScrollableMessage()
    }
}
