package com.manga.translate.library

import android.content.Context
import android.view.View
import android.widget.Toast
import com.manga.translate.R
import com.manga.translate.databinding.FragmentLibraryBinding
import com.manga.translate.platform.AppLogger
import com.manga.translate.storage.OcrStore
import com.manga.translate.storage.TranslationStore
import java.io.File

internal class LibrarySelectionController(
    private val imageAdapter: FolderImageAdapter,
    private val translationStore: TranslationStore,
    private val ocrStore: OcrStore,
    private val ui: LibraryUiCallbacks,
    private val dialogs: LibraryDialogs,
    private val bindingProvider: () -> FragmentLibraryBinding?,
    private val contextProvider: () -> Context?,
    private val onRetranslateRequested: (File, List<File>, Boolean) -> Unit
) {
    val isSelectionMode: Boolean get() = imageAdapter.selectionMode

    fun enterSelectionMode(target: File) {
        if (!isSelectionMode) {

            imageAdapter.setSelectionMode(true)
            bindingProvider()?.folderSelectionActions?.visibility = View.VISIBLE
            bindingProvider()?.folderRetranslateSelected?.apply {
                visibility = View.VISIBLE
                setActionDescription(R.string.retranslate_selected)
            }
        }
        imageAdapter.toggleSelectionAndNotify(target)
        updateSelectionActions()
    }

    fun exitSelectionMode() {
        if (!isSelectionMode) return

        imageAdapter.setSelectionMode(false)
        bindingProvider()?.folderSelectionActions?.visibility = View.GONE
        ui.clearFolderStatus()
    }

    fun updateSelectionActions() {
        if (!isSelectionMode) return
        val context = contextProvider() ?: return
        val count = imageAdapter.selectedCount()
        ui.setFolderStatus(context.getString(R.string.folder_selection_count, count))
        bindingProvider()?.folderSelectionCount?.text =
            context.getString(R.string.folder_selection_count, count)
        val buttonText = if (imageAdapter.areAllSelected()) {
            context.getString(R.string.clear_all)
        } else {
            context.getString(R.string.select_all)
        }
        bindingProvider()?.folderSelectAll?.setActionDescription(buttonText)
        bindingProvider()?.let { binding ->
            val canAct = binding.folderSelectAll.isEnabled && count > 0
            binding.folderRetranslateSelected.isEnabled = canAct
            binding.folderDeleteSelected.isEnabled = canAct && !LibraryUiBridge.taskState.value.running
        }
    }

    fun toggleSelectAllImages() {
        if (!isSelectionMode) return
        if (imageAdapter.areAllSelected()) {
            imageAdapter.clearSelection()
        } else {
            imageAdapter.selectAll()
        }
        updateSelectionActions()
    }

    fun confirmDeleteSelectedImages(folder: File?) {
        val context = contextProvider() ?: return
        if (folder == null) return
        val selected = imageAdapter.getSelectedFiles()
        if (selected.isEmpty()) {
            ui.setFolderStatus(context.getString(R.string.delete_images_empty))
            return
        }
        dialogs.confirmDeleteSelectedImages(context, selected.size) {
            val failedFiles = mutableListOf<File>()
            for (file in selected) {
                if (!deleteImageAndSidecars(
                        imageFile = file,
                        translations = translationStore,
                        ocrFile = ocrStore.ocrFileFor(file)
                    )
                ) {
                    failedFiles += file
                    AppLogger.log(
                        "Library",
                        "Failed to delete ${file.name}; translation and OCR data were retained"
                    )
                }
            }
            if (failedFiles.isNotEmpty()) {
                AppLogger.log(
                    "Library",
                    "Failed to delete ${failedFiles.size} selected images from ${folder.name}"
                )
                val message = context.getString(R.string.delete_images_failed) + ": " +
                    failedFiles.joinToString { it.name }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } else {
                AppLogger.log("Library", "Deleted ${selected.size} images from ${folder.name}")
                exitSelectionMode()
            }
            ui.refreshImages(folder)
            ui.refreshFolders()
        }
    }

    fun retranslateSelectedImages(folder: File?) {
        val context = contextProvider() ?: return
        if (folder == null) return
        val selected = imageAdapter.getSelectedFiles()
        if (selected.isEmpty()) {
            ui.setFolderStatus(context.getString(R.string.retranslate_images_empty))
            return
        }
        exitSelectionMode()
        onRetranslateRequested(folder, selected, true)
    }
}

internal fun deleteImageAndSidecars(
    imageFile: File,
    translations: TranslationStore,
    ocrFile: File
): Boolean = try {
    translations.delete(imageFile, deleteImage = true)
    ocrFile.delete()
    true
} catch (error: Exception) {
    AppLogger.error("Library", "Could not delete page: " + error.javaClass.simpleName)
    false
}
