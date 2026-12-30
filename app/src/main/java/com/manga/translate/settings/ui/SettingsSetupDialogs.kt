package com.manga.translate.settings.ui

import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.manga.translate.R
import com.manga.translate.network.LlmErrorCode
import com.manga.translate.network.LlmRequestException
import com.manga.translate.platform.ErrorDialogFormatter
import com.manga.translate.settings.ApiSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val SETUP_REQUEST = "show_setup_guide"

internal class SettingsSetupDialogs(
    private val fragment: SettingsFragment,
    private val network: SettingsNetworkController
) {
    private val binding get() = fragment.fragmentBinding
    private val context get() = fragment.requireContext()
    private fun string(id: Int) = context.getString(id)
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun scroll(content: View) = ScrollView(context).apply {
        val pad = (16 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        clipToPadding = false
        addView(content)
    }
    private fun button(title: CharSequence, action: () -> Unit) = MaterialButton(context).apply {
        text = title
        isAllCaps = false
        setOnClickListener { action() }
    }

    fun bind() {
        fragment.parentFragmentManager.setFragmentResultListener(SETUP_REQUEST, fragment.viewLifecycleOwner) { _, _ ->
            val body = column()
            listOf(binding.languageButton, binding.translationTargetLanguageButton, binding.aiCatalogButton,
                binding.aiRolesButton).forEach { target ->
                body.addView(button(target.text) { target.performClick() })
            }
            AlertDialog.Builder(context).setTitle(R.string.setup_guide).setView(scroll(body))
                .setPositiveButton(R.string.setup_done, null).show()
        }
    }

    fun confirmTranslation(api: ApiSettings?) {
        val url = api?.apiUrl?.toHttpUrlOrNull()
        if (api == null || !api.isValid() || url == null) {
            AlertDialog.Builder(context).setMessage(R.string.missing_translate_api_settings)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val destination = "${url.scheme}://${url.host}:${url.port}"
        AlertDialog.Builder(context).setTitle(R.string.setup_short)
            .setMessage(context.getString(R.string.setup_charge, destination, api.modelName))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.setup_send) { _, _ -> check(api) }.show()
    }

    private fun check(api: ApiSettings) {
        val progress = AlertDialog.Builder(context).setMessage(R.string.setup_busy)
            .setNegativeButton(android.R.string.cancel, null).show()
        val job = fragment.viewLifecycleOwner.lifecycleScope.launch {
            val start = SystemClock.elapsedRealtime()
            val result = try {
                network.testTranslation(api)
                string(R.string.setup_ok)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: LlmRequestException) {
                val code = error.errorCode
                if (code is LlmErrorCode.Custom) string(R.string.setup_bad)
                else ErrorDialogFormatter.formatApiErrorMessage(context, code, null)
            } catch (_: java.io.IOException) {
                string(R.string.api_request_error_network)
            } catch (_: Exception) {
                string(R.string.setup_bad)
            } finally {
                progress.dismiss()
            }
            AlertDialog.Builder(context).setTitle(R.string.setup_short)
                .setMessage(context.getString(R.string.setup_elapsed, result, SystemClock.elapsedRealtime() - start))
                .setPositiveButton(android.R.string.ok, null).show()
        }
        progress.setOnCancelListener { job.cancel() }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            job.cancel()
            progress.dismiss()
        }
    }
}
