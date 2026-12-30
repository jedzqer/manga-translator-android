package com.manga.translate

import android.content.Intent
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import com.manga.translate.di.appContainer
import com.manga.translate.library.LibraryFragment
import com.manga.translate.library.LibraryStateHostActivity
import com.manga.translate.settings.ApiSettings
import com.manga.translate.settings.ui.SettingsFragment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-w320dp-h480dp-night")
class SetupGuideTest {
    @Test fun enteringGuideDeliversItOnceAndClosingItFinishesSetup() {
        val host = Robolectric.buildActivity(BatchSettingsTestActivity::class.java).setup()
        try {
            val activity = host.get()
            activity.intent = Intent(Intent.ACTION_MAIN)
            fun show(fragment: androidx.fragment.app.Fragment) {
                activity.supportFragmentManager.beginTransaction()
                    .replace(android.R.id.content, fragment).commitNow()
                shadowOf(Looper.getMainLooper()).idle()
            }
            show(LibraryFragment())
            val welcome = ShadowDialog.getLatestDialog() as AlertDialog
            welcome.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(welcome.isShowing)
            assertTrue(activity.appContainer.settingsStore.hasShownTutorialPrompt())

            // This host has no pager. Attach the destination after the user accepts the prompt.
            show(SettingsFragment())
            val guide = ShadowDialog.getLatestDialog() as AlertDialog
            assertNotSame(welcome, guide)
            assertTrue(guide.isShowing)
            val done = guide.getButton(AlertDialog.BUTTON_POSITIVE)
            assertEquals(activity.getString(R.string.setup_done), done.text.toString())
            assertFalse(guide.getButton(AlertDialog.BUTTON_NEGATIVE).isShown)
            done.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(guide.isShowing)
            show(LibraryFragment())
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            show(SettingsFragment())
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun firstLaunchIsSkippable() = launch(Intent.ACTION_MAIN, false, true)
    @Test fun sharesDoNotTriggerSetup() = launch(Intent.ACTION_SEND, false, false)
    @Test fun configuredUsersAreNotPrompted() = launch(Intent.ACTION_MAIN, true, false)

    @Test fun previousPromptIsRespected() = launch(Intent.ACTION_MAIN, false, false, prompted = true)
    @Test fun cancelAlsoDismissesPermanently() = launch(Intent.ACTION_MAIN, false, true, cancel = true)

    private fun launch(action: String, configured: Boolean, expectPrompt: Boolean,
        prompted: Boolean = false, cancel: Boolean = false) {
        val controller = Robolectric.buildActivity(LibraryStateHostActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.intent = Intent(action)
            val store = activity.appContainer.settingsStore
            if (prompted) store.markTutorialPromptShown()
            if (configured) store.save(ApiSettings("https://one.invalid", "test", "model"))
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, LibraryFragment(), "library").commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertEquals(expectPrompt, dialog?.isShowing == true)
            if (action == Intent.ACTION_SEND) assertFalse(store.hasShownTutorialPrompt())
            if (expectPrompt) {
                val skip = dialog!!.getButton(AlertDialog.BUTTON_NEGATIVE)
                assertEquals(activity.getString(R.string.setup_skip), skip.text.toString())
                assertFalse(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isShown)
                if (cancel) dialog.cancel() else skip.performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(dialog.isShowing)
                assertTrue(store.hasShownTutorialPrompt())
                activity.supportFragmentManager.beginTransaction()
                    .replace(android.R.id.content, LibraryFragment(), "second").commitNow()
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
