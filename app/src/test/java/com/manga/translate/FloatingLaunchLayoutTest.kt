package com.manga.translate

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import android.widget.Spinner
import com.manga.translate.model.BubbleLayoutMode
import com.manga.translate.library.LibraryDialogs
import com.manga.translate.model.TranslationLanguage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class FloatingLaunchLayoutTest {
    @Test @Config(qualifiers = "ru-w320dp-h480dp-night")
    fun `launch selection confirms orientation and cancel discards draft`() = checkDialog()

    @Test @Config(qualifiers = "pt-rBR-w320dp-h480dp-notnight")
    fun `launch selection supports narrow light screen`() = checkDialog()

    @Test @Config(qualifiers = "zh-rTW-w320dp-h480dp-night")
    fun chineseTargetCanSelectDirection() = checkDialog()

    private fun checkDialog() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MangaTranslator)
        controller.setup()
        var selected: BubbleLayoutMode? = null
        fun show(): AlertDialog {
            LibraryDialogs().showLanguageSettingConfirmDialog(activity, TranslationLanguage.entries,
                TranslationLanguage.JA_TO_ZH, BubbleLayoutMode.AUTO) { _, horizontal -> selected = horizontal }
            return ShadowDialog.getLatestDialog() as AlertDialog
        }
        fun spinner(view: View): Spinner? {
            if (view is Spinner) return view
            if (view is ViewGroup) repeat(view.childCount) { spinner(view.getChildAt(it))?.let { return it } }
            return null
        }
        try {
            var dialog = show()
            val picker = spinner(dialog.window!!.decorView)
            val allowsDirection = activity.resources.configuration.locales[0].language == "zh"
            assertEquals(allowsDirection, picker != null)
            picker?.let {
                assertEquals(BubbleLayoutMode.AUTO.ordinal, it.selectedItemPosition)
                it.setSelection(BubbleLayoutMode.VERTICAL.ordinal)
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(selected)
            dialog = show()
            spinner(dialog.window!!.decorView)?.setSelection(BubbleLayoutMode.VERTICAL.ordinal)
            assertEquals(TranslationLanguage.entries.size, dialog.listView.adapter.count)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(if (allowsDirection) BubbleLayoutMode.VERTICAL else BubbleLayoutMode.AUTO, selected)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
