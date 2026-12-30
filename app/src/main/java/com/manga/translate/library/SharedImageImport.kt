package com.manga.translate.library

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.manga.translate.R
import com.manga.translate.di.appContainer
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class SharedImageImport(private val activity: AppCompatActivity) {
    private var job: Job? = null

    fun receive(intent: Intent, showLibrary: () -> Unit) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = runCatching { SharedImages.collect(intent) }.getOrNull()
        activity.intent = intent.cloneFilter()
        if (uris == null) return failure()
        job?.cancel()
        job = activity.lifecycleScope.launch {
            val task = coroutineContext[Job]!!
            val progress = AlertDialog.Builder(activity)
                .setMessage(R.string.shared_copying)
                .setNegativeButton(android.R.string.cancel) { _, _ -> task.cancel() }
                .setOnCancelListener { task.cancel() }.show()
            try {
                val repository = activity.applicationContext.appContainer.libraryRepository
                val name = activity.getString(R.string.shared_folder)
                val (folder, count) = withContext(Dispatchers.IO) {
                    repository.receiveSharedImages(uris, name) { size, folders ->
                        withContext(Dispatchers.Main) {
                            progress.hide()
                            choose(size, folders).also { progress.show() }
                        }
                    }
                }
                showLibrary()
                activity.supportFragmentManager.setFragmentResult(SharedImages.RESULT, Bundle().apply { putString("folder", folder.path) })
                Toast.makeText(activity, activity.getString(R.string.shared_added, count), Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure()
            } finally {
                progress.dismiss()
            }
        }
    }

    private suspend fun choose(count: Int, folders: List<File>): File? = suspendCancellableCoroutine { result ->
        val labels = listOf(activity.getString(R.string.shared_new)) + folders.map { folder ->
            val parent = folder.parentFile
            if (parent != null && activity.appContainer.libraryRepository.isCollectionFolder(parent)) {
                parent.name + "/" + folder.name
            } else folder.name
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.shared_select, count))
            .setItems(labels.toTypedArray()) { _, index -> if (result.isActive) result.resume(folders.getOrNull(index - 1)) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
            .setOnCancelListener { result.cancel() }.show()
        result.invokeOnCancellation { activity.runOnUiThread { dialog.dismiss() } }
    }

    private fun failure() = Toast.makeText(activity, R.string.shared_error, Toast.LENGTH_LONG).show()
}
