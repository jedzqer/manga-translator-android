package com.manga.translate.library

import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.manga.translate.R
import com.manga.translate.app.MangaTranslateApp
import com.manga.translate.background.QueueItem
import com.manga.translate.background.translationQueue
import com.manga.translate.databinding.DialogTranslationStatusBinding
import com.manga.translate.databinding.FragmentLibraryBinding
import com.manga.translate.databinding.QueueRowBinding
import com.manga.translate.di.appContainer
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.platform.GlobalTaskProgressStore
import com.manga.translate.storage.TranslationTaskDescriptor
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import androidx.test.core.app.ApplicationProvider

class LibraryStateHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_MangaTranslator)
        super.onCreate(savedInstanceState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MangaTranslateApp::class, qualifiers = "en-w320dp-h480dp-notnight")
@LooperMode(LooperMode.Mode.PAUSED)
class LibraryPageLifecycleTest {
    @After fun reset() {
        GlobalTaskProgressStore.reset()
        LibraryUiBridge.reset()
    }

    @Test fun localSelectionsProceedButUploadDestinationsAndUnavailableRoutesRequireADialog() {
        val controller = Robolectric.buildActivity(LibraryStateHostActivity::class.java).setup()
        try {
            val activity = controller.get()
            val store = activity.appContainer.settingsStore
            store.saveOcrApiSettings(store.loadOcrApiSettings().copy(useLocalOcr = true, apiSupplementEnabled = false))
            val local = listOf(OcrSelection(TranslationLanguage.JA_TO_ZH, false),
                OcrSelection(TranslationLanguage.KO_TO_ZH, false))
            var submitted = 0
            confirmSelections(activity, local) { submitted++ }
            assertEquals(1, submitted)
            confirmSelections(activity, local, listOf("destination")) { submitted++ }
            assertEquals(1, submitted)
            val upload = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(upload.isShowing)
            upload.dismiss()
            confirmSelections(activity, listOf(OcrSelection(TranslationLanguage.JA_TO_ZH, true))) { submitted++ }
            assertEquals(1, submitted)
            val unavailable = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(unavailable.isShowing)
            assertEquals(activity.getString(R.string.tab_settings), unavailable.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            unavailable.dismiss()
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "pt-rBR-w320dp-h480dp-night")
    fun `status shows the live queue and keeps folder actions on the details tab`() {
        val app = ApplicationProvider.getApplicationContext<MangaTranslateApp>()
        app.appContainer.settingsStore.markTutorialPromptShown()
        val folder = requireNotNull(app.appContainer.libraryRepository.createFolder("Status"))
        val controller = Robolectric.buildActivity(LibraryStateHostActivity::class.java).setup()
        val id = java.util.UUID.randomUUID().toString()
        val item = QueueItem(id, TranslationTaskDescriptor("single", tasks = emptyList(), collectionFolderPath = id))
        try {
            val fragment = LibraryFragment()
            controller.get().supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment).commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            val binding = FragmentLibraryBinding.bind(fragment.requireView())
            fun status() = ShadowDialog.getLatestDialog() as AlertDialog
            fun content() = DialogTranslationStatusBinding.bind(
                requireNotNull(status().findViewById<android.view.View>(R.id.status_tabs)).parent as android.view.View
            )
            binding.libraryTranslationStatus.performClick()
            assertFalse(content().statusTabs.isVisible)
            assertTrue(content().statusQueue.isVisible)
            status().dismiss()
            val model = ViewModelProvider(fragment)[LibraryViewModel::class.java]
            model.navigate(folder)
            binding.translationStatus.performClick()
            val dialog = status()
            val panel = content()
            assertTrue(panel.statusDetails.isVisible)
            panel.statusTabs.getTabAt(1)!!.select()
            val initial = translationQueue.state.value
            val initialLabel = binding.translationStatus.text.toString()
            val nextCount = initial.waiting.size + (if (initial.active == null) 1 else 2)
            val queue = panel.statusQueue
            fun row(index: Int) = QueueRowBinding.bind(queue.adapter.getView(index, null, queue))
            fun hasTestItem() = (0 until queue.count).any {
                row(it).title.text.contains(id)
            }
            translationQueue.append(item)
            await { hasTestItem() }
            assertFalse(queue.adapter.isEnabled(0))
            val waiting = (0 until queue.count).first { row(it).title.text.contains(id) }
            assertTrue(queue.adapter.isEnabled(waiting))
            assertTrue(row(waiting).detail.text.contains(app.getString(R.string.queue_waiting)))
            val hint = QueueRowBinding.bind(queue.adapter.getView(0, row(waiting).root, queue))
            assertFalse(hint.title.isVisible)
            assertEquals(app.getString(R.string.queue_hint), hint.detail.text)
            assertSame(dialog, status())
            assertTrue(panel.statusQueue.isVisible)
            assertFalse(panel.statusDetails.isVisible)
            assertFalse(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isVisible)
            assertFalse(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isVisible)
            assertEquals(app.getString(R.string.queue_count, app.getString(R.string.translation_status), nextCount),
                binding.translationStatus.text.toString())
            translationQueue.remove(item.id)
            await { !hasTestItem() }
            assertEquals(initialLabel, binding.translationStatus.text.toString())
            panel.statusTabs.getTabAt(0)!!.select()
            assertTrue(panel.statusDetails.isVisible)
            assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isVisible)
            val details = panel.statusDetails
            val recovery = details.adapter.getView(0, null, details)
                .findViewById<android.widget.Button>(R.id.status_recovery)
            await { model.translationReport.value is TranslationReport.Pages }
            assertFalse(recovery.isVisible)
            java.io.File(folder, "missing.png").createNewFile()
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            await { recovery.isVisible }
            assertEquals(app.getString(R.string.queue_missing), recovery.text.toString())
            assertFalse(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isVisible)
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isVisible)
            panel.statusTabs.getTabAt(1)!!.select()
            assertFalse(details.isVisible)
            assertFalse(recovery.isShown)
            panel.statusTabs.getTabAt(0)!!.select()
            assertTrue(details.isVisible && recovery.isVisible)
            dialog.dismiss()
        } finally {
            translationQueue.remove(item.id)
            controller.pause().stop().destroy()
        }
    }

    @Test fun `view recreation retains selection and restores latest task snapshot`() {
        val app = ApplicationProvider.getApplicationContext<MangaTranslateApp>()
        app.appContainer.settingsStore.markTutorialPromptShown()
        val folder = requireNotNull(app.appContainer.libraryRepository.createFolder("A very long library folder title"))
        val controller = Robolectric.buildActivity(LibraryStateHostActivity::class.java).setup()
        try {
            val manager = controller.get().supportFragmentManager
            val fragment = LibraryFragment()
            manager.beginTransaction().add(android.R.id.content, fragment, "library").commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            val vm = ViewModelProvider(fragment)[LibraryViewModel::class.java]
            await { vm.state.value.folders.any { it.folder == folder } }
            vm.folderSelection.setEnabled(true)
            vm.folderSelection.toggle(folder.absolutePath)
            shadowOf(Looper.getMainLooper()).idle()
            manager.beginTransaction().detach(fragment).commitNow()
            val task = GlobalTaskProgressStore.begin("task", "Translation", "OCR")
            task.complete("Translation", "Finished while detached")
            GlobalTaskProgressStore.release(task.taskId)
            manager.beginTransaction().attach(fragment).commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            val binding = FragmentLibraryBinding.bind(fragment.requireView())
            assertEquals(setOf(folder.absolutePath), vm.folderSelection.state.value.paths)
            assertEquals(android.view.View.VISIBLE, binding.librarySelectionActions.visibility)
            assertEquals("Finished while detached", binding.folderProgressLeft.text.toString())
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "ru-w320dp-h480dp-night")
    fun `configuration change retains page owner navigation filter and selection`() {
        val app = ApplicationProvider.getApplicationContext<MangaTranslateApp>()
        app.appContainer.settingsStore.markTutorialPromptShown()
        val folder = requireNotNull(app.appContainer.libraryRepository.createFolder("Long title"))
        val controller = Robolectric.buildActivity(LibraryStateHostActivity::class.java).setup()
        try {
            val fragment = LibraryFragment()
            controller.get().supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment, "library").commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            val first = ViewModelProvider(fragment)[LibraryViewModel::class.java]
            first.setFilter(FolderFilter.CustomTag("tag"))
            first.navigate(folder)
            first.imageSelection.setEnabled(true)
            val configuration = Configuration(controller.get().resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
            controller.configurationChange(configuration)
            shadowOf(Looper.getMainLooper()).idle()
            val restored = controller.get().supportFragmentManager.findFragmentByTag("library")!!
            val second = ViewModelProvider(restored)[LibraryViewModel::class.java]
            assertSame(first, second)
            assertEquals(folder, second.state.value.folder)
            assertEquals(FolderFilter.CustomTag("tag"), second.state.value.filter)
            assertTrue(second.imageSelection.state.value.enabled)
        } finally { controller.pause().stop().destroy() }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(condition())
    }
}
