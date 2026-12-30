package com.manga.translate.settings.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import com.manga.translate.R
import com.manga.translate.background.TranslationKeepAliveService
import com.manga.translate.databinding.FragmentSettingsBinding
import com.manga.translate.di.appContainer
import com.manga.translate.model.AppLanguage
import com.manga.translate.model.LinkSource
import com.manga.translate.model.ReadingDisplayMode
import com.manga.translate.model.ReadingPageAnimationMode
import com.manga.translate.model.ThemeMode
import com.manga.translate.platform.AppLogger
import com.manga.translate.platform.PromptAssetResolver
import com.manga.translate.rendering.BubbleFont
import com.manga.translate.settings.CustomRequestParameter
import com.manga.translate.settings.SettingsStore
import com.manga.translate.settings.ui.dialogs.AboutDialog
import com.manga.translate.settings.ui.dialogs.BackupOperationCancelHost
import com.manga.translate.settings.ui.dialogs.BackupProgressDialog
import com.manga.translate.settings.ui.dialogs.BackupExportOptionsDialog
import com.manga.translate.settings.ui.dialogs.BackupExportOptionsHost
import com.manga.translate.storage.AppBackupManager
import com.manga.translate.settings.ui.dialogs.BubbleFontSettingsDialog
import com.manga.translate.settings.ui.dialogs.CustomRequestParamsDialog
import com.manga.translate.settings.ui.dialogs.FloatingBubbleRenderSettingsDialog
import com.manga.translate.settings.ui.dialogs.FloatingTranslateSettingsDialog
import com.manga.translate.settings.ui.dialogs.LanguageDialog
import com.manga.translate.settings.ui.dialogs.LinkSourceDialog
import com.manga.translate.settings.ui.dialogs.LogsDialog
import com.manga.translate.settings.ui.dialogs.AiModelDialogs
import com.manga.translate.settings.ui.dialogs.NormalBubbleRenderSettingsDialog
import com.manga.translate.settings.ui.dialogs.OcrSettingsDialog
import com.manga.translate.settings.ui.dialogs.ReadingDisplayDialog
import com.manga.translate.settings.ui.dialogs.ReadingPageAnimationDialog
import com.manga.translate.settings.ui.dialogs.ThemeDialog
import com.manga.translate.settings.ui.dialogs.TranslationRequestSettingsDialog
import com.manga.translate.settings.ui.dialogs.TranslationStyleDialog
import com.manga.translate.settings.ui.dialogs.showSingleChoiceSettingDialog
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val BACKUP_IMPORTED = "backup_imported"

/**
 * Settings screen. Each dialog lives in its own class under
 * [com.manga.translate.settings.ui.dialogs]; network calls are delegated to
 * [SettingsNetworkController] and file/Store access to [SettingsDataController].
 * This class keeps the entry methods, the main view binding and the button
 * label refreshers that mutate [binding].
 */
class SettingsFragment : Fragment(), BackupOperationCancelHost, BackupExportOptionsHost {
    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    internal val fragmentBinding: FragmentSettingsBinding get() = binding

    /** Runs the current locked backup export/import; canceled by the lock dialog. */
    private var backupOperationJob: Job? = null
    private var pendingBackupOptions = AppBackupManager.ExportOptions()

    private val localNetworkPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted && isAdded) {
            AlertDialog.Builder(requireContext())
                .setMessage(R.string.local_network_permission_description)
                .setPositiveButton(R.string.local_network_open_settings) { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${requireContext().packageName}")
                        )
                    )
                }
                .setNegativeButton(R.string.resource_cancel, null)
                .show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingBackupOptions = AppBackupManager.ExportOptions(
            savedInstanceState?.getBoolean("backup_include_manga", true) ?: true,
            savedInstanceState?.getBoolean("backup_include_settings", true) ?: true,
            savedInstanceState?.getBoolean("backup_include_keys") ?: false
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("backup_include_manga", pendingBackupOptions.includeManga)
        outState.putBoolean("backup_include_keys", pendingBackupOptions.includeApiKeys)
        outState.putBoolean("backup_include_settings", pendingBackupOptions.includeSettings)
    }

    override fun onBackupExportOptionsSelected(options: AppBackupManager.ExportOptions) {
        if (!options.hasSelection) return
        pendingBackupOptions = options
        createBackupLauncher.launch("manga-translator-backup.zip")
    }

    private val appContainer by lazy(LazyThreadSafetyMode.NONE) { requireContext().appContainer }
    private val settingsStore by lazy(LazyThreadSafetyMode.NONE) { appContainer.settingsStore }
    private val networkController by lazy(LazyThreadSafetyMode.NONE) {
        SettingsNetworkController(appContainer.llmClient)
    }
    private val dataController by lazy(LazyThreadSafetyMode.NONE) {
        SettingsDataController({ requireContext() }, settingsStore)
    }
    private val setupDialogs by lazy(LazyThreadSafetyMode.NONE) { SettingsSetupDialogs(this, networkController) }
    private val modelDialogs get() = AiModelDialogs(this, settingsStore, appContainer.llmClient, setupDialogs)

    private val numberFormatter by lazy {
        NumberFormat.getNumberInstance(Locale.getDefault()).apply {
            isGroupingUsed = false
        }
    }

    /**
     * The currently shown bubble font dialog. Held here because the document
     * picker launcher must be registered on the Fragment (only Fragment /
     * Activity can register activity results); the launcher callback forwards
     * imported font names to the dialog through
     * [BubbleFontSettingsDialog.onUploadedFontImported].
     */
    internal var activeBubbleFontDialog: BubbleFontSettingsDialog? = null

    private val uploadBubbleFontLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val dialog = activeBubbleFontDialog ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val importedFileName = try {
                dataController.importUploadedFont(uri)
            } catch (e: Exception) {
                AppLogger.log("Settings", "Failed to import uploaded font", e)
                Toast.makeText(
                    requireContext(),
                    R.string.bubble_font_upload_failed,
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            dialog.onUploadedFontImported(importedFileName)
            Toast.makeText(
                requireContext(),
                getString(R.string.bubble_font_upload_success, importedFileName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val createBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val appContext = requireContext().applicationContext
        val options = pendingBackupOptions
        runLockedBackupOperation(getString(R.string.backup_export_running)) {
            try {
                dataController.exportBackup(uri, options)
                Toast.makeText(appContext, R.string.backup_export_success, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                // User aborted mid-export: drop the partially written archive.
                runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, uri) }
                throw e
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, uri) }
                AppLogger.log("Settings", "Failed to export app backup", e)
                if (e is com.manga.translate.storage.BackupLimitExceeded && _binding != null) {
                    com.manga.translate.platform.createAlertDialogBuilder(requireContext()).setMessage(R.string.backup_limit_exceeded)
                        .setPositiveButton(android.R.string.ok, null).show()
                } else Toast.makeText(appContext, R.string.backup_export_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private val openBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val appContext = requireContext().applicationContext
        runLockedBackupOperation(getString(R.string.backup_import_running)) {
            try {
                val result = dataController.importBackup(uri)
                parentFragmentManager.setFragmentResult(BACKUP_IMPORTED, Bundle())
                if (_binding != null) {
                    reloadSettingsUiFromStore()
                }
                if (_binding != null) com.manga.translate.platform.createAlertDialogBuilder(requireContext())
                    .setMessage(getString(R.string.backup_import_success, result.newImages, result.restored,
                        result.retained, result.conflicts, result.preferenceFiles) + "\n" +
                        getString(if (result.settingsRestored) R.string.settings_restored else R.string.settings_unchanged))
                    .setPositiveButton(android.R.string.ok, null).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log("Settings", "Failed to import app backup", e)
                Toast.makeText(appContext, R.string.backup_import_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onBackupOperationCancelRequested() {
        backupOperationJob?.cancel()
        context?.applicationContext?.let {
            Toast.makeText(it, R.string.backup_operation_canceled, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Runs a backup export/import behind a modal lock dialog so the library
     * and preferences cannot be touched while files are being zipped or
     * restored. Any active background translation task is canceled first —
     * it would otherwise write into the library concurrently.
     */
    private fun runLockedBackupOperation(message: CharSequence, operation: suspend () -> Unit) {
        if (backupOperationJob?.isActive == true ||
            childFragmentManager.findFragmentByTag(BACKUP_LOCK_DIALOG_TAG) != null
        ) {
            return
        }
        val appContext = requireContext().applicationContext
        backupOperationJob = lifecycleScope.launch {
            BackupProgressDialog.newInstance(message)
                .showAllowingStateLoss(childFragmentManager, BACKUP_LOCK_DIALOG_TAG)
            try {
                val finished = com.manga.translate.background.translationQueue.withBackupPaused(
                    30_000L, { TranslationKeepAliveService.requestCancelTranslation(appContext, it) }, operation
                )
                if (!finished) Toast.makeText(appContext, R.string.backup_busy, Toast.LENGTH_LONG).show()
            } finally {
                backupOperationJob = null
                (childFragmentManager.findFragmentByTag(BACKUP_LOCK_DIALOG_TAG) as? BackupProgressDialog)
                    ?.dismissAllowingStateLoss()
            }
        }
    }

    internal fun launchBubbleFontUpload() {
        uploadBubbleFontLauncher.launch(
            arrayOf(
                "font/*",
                "application/x-font-ttf",
                "application/x-font-otf",
                "application/font-sfnt",
                "application/octet-stream",
                "*/*"
            )
        )
    }

    // Number formatting helpers shared with the dialog classes.

    internal fun formatNumber(value: Number): String = numberFormatter.format(value)

    internal fun formatNumberOrEmpty(value: Number?): String = value?.let(::formatNumber).orEmpty()

    internal fun parseIntInput(text: String?): Int? = runCatching {
        numberFormatter.parse(text?.trim().orEmpty())?.toInt()
    }.getOrNull()

    internal fun parseDoubleInput(text: String?): Double? = runCatching {
        numberFormatter.parse(text?.trim().orEmpty())?.toDouble()
    }.getOrNull()

    internal fun resolveColorAttr(attrRes: Int): Int {
        val typedValue = android.util.TypedValue()
        requireContext().theme.resolveAttribute(attrRes, typedValue, true)
        return if (typedValue.resourceId != 0) {
            ContextCompat.getColor(requireContext(), typedValue.resourceId)
        } else {
            typedValue.data
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        reloadSettingsUiFromStore()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsStore.settingsVersion.collect { updateLocalNetworkPermissionVisibility() }
            }
        }
        binding.localNetworkPermissionButton.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 37) {
                val granted = ContextCompat.checkSelfPermission(
                    requireContext(), Manifest.permission.ACCESS_LOCAL_NETWORK
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Toast.makeText(
                        requireContext(), R.string.local_network_permission_granted, Toast.LENGTH_SHORT
                    ).show()
                } else {
                    localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }
            }
        }
        binding.modelIoLoggingSwitch.setOnCheckedChangeListener { _, isChecked ->
            settingsStore.saveModelIoLogging(isChecked)
            AppLogger.log(
                "Settings",
                "Model I/O logging ${if (isChecked) "enabled" else "disabled"}"
            )
        }
        binding.aiCatalogButton.setOnClickListener { modelDialogs.showCatalog() }
        binding.aiRolesButton.setOnClickListener { modelDialogs.showRoles() }
        binding.themeButton.setOnClickListener {
            showThemeDialog()
        }
        binding.languageButton.setOnClickListener {
            showLanguageDialog()
        }
        binding.readingDisplayButton.setOnClickListener {
            showReadingDisplayDialog()
        }
        binding.readingPageAnimationButton.setOnClickListener {
            showReadingPageAnimationDialog()
        }
        binding.linkSourceButton.setOnClickListener {
            showLinkSourceDialog()
        }
        binding.translationRequestSettingsButton.setOnClickListener {
            showTranslationRequestSettingsDialog()
        }

        binding.customRequestParamsButton.setOnClickListener {
            showCustomRequestParamsDialog()
        }

        binding.ocrSettingsButton.setOnClickListener {
            showOcrSettingsDialog()
        }

        binding.customPromptButton.setOnClickListener {
            com.manga.translate.settings.ui.dialogs.CustomPromptDialog().show(childFragmentManager, "custom_prompts")
        }
        binding.translationStyleButton.setOnClickListener {
            showTranslationStyleDialog()
        }
        binding.translationTargetLanguageButton.setOnClickListener {
            showTranslationTargetLanguageDialog()
        }

        binding.floatingTranslateSettingsButton.setOnClickListener {
            showFloatingTranslateSettingsDialog()
        }

        binding.bubbleFontSettingsButton.setOnClickListener {
            showBubbleFontSettingsDialog()
        }

        binding.normalBubbleRenderSettingsButton.setOnClickListener {
            showNormalBubbleRenderSettingsDialog()
        }

        binding.floatingBubbleRenderSettingsButton.setOnClickListener {
            showFloatingBubbleRenderSettingsDialog()
        }

        binding.viewLogsButton.setOnClickListener {
            AppLogger.log("Settings", "View current log")
            showLogsDialog()
        }

        binding.openLogsFolderButton.setOnClickListener {
            AppLogger.log("Settings", "Share log file")
            showLogFilesDialog()
        }

        binding.exportBackupButton.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(BackupExportOptionsDialog.TAG) == null) {
                BackupExportOptionsDialog().show(childFragmentManager, BackupExportOptionsDialog.TAG)
            }
        }

        binding.importBackupButton.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setMessage(R.string.backup_import_security)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    openBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }.show()
        }

        setupDialogs.bind()
        binding.aboutButton.setOnClickListener {
            showAboutDialog()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        activeBubbleFontDialog = null
        _binding = null
    }

    private companion object {
        private const val BACKUP_LOCK_DIALOG_TAG = "backup_lock_dialog"
    }

    internal fun updateThemeButton(mode: ThemeMode) {
        updateLabeledButton(binding.themeButton, R.string.theme_setting_format, mode.labelRes)
    }

    internal fun updateLanguageButton(language: AppLanguage) {
        updateLabeledButton(binding.languageButton, R.string.language_setting_format, language.labelRes)
    }

    internal fun updateReadingDisplayButton(mode: ReadingDisplayMode) {
        updateLabeledButton(binding.readingDisplayButton, R.string.reading_display_format, mode.labelRes)
    }

    internal fun updateReadingPageAnimationButton(mode: ReadingPageAnimationMode) {
        updateLabeledButton(
            binding.readingPageAnimationButton,
            R.string.reading_page_animation_format,
            mode.labelRes
        )
    }

    internal fun updateLinkSourceButton(source: LinkSource) {
        updateLabeledButton(binding.linkSourceButton, R.string.link_source_format, source.labelRes)
    }

    internal fun updateCustomRequestParamsButton(parameters: List<CustomRequestParameter>) {
        binding.customRequestParamsButton.text = getString(
            R.string.custom_request_params_button_format,
            parameters.count { it.key.isNotBlank() }
        )
    }

    internal fun updateTranslationRequestSettingsButton() {
        binding.translationRequestSettingsButton.text = getString(
            R.string.translation_request_settings_button_format,
            settingsStore.loadMaxConcurrency(),
            settingsStore.loadTranslationBatchPages()
        )
    }

    private fun updateLocalNetworkPermissionVisibility() {
        val usesHttp = settingsStore.aiCatalog.load().providers.any { it.url.startsWith("http://", true) } ||
            settingsStore.loadFloatingTranslateApiSettings().apiUrl.trim().startsWith("http://", ignoreCase = true)
        binding.localNetworkPermissionButton.visibility =
            if (Build.VERSION.SDK_INT >= 37 && usesHttp) View.VISIBLE else View.GONE
    }

    internal fun reloadSettingsUiFromStore() {
        updateTranslationRequestSettingsButton()
        binding.modelIoLoggingSwitch.isChecked = settingsStore.loadModelIoLogging()
        updateLanguageButton(settingsStore.loadAppLanguage())
        updateTranslationTargetLanguageButton()
        updateThemeButton(settingsStore.loadThemeMode())
        updateReadingDisplayButton(settingsStore.loadReadingDisplayMode())
        updateReadingPageAnimationButton(settingsStore.loadReadingPageAnimationMode())
        updateLinkSourceButton(settingsStore.loadLinkSource())
        updateCustomRequestParamsButton(settingsStore.loadCustomRequestParameters())
        updateBubbleFontSettingsButton()
        updateNormalBubbleRenderSettingsButton()
        updateFloatingBubbleRenderSettingsButton()
        updateLocalNetworkPermissionVisibility()
    }

    private fun updateTranslationTargetLanguageButton() {
        binding.translationTargetLanguageButton.text = getString(
            R.string.translation_target_language_button_format,
            PromptAssetResolver.translationTargetDisplayName(requireContext())
        )
    }

    private fun showTranslationTargetLanguageDialog() {
        val input = EditText(requireContext()).apply {
            setSingleLine(true)
            hint = getString(R.string.translation_target_language_hint)
            setText(PromptAssetResolver.translationTargetDisplayName(requireContext()))
            setSelection(text.length)
        }
        val content = FrameLayout(requireContext()).apply {
            val inset = (24 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset / 2, inset, 0)
            addView(input, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.translation_target_language_dialog_title)
            .setView(content)
            .setNegativeButton(R.string.resource_cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val language = input.text.toString().trim()
                if (language.isNotEmpty()) {
                    PromptAssetResolver.saveTranslationTargetLanguage(requireContext(), language)
                    updateTranslationTargetLanguageButton()
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.translation_target_language_saved, language),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    internal fun updateNormalBubbleRenderSettingsButton() {
        binding.normalBubbleRenderSettingsButton.setText(
            R.string.normal_bubble_render_settings_button
        )
    }

    internal fun updateBubbleFontSettingsButton() {
        val fontSettings = settingsStore.loadBubbleFontSettings()
        val labelRes = if (
            fontSettings.font == BubbleFont.CUSTOM_FILE &&
            fontSettings.customFontFileName.isNotBlank()
        ) {
            R.string.bubble_font_settings_button_uploaded
        } else {
            R.string.bubble_font_settings_button
        }
        binding.bubbleFontSettingsButton.setText(labelRes)
    }

    internal fun updateFloatingBubbleRenderSettingsButton() {
        binding.floatingBubbleRenderSettingsButton.setText(
            R.string.floating_bubble_render_settings_button
        )
    }

    private fun updateLabeledButton(view: TextView, @StringRes formatRes: Int, @StringRes labelRes: Int) {
        view.text = getString(formatRes, getString(labelRes))
    }

    // Entry methods: each dialog lives in its own class under dialogs/.

    private fun showLogsDialog() = LogsDialog(this, dataController).showLogs()

    private fun showLogFilesDialog() = LogsDialog(this, dataController).showLogFiles()

    private fun showThemeDialog() = ThemeDialog(this, settingsStore).show()

    private fun showLanguageDialog() = LanguageDialog(this, settingsStore).show()


    private fun showReadingDisplayDialog() = ReadingDisplayDialog(this, settingsStore).show()

    private fun showReadingPageAnimationDialog() = ReadingPageAnimationDialog(this, settingsStore).show()

    private fun showLinkSourceDialog() = LinkSourceDialog(this, settingsStore).show()

    private fun showBubbleFontSettingsDialog() =
        BubbleFontSettingsDialog(this, settingsStore, dataController).show()

    private fun showNormalBubbleRenderSettingsDialog() =
        NormalBubbleRenderSettingsDialog(this, settingsStore).show()

    private fun showFloatingBubbleRenderSettingsDialog() =
        FloatingBubbleRenderSettingsDialog(this, settingsStore).show()


    private fun showAboutDialog() = AboutDialog(this, networkController).show()



    private fun showCustomRequestParamsDialog() = CustomRequestParamsDialog(this, settingsStore).show()

    private fun showTranslationStyleDialog() = TranslationStyleDialog(this, settingsStore).show()

    private fun showTranslationRequestSettingsDialog() =
        TranslationRequestSettingsDialog(this, settingsStore).show()

    private fun showOcrSettingsDialog() = OcrSettingsDialog(this, settingsStore).show()

    private fun showFloatingTranslateSettingsDialog() =
        FloatingTranslateSettingsDialog(this, settingsStore).show()

}
