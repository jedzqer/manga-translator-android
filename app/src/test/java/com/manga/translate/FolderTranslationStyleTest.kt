package com.manga.translate

import com.manga.translate.model.BubbleLayoutMode
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.manga.translate.library.LibraryPreferencesGateway
import com.manga.translate.library.LibraryRepository
import com.manga.translate.model.ApiFormat
import com.manga.translate.network.PayloadBuilder
import com.manga.translate.settings.ApiSettings
import com.manga.translate.settings.SettingsStore
import com.manga.translate.platform.PromptAssetResolver
import com.manga.translate.storage.BackupLibraryPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import com.manga.translate.rendering.TypesetOverlays
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class FolderTranslationStyleTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val repository = LibraryRepository(context)
    private val prefs = context.getSharedPreferences("folder_style_test", Context.MODE_PRIVATE)
    private val gateway = LibraryPreferencesGateway(context, prefs, repository)

    @Test
    fun obsoleteTypesettingIsDisabledBeforeCleanupAndNewWorkSurvivesCleanup() {
        val root = File(context.cacheDir, "typeset-upgrade-test").apply { mkdirs() }
        try {
            val folder = File(root, "chapter")
            val legacyKey = "folder_typeset_" + folder.absolutePath
            prefs.edit().putBoolean(legacyKey, true).apply()
            val old = File(root, "typeset_v8").apply { mkdirs() }
            File(old, "old.patch").writeText("old")
            val current = File(root, TypesetOverlays.CACHE_DIRECTORY).apply { mkdirs() }
            val patch = File(current, "new.patch").apply { writeText("new") }
            val unrelated = File(root, "other").apply { mkdirs() }

            assertFalse(gateway.isTypesettingEnabled(folder))
            gateway.setTypesettingEnabled(folder, true)
            val upgraded = BackupLibraryPreferences.library(prefs.all)
            TypesetOverlays.clearObsoleteCaches(root)

            assertFalse(upgraded.containsKey(legacyKey))
            assertEquals(prefs.all - legacyKey, upgraded)
            assertFalse(old.exists())
            assertTrue(patch.isFile)
            assertTrue(unrelated.isDirectory)
            assertTrue(gateway.isTypesettingEnabled(folder))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "zh-rCN")
    fun `text orientation follows collection and survives preference migration`() {
        val collection = requireNotNull(repository.createCollection("layout_${System.nanoTime()}"))
        val chapter = requireNotNull(repository.createChildFolder(collection, "chapter"))
        val target = requireNotNull(repository.createCollection("layout_target_${System.nanoTime()}"))
        try {
            prefs.edit().putBoolean("reading_horizontal_text_" + collection.absolutePath, false).apply()
            val original = gateway.getBubbleLayoutMode(collection)
            assertEquals(BubbleLayoutMode.AUTO, original)
            gateway.setBubbleLayoutMode(collection, BubbleLayoutMode.VERTICAL)
            assertEquals(BubbleLayoutMode.VERTICAL, gateway.getBubbleLayoutMode(chapter))
            gateway.migrateFolderSettings(collection, target)
            assertEquals(BubbleLayoutMode.VERTICAL, gateway.getBubbleLayoutMode(target))
            gateway.clearFolderSettings(target)
            assertEquals(original, gateway.getBubbleLayoutMode(target))
        } finally {
            collection.deleteRecursively()
            target.deleteRecursively()
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w320dp-h480dp-night")
    fun `narrow dark dialog preserves draft on cancel and saves local or global selection`() {
        checkDialog()
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w320dp-h480dp-notnight")
    fun `narrow light dialog supports long text and explicit empty style`() {
        checkDialog()
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "zh-rTW-w320dp-h480dp-night-mdpi")
    fun narrowDarkLayoutChoices() = checkLayoutChoices()

    @Test
    @org.robolectric.annotation.Config(qualifiers = "zh-rCN-w320dp-h480dp-notnight-mdpi")
    fun narrowLightLayoutChoices() = checkLayoutChoices()

    private fun checkLayoutChoices() {
        val controller = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java)
        controller.get().setTheme(R.style.Theme_MangaTranslator)
        val activity = controller.setup().get()
        try {
            var mode = BubbleLayoutMode.HORIZONTAL
            fun open(): androidx.appcompat.app.AlertDialog {
                com.manga.translate.library.LibraryDialogs().showFolderBubbleLayoutDialog(activity, mode) { mode = it }
                return org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            }
            val dialog = open()
            val list = dialog.listView
            val decor = dialog.window!!.decorView
            val exact = android.view.View.MeasureSpec.EXACTLY
            decor.measure(android.view.View.MeasureSpec.makeMeasureSpec(320, exact),
                android.view.View.MeasureSpec.makeMeasureSpec(320, exact))
            decor.layout(0, 0, 320, 320)
            assertEquals(BubbleLayoutMode.HORIZONTAL.ordinal, list.checkedItemPosition)
            assertEquals(BubbleLayoutMode.entries.map { activity.getString(it.labelRes) },
                (0 until list.count).map { list.getItemAtPosition(it) })
            val auto = BubbleLayoutMode.AUTO.ordinal
            list.setSelection(auto)
            list.performItemClick(list.adapter.getView(auto, null, list), auto, list.adapter.getItemId(auto))
            assertEquals(BubbleLayoutMode.AUTO, mode)
            val reopened = open()
            assertEquals(auto, reopened.listView.checkedItemPosition)
            reopened.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            assertEquals(BubbleLayoutMode.AUTO, mode)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun checkDialog() {
        val controller = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MangaTranslator)
        controller.setup()
        val folder = requireNotNull(repository.createFolder("dialog_${System.nanoTime()}"))
        val longStyle = "Long style 文风描述 ".repeat(200)
        fun show() = com.manga.translate.library.showFolderTranslationStyleDialog(activity, folder, gateway, longStyle)
        try {
            var dialog = show()
            var toggle = dialog.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.follow_global_style)!!
            var input = dialog.findViewById<android.widget.EditText>(R.id.folder_style_input)!!
            assertTrue(toggle.isChecked)
            assertFalse(input.isEnabled)
            assertEquals(longStyle, input.text.toString())
            toggle.isChecked = false
            assertTrue(input.isEnabled)
            input.setText("draft")
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(gateway.getTranslationStyle(folder))
            dialog = show()
            toggle = dialog.findViewById(R.id.follow_global_style)!!
            input = dialog.findViewById(R.id.folder_style_input)!!
            toggle.isChecked = false
            input.setText("")
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("", gateway.getTranslationStyle(folder))
            dialog = show()
            toggle = dialog.findViewById(R.id.follow_global_style)!!
            assertFalse(toggle.isChecked)
            toggle.isChecked = true
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(gateway.getTranslationStyle(folder))
        } finally {
            gateway.clearFolderSettings(folder)
            folder.deleteRecursively()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `collection style inherits global dynamically and supports explicit empty override`() {
        val collection = requireNotNull(repository.createCollection("styles_${System.nanoTime()}"))
        val chapter = requireNotNull(repository.createChildFolder(collection, "chapter"))
        try {
            assertNull(gateway.getTranslationStyle(chapter))
            assertEquals("global", gateway.resolveTranslationStyle(chapter, "global"))
            gateway.setTranslationStyle(collection, " local ")
            assertEquals("local", gateway.resolveTranslationStyle(chapter, "changed global"))
            gateway.setTranslationStyle(collection, "")
            assertEquals("", gateway.resolveTranslationStyle(chapter, "global"))
            gateway.setTranslationStyle(collection, null)
            assertEquals("changed global", gateway.resolveTranslationStyle(chapter, "changed global"))
        } finally {
            gateway.clearFolderSettings(collection)
            collection.deleteRecursively()
        }
    }

    @Test
    fun `folder style migrates and clears with folder preferences`() {
        val from = requireNotNull(repository.createFolder("style_from_${System.nanoTime()}"))
        val to = requireNotNull(repository.createFolder("style_to_${System.nanoTime()}"))
        try {
            gateway.setTranslationStyle(from, "local")
            gateway.migrateFolderSettings(from, to)
            assertNull(gateway.getTranslationStyle(from))
            assertEquals("local", gateway.getTranslationStyle(to))
            gateway.clearFolderSettings(to)
            assertNull(gateway.getTranslationStyle(to))
        } finally {
            from.deleteRecursively()
            to.deleteRecursively()
        }
    }

    @Test
    fun `text and image requests isolate local style across all protocols`() {
        val store = SettingsStore(context)
        store.saveTranslationStyle("GLOBAL_STYLE_SENTINEL")
        val builder = PayloadBuilder(context, store)
        for (format in ApiFormat.entries) {
            val settings = ApiSettings("https://example.com", "key", "model", format)
            for (style in listOf("LOCAL_STYLE_SENTINEL", "", null, "OTHER_STYLE_SENTINEL")) {
                val request = settings.copy(translationStyle = style)
                val text = builder.buildPayload(request, "model", "prompts/llm_prompts.json", format, "hello").toString()
                val image = builder.buildImageTranslationPayload(request, "model", "image", "prompts/vl_bubble_prompts.json", format).toString()
                for (payload in listOf(text, image)) {
                    assertEquals(style == null, payload.contains("GLOBAL_STYLE_SENTINEL"))
                    assertEquals(style == "LOCAL_STYLE_SENTINEL", payload.contains("LOCAL_STYLE_SENTINEL"))
                    assertEquals(style == "OTHER_STYLE_SENTINEL", payload.contains("OTHER_STYLE_SENTINEL"))
                }
            }
        }
        assertEquals("GLOBAL_STYLE_SENTINEL", store.loadTranslationStyle())
    }

    @Test
    fun `translation requests preserve the example messages shown in each bundled template`() {
        val textModes = listOf("llm_prompts", "llm_prompts_FullTrans", "float_llm_prompts")
        val imageModes = listOf("vl_bubble_prompts", "vl_page_prompts")
        val locales = listOf("" to "zh-CN", "_en" to "en", "" to "zh-TW",
            "_en" to "pt-BR", "_en" to "ru")
        val input = """{"items":[{"id":0,"text":"PAGE_INPUT_SENTINEL"}]}"""
        for (mode in textModes + imageModes) for ((locale, language) in locales) {
            val localizedContext = context.createConfigurationContext(
                Configuration(context.resources.configuration).apply {
                    setLocales(LocaleList(Locale.forLanguageTag(language)))
                })
            val builder = PayloadBuilder(localizedContext, SettingsStore(localizedContext))
            val asset = "prompts/$mode$locale.json"
            val template = JSONObject(localizedContext.assets.open(asset).bufferedReader().use { it.readText() })
            val examples = template.getJSONArray("example_messages")
            assertEquals(asset, "user", examples.getJSONObject(0).getString("role"))
            assertEquals(asset, "assistant", examples.getJSONObject(1).getString("role"))
            assertTrue(asset, examples.getJSONObject(1).getString("content").contains("{{STYLE_HINT}}"))
            for (format in ApiFormat.entries) for (style in listOf("", "STYLE \"quoted\"\n中文")) {
                val settings = ApiSettings("https://example.com", "key", "model", format, translationStyle = style)
                val payload = if (mode in textModes) {
                    builder.buildPayload(settings, "model", asset, format, input)
                } else {
                    builder.buildImageTranslationPayload(settings, "model", "image", asset, format,
                        requestedIds = if (mode == "vl_page_prompts") listOf(0) else null)
                }
                val (messages, offset) = when (format) {
                    ApiFormat.OPENAI_COMPATIBLE -> payload.getJSONArray("messages") to 1
                    ApiFormat.OPENAI_RESPONSES -> payload.getJSONArray("input") to 0
                    ApiFormat.GEMINI -> payload.getJSONArray("contents") to 0
                }
                val label = "$asset / $format"
                assertEquals(label, offset + examples.length() + 1, messages.length())
                for (index in 0 until examples.length()) {
                    val expected = examples.getJSONObject(index)
                    val message = messages.getJSONObject(offset + index)
                    val role = expected.getString("role")
                    assertEquals(label, if (format == ApiFormat.GEMINI && role == "assistant") "model" else role,
                        message.getString("role"))
                    val content = if (format == ApiFormat.GEMINI) {
                        message.getJSONArray("parts").getJSONObject(0).getString("text")
                    } else message.getString("content")
                    assertEquals(
                        label,
                        expected.getString("content")
                            .replace("{{STYLE_HINT}}", style)
                            .replace("{{TARGET_LANGUAGE}}", PromptAssetResolver.translationTargetDisplayName(localizedContext)),
                        content
                    )
                }
                val finalMessage = messages.getJSONObject(messages.length() - 1)
                val finalText = when {
                    format == ApiFormat.GEMINI -> finalMessage.getJSONArray("parts").getJSONObject(0).getString("text")
                    mode in imageModes -> finalMessage.getJSONArray("content").getJSONObject(0).getString("text")
                    else -> finalMessage.getString("content")
                }
                assertEquals(label, "user", finalMessage.getString("role"))
                assertTrue(
                    label,
                    finalText.startsWith(
                        template.getString("user_prompt_prefix").replace(
                            "{{TARGET_LANGUAGE}}",
                            PromptAssetResolver.translationTargetDisplayName(localizedContext)
                        )
                    )
                )
                if (mode in textModes) assertTrue(label, finalText.endsWith(input))
                if (style.isNotEmpty()) assertFalse(label, finalText.contains(style))
            }
        }
    }
}
