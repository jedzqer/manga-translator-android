package com.manga.translate.library

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.manga.translate.R
import com.manga.translate.app.MainActivity
import com.manga.translate.app.MainPagerAdapter
import com.manga.translate.di.appContainer
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.ocr.OcrCapabilities
import com.manga.translate.platform.createAlertDialogBuilder
import com.manga.translate.storage.TranslationTaskDescriptor
import com.manga.translate.translation.ImageUploadApproval
import com.manga.translate.translation.RetranslationSnapshot
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun confirmOcrRoute(context: Context, descriptors: List<TranslationTaskDescriptor>, submit: (TranslationTaskDescriptor) -> Unit) {
    val app = context.appContainer
    val store = app.settingsStore
    val prefs = app.libraryPreferencesGateway
    val owner = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<LifecycleOwner>().firstOrNull() ?: return
    owner.lifecycleScope.launch {
        val ready = try {
            withContext(Dispatchers.IO) {
                descriptors.mapNotNull { original ->
                    val descriptor = original.candidates(app.translationStore, app.translationProgressStore, original.recovery)
                        ?: return@mapNotNull null
                    val approval = ImageUploadApproval.capture(store, descriptor, prefs)
                    val forced = descriptor.tasks.filter { it.force }.flatMap { it.imagePaths }.map(::File)
                    val snapshot = RetranslationSnapshot(context.appContainer.translationStore.revisions(forced))
                    descriptor.copy(imageApproval = approval.withSources(descriptor), retranslation = snapshot)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            LibraryUiBridge.showToast(R.string.translation_failed)
            return@launch
        }
        if (ready.isEmpty()) {
            LibraryUiBridge.showToast(R.string.no_candidates)
            return@launch
        }
        val selections = ready.flatMap { it.tasks }.map {
            OcrSelection(it.language, it.useVlDirectTranslate, it.fullTranslate)
        }.distinct()
        val showRoutes = ready.sumOf { it.tasks.size } > 1 || ready.any { it.imageApproval!!.imagePlans.isNotEmpty() }
        val destinations = if (!showRoutes) emptyList() else ready.flatMap { descriptor ->
            val approval = requireNotNull(descriptor.imageApproval)
            descriptor.tasks.mapNotNull { task ->
                val vision = task.useVlDirectTranslate && !task.fullTranslate
                val role = if (vision) com.manga.translate.settings.FallbackRole.VL else com.manga.translate.settings.FallbackRole.OCR
                val plan = approval.imagePlans.singleOrNull { it.role == role }
                val route = buildList {
                    if (plan != null) {
                        val scope = if (vision && approval.fullVisualByFolder[task.folderPath] == true)
                            R.string.folder_vl_full_visual else R.string.upload_mask
                        add(context.getString(scope))
                        val names = listOfNotNull(plan.primaryLabel) + plan.labels
                        add(context.getString(R.string.fallback_destinations, role.name, names.joinToString(" → ")))
                    }
                    if (!vision && approval.textDestinations.isNotEmpty()) {
                        add(context.getString(R.string.text_destinations, approval.textDestinations.joinToString(" → ")))
                    }
                }.joinToString("\n")
                if (route.isBlank()) return@mapNotNull null
                task.folderPath.substringAfter("/manga_library/") to route
            }
        }.groupBy({ it.second }, { it.first }).map { (route, folders) ->
            folders.distinct().joinToString(" • ") + "\n" + route
        }
        val missing = ready.flatMap { it.imageApproval!!.sources.filterValues { digest -> digest == null }.keys }
        if (missing.isNotEmpty()) {
            createAlertDialogBuilder(context).setMessage(context.getString(R.string.queue_sources_changed,
                missing.joinToString("\n") { it.substringAfter("/manga_library/") })).setPositiveButton(android.R.string.ok, null).show()
            return@launch
        }
        confirmSelections(context, selections, destinations) { ready.forEach(submit) }
    }
}

internal data class OcrSelection(val language: TranslationLanguage, val vl: Boolean, val full: Boolean = false)

internal fun confirmSelections(context: Context, selections: List<OcrSelection>,
    destinations: List<String> = emptyList(), submit: () -> Unit) {
    val capabilities = OcrCapabilities(context.appContainer.settingsStore)
    val routes = selections.map { it.language to capabilities.route(it.language, it.vl, it.full) }.distinct()
    if (destinations.isEmpty() && routes.all { it.second.available && !it.second.uploads }) return submit()
    val message = (routes.map { (language, route) -> capabilities.describe(context, language, route) } + destinations)
        .joinToString("\n\n")
    val builder = createAlertDialogBuilder(context).setTitle(R.string.folder_language_setting_title)
        .setMessage(message).setNegativeButton(android.R.string.cancel, null)
    if (routes.all { it.second.available }) {
        builder.setPositiveButton(android.R.string.ok) { _, _ -> submit() }
    } else {
        builder.setPositiveButton(R.string.tab_settings) { _, _ ->
            generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<MainActivity>().firstOrNull()?.switchToTab(MainPagerAdapter.SETTINGS_INDEX)
        }
    }
    builder.show()
}
