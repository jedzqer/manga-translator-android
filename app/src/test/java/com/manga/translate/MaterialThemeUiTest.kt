package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.manga.translate.databinding.ActivityMainBinding
import com.manga.translate.databinding.FragmentLibraryBinding
import com.manga.translate.databinding.FragmentReadingBinding
import com.manga.translate.databinding.FragmentSettingsBinding
import com.manga.translate.settings.CustomThemeColors
import com.manga.translate.theming.CustomThemeUiApplier
import com.manga.translate.theming.ThemePaletteRuntime
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomnavigation.BottomNavigationView
import androidx.core.view.descendants
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MaterialThemeUiTest {
    @After
    fun clearPalette() = ThemePaletteRuntime.clear()

    @Test @Config(qualifiers = "ru-sw600dp-w1280dp-h800dp-night-mdpi")
    fun `tablet navigation fits across themes and window widths`() {
        val themes = listOf(
            R.style.Theme_MangaTranslator,
            R.style.Theme_MangaTranslator_Pastel,
            R.style.Theme_MangaTranslator_DeepSea,
            R.style.Theme_MangaTranslator_Retro,
            R.style.Theme_MangaTranslator_Custom_Light,
            R.style.Theme_MangaTranslator_Custom_Dark
        )
        for (theme in themes) {
            ThemePaletteRuntime.clear()
            if (theme == R.style.Theme_MangaTranslator_Custom_Light ||
                theme == R.style.Theme_MangaTranslator_Custom_Dark) {
                ThemePaletteRuntime.activate(CustomThemeColors.DEFAULT)
            }
            val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), theme)
            for (width in listOf(600, 800, 1280)) {
                val main = ActivityMainBinding.inflate(LayoutInflater.from(context))
                CustomThemeUiApplier.apply(main.root)
                main.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                main.root.layout(0, 0, width, 800)
                assertNavigation(main.mainNavigation)
                assertEquals(main.mainNavigation.top, main.mainPager.bottom)
                savePreview(main.root, "tablet-$theme-$width")
            }
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-notnight-mdpi")
    fun `Chinese Material UI fits a narrow light screen`() = verifyMaterialUi("zh-light")

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h640dp-night-mdpi")
    fun `traditional Chinese Material UI fits a narrow dark screen`() = verifyMaterialUi("hant-dark")

    @Test @Config(qualifiers = "en-w320dp-h640dp-notnight-mdpi")
    fun `English action labels wrap without overlapping`() = verifyMaterialUi("en-light")

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-notnight-mdpi")
    fun `Chinese retro UI renders with classic Windows 95 colors`() =
        verifyMaterialUi("zh-retro", R.style.Theme_MangaTranslator_Retro)

    @Test @Config(qualifiers = "pt-rBR-w320dp-h640dp-notnight-mdpi")
    fun `Portuguese Material UI remains scrollable`() = verifyMaterialUi("pt-light")

    @Test @Config(qualifiers = "ru-w320dp-h640dp-night-mdpi")
    fun `Russian labels fit the dark Material UI`() = verifyMaterialUi("ru-dark")

    @Test @Config(qualifiers = "en-w320dp-h640dp-notnight-mdpi")
    fun `custom colors preserve action tiles switches and transparent reader controls`() {
        val palette = ThemePaletteRuntime.activate(CustomThemeColors.DEFAULT)
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_MangaTranslator_Custom_Light)
        val inflater = LayoutInflater.from(context)
        val library = FragmentLibraryBinding.inflate(inflater)
        val settings = FragmentSettingsBinding.inflate(inflater)
        val reader = FragmentReadingBinding.inflate(inflater)
        val main = ActivityMainBinding.inflate(inflater)
        CustomThemeUiApplier.apply(main.root)
        assertEquals(palette.heroStart, main.mainNavigation.itemActiveIndicatorColor!!.defaultColor)
        assertEquals(palette.surface, main.mainNavigation.backgroundTintList!!.defaultColor)
        val actionBackground = library.importCbzButton.background
        val switchBackground = settings.modelIoLoggingSwitch.background
        val readerBackground = reader.readingAddButton.background
        CustomThemeUiApplier.apply(library.root)
        CustomThemeUiApplier.apply(settings.root)
        CustomThemeUiApplier.apply(reader.root)
        assertSame(actionBackground, library.importCbzButton.background)
        assertEquals(palette.buttonFill, library.importCbzButton.backgroundTintList!!.defaultColor)
        assertEquals(palette.mutedForeground, settings.themeButton.iconTint!!.defaultColor)
        assertEquals(Color.TRANSPARENT, settings.themeButton.backgroundTintList!!.defaultColor)
        assertEquals(Color.WHITE, reader.readingAddButton.iconTint!!.defaultColor)
        assertSame(switchBackground, settings.modelIoLoggingSwitch.background)
        assertSame(readerBackground, reader.readingAddButton.background)
        settings.themeButton.isEnabled = false
        assertEquals(palette.mutedForeground, settings.themeButton.currentTextColor)
        settings.themeButton.isEnabled = true
        assertEquals(palette.foreground, settings.themeButton.currentTextColor)
        assertEquals(palette.buttonText, library.importCbzButton.currentTextColor)
        assertTrue(ColorUtils.calculateContrast(palette.heroText, palette.heroStart) >= 4.5)
    }

    private fun verifyMaterialUi(name: String, theme: Int = R.style.Theme_MangaTranslator) {
        ThemePaletteRuntime.clear()
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), theme)
        val inflater = LayoutInflater.from(context)
        val main = ActivityMainBinding.inflate(inflater)
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(theme)
        controller.setup().get().setContentView(main.root)
        main.mainNavigation.selectedItemId = R.id.nav_library
        val library = FragmentLibraryBinding.inflate(inflater)
        val tileBackground = library.importCbzButton.background
        CustomThemeUiApplier.apply(library.root)
        assertSame(tileBackground, library.importCbzButton.background)

        // Render the actual page resources in the activity layout without starting
        // the translation services or the activity's network/update lifecycle.
        val pager = main.mainPager
        val page = FrameLayout(context).apply { id = pager.id }
        val params = pager.layoutParams
        main.root.removeView(pager)
        main.root.addView(page, params)
        page.addView(library.root)
        measure(main.root)
        listOf(library.importEhviewerButton, library.importCbzButton,
            library.floatingTranslateButton, library.tutorialButton).forEach(::assertTextFits)
        savePreview(main.root, "$name-library")
        assertNavigation(main.mainNavigation)
        assertEquals(main.mainNavigation.top, page.bottom)
        main.mainNavigation.selectedItemId = R.id.nav_settings
        val secondRowTop = topIn(main.root, library.floatingTranslateButton)
        listOf(library.importEhviewerButton, library.importCbzButton).forEach { first ->
            val firstBottom = topIn(main.root, first) + first.height
            assertTrue("Second row $secondRowTop follows ${first.text} bottom $firstBottom",
                secondRowTop >= firstBottom)
        }

        val settings = FragmentSettingsBinding.inflate(inflater)
        // Exercise the Android 17 permission entry with every locale on a narrow screen.
        settings.localNetworkPermissionButton.visibility = View.VISIBLE
        page.removeAllViews()
        page.addView(settings.root)
        measure(main.root)
        assertTrue(settings.root.getChildAt(0).height > settings.root.height)
        assertTextFits(settings.themeButton)
        assertTextFits(settings.localNetworkPermissionButton)
        val checked = settings.modelIoLoggingSwitch.isChecked
        settings.modelIoLoggingSwitch.performClick()
        assertEquals(!checked, settings.modelIoLoggingSwitch.isChecked)
        savePreview(main.root, "$name-settings")
        settings.root.fullScroll(View.FOCUS_DOWN)
        assertTrue(settings.root.scrollY > 0)

        val readingSettings = library.folderReadingSettings
        (readingSettings.parent as android.view.ViewGroup).removeView(readingSettings)
        page.removeAllViews()
        val readingScroll = android.widget.ScrollView(context)
        page.addView(readingScroll)
        readingScroll.addView(readingSettings)
        readingSettings.visibility = View.VISIBLE
        measure(main.root)
        assertTextFits(library.folderBubbleLayoutButton)
        library.folderBubbleLayoutButton.performClick()
        savePreview(main.root, "$name-reading-settings")

        val translationSettings = library.folderTranslationSettings
        (translationSettings.parent as android.view.ViewGroup).removeView(translationSettings)
        page.removeAllViews()
        val scroll = android.widget.ScrollView(context)
        page.addView(scroll)
        scroll.addView(translationSettings)
        measure(main.root)
        val labels = listOf(library.folderFullTranslateLabel,
            library.folderGlossaryProcessingLabel, library.folderVlDirectTranslateLabel,
            library.folderOnlyTranslateBubblesLabel)
        val helpButtons = listOf(library.folderFullTranslateInfo,
            library.folderGlossaryProcessingInfo, library.folderVlDirectTranslateInfo,
            library.folderOnlyTranslateBubblesInfo)
        val switches = listOf(library.folderFullTranslateSwitch,
            library.folderGlossaryProcessingSwitch, library.folderVlDirectTranslateSwitch,
            library.folderOnlyTranslateBubblesSwitch)
        labels.indices.forEach { index ->
            val label = labels[index]
            val help = helpButtons[index]
            val switch = switches[index]
            assertTextFits(label)
            assertTrue(help.width >= 48 && help.height >= 48)
            assertTrue(label.right <= help.left)
            assertTrue(help.right <= switch.left)
            assertTrue(switch.right <= (switch.parent as View).width)
            assertFalse(help.contentDescription.isNullOrBlank())
            val before = switch.isChecked
            switch.performClick()
            assertEquals(!before, switch.isChecked)
        }
        savePreview(main.root, "$name-translation-settings")
        controller.pause().stop().destroy()
    }

    private fun assertNavigation(navigation: BottomNavigationView) {
        val checked = intArrayOf(android.R.attr.state_checked)
        val selectedIcon = navigation.itemIconTintList!!.getColorForState(checked, Color.MAGENTA)
        assertTrue(ColorUtils.calculateContrast(selectedIcon, navigation.itemActiveIndicatorColor!!.defaultColor) >= 4.5)
        val items = listOf(R.id.nav_reading, R.id.nav_library, R.id.nav_settings)
        assertEquals(items.size, navigation.menu.size())
        items.forEachIndexed { position, id ->
            assertEquals(id, navigation.menu.getItem(position).itemId)
            navigation.selectedItemId = id
            assertEquals(id, navigation.selectedItemId)
            // Selection changes the label typeface and requests another layout pass.
            navigation.measure(
                View.MeasureSpec.makeMeasureSpec(navigation.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(navigation.height, View.MeasureSpec.EXACTLY)
            )
            navigation.layout(navigation.left, navigation.top, navigation.right, navigation.bottom)
            val labels = navigation.descendants.filterIsInstance<TextView>()
                .filter { it.visibility == View.VISIBLE && it.width > 0 }.toList()
            assertEquals(items.size, labels.size)
            labels.forEach(::assertTextFits)
            val item = navigation.findViewById<View>(id)
            assertTrue(item.width >= 48 && item.height >= 48)
            val bounds = android.graphics.Rect(0, 0, item.width, item.height)
            navigation.offsetDescendantRectToMyCoords(item, bounds)
            assertTrue(bounds.left >= 0 && bounds.right <= navigation.width)
            assertTrue(bounds.top >= 0 && bounds.bottom <= navigation.height)
        }
    }

    private fun topIn(root: View, view: View): Int {
        var top = 0
        var current: View = view
        while (current !== root) {
            top += current.top
            current = current.parent as View
        }
        return top
    }

    private fun measure(root: View) {
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun assertTextFits(view: TextView) {
        assertTrue("${view.text} has a layout", view.lineCount > 0)
        assertTrue("${view.text} fits vertically",
            view.height >= view.layout.height + view.compoundPaddingTop + view.compoundPaddingBottom)
        repeat(view.lineCount) { assertEquals(0, view.layout.getEllipsisCount(it)) }
    }

    private fun savePreview(view: View, name: String) {
        val output = File("build/reports/material-ui/$name.png")
        output.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val colors = view.context.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground))
        canvas.drawColor(colors.getColor(0, Color.WHITE))
        colors.recycle()
        view.draw(canvas)
        output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
