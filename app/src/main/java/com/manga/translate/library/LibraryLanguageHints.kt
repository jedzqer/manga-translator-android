package com.manga.translate.library

import android.content.Context
import com.manga.translate.R
import com.manga.translate.background.QueueItem
import com.manga.translate.background.QueueResult
import com.manga.translate.background.translationQueue
import com.manga.translate.di.appContainer
import com.manga.translate.ocr.LanguageHint
import com.manga.translate.ocr.languageHint
import com.manga.translate.platform.createAlertDialogBuilder
import com.manga.translate.translation.cachedLanguageSample
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Called only from the resumed library. A task may finish before the user returns. */
internal class LibraryLanguageHints {
    private val scanned = mutableSetOf<Pair<String, Boolean>>()
    private val shown = mutableSetOf<String>()

    suspend fun collect(context: Context, onChanged: (File) -> Unit) {
        translationQueue.state.collect { queue ->
            val ids = queue.history.map { it.first.id } + listOfNotNull(queue.active?.item?.id)
            scanned.removeAll { it.first !in ids }
            shown.retainAll(ids.toSet())
            queue.active?.let { check(context, it.item, false, onChanged) }
            queue.history.forEach { (item, result) ->
                if (result != QueueResult.CANCELED) check(context, item, true, onChanged)
            }
        }
    }

    private suspend fun check(context: Context, item: QueueItem, finished: Boolean, onChanged: (File) -> Unit) {
        val key = item.id to finished
        if (item.id in shown || key in scanned) return
        val tasks = item.descriptor.tasks.filterNot { it.useVlDirectTranslate && !it.fullTranslate }
        val first = tasks.firstOrNull() ?: return
        val app = context.applicationContext
        val gateway = app.appContainer.libraryPreferencesGateway
        val folder = File(first.folderPath)
        val hint = withContext(Dispatchers.IO) {
            val settings = app.appContainer.settingsStore.loadResolvedOcrApiSettings()
            if (gateway.getTranslationLanguage(folder) != first.language) return@withContext null
            val texts = tasks.asSequence().filter { it.language == first.language }.flatMap { task ->
                task.imagePaths.asSequence().map { path -> path to task.onlyTranslateBubbles }
            }.take(12).flatMap { (path, onlyBubbles) ->
                app.cachedLanguageSample(File(path), first.language, settings, onlyBubbles).asSequence()
            }
            if (finished) item.languageEvidence.suggest(first.language) ?: languageHint(texts, first.language)
            else languageHint(texts, first.language)
        }
        scanned.add(key)
        if (hint == null || gateway.getTranslationLanguage(folder) != first.language) return
        shown.add(item.id)
        val scope = app.appContainer.libraryRepository.resolveSettingsFolder(folder)
        if (ask(context, scope.name, hint) && hint.language != null &&
            gateway.getTranslationLanguage(folder) == first.language) {
            gateway.setTranslationLanguage(folder, hint.language)
            onChanged(scope)
        }
    }

    private suspend fun ask(context: Context, name: String, hint: LanguageHint) =
        suspendCancellableCoroutine<Boolean> { continuation ->
            val builder = createAlertDialogBuilder(context).setTitle(name).setMessage(hint.message(context))
            if (hint.language != null) builder.setNegativeButton(android.R.string.cancel, null)
            val dialog = builder.setPositiveButton(android.R.string.ok) { _, _ ->
                if (continuation.isActive) continuation.resume(true)
            }.create()
            dialog.setOnDismissListener { if (continuation.isActive) continuation.resume(false) }
            continuation.invokeOnCancellation { dialog.window?.decorView?.post { dialog.dismiss() } }
            dialog.show()
        }
}
