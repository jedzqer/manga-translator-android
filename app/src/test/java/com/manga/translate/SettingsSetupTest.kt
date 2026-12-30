package com.manga.translate

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.network.LlmClient
import com.manga.translate.settings.*
import com.manga.translate.settings.ui.SettingsFragment
import com.manga.translate.settings.ui.SettingsNetworkController
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class SettingsSetupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = SettingsStore(context)

    @Test @Config(qualifiers = "pt-rBR-w320dp-h480dp-night")
    fun testConfirmationNamesEditedModelAndHidesCredentials() {
        val host = Robolectric.buildActivity(BatchSettingsTestActivity::class.java).setup()
        try {
            val activity = host.get()
            val provider = AiProvider(url = "https://example.test:8443/private-path", key = "private-key")
            val main = SavedAiModel(provider.id, "primary-model")
            val selected = SavedAiModel(provider.id, "selected-model")
            store.aiCatalog.update { AiModelCatalog(listOf(provider), listOf(main, selected), main.id) }
            val fragment = SettingsFragment()
            activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
            fragment.fragmentBinding.aiCatalogButton.performClick()
            fun latest() = ShadowDialog.getLatestDialog() as AlertDialog
            fun label(text: String) = (latest().window!!.decorView as ViewGroup).descendants
                .filterIsInstance<TextView>().first { it.text.toString() == text }
            val catalog = latest()
            (label(selected.name).parent as View).performClick()
            label(activity.getString(R.string.setup_save_test)).performClick()
            val confirmation = latest()
            val message = confirmation.findViewById<TextView>(android.R.id.message)!!.text.toString()
            assertTrue(message.contains(selected.name))
            assertTrue(message.contains("https://example.test:8443"))
            assertFalse(message.contains(main.name))
            assertFalse(message.contains(provider.key))
            assertFalse(message.contains("private-path"))
            confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            assertEquals(main.id, store.aiCatalog.load().main)
            catalog.dismiss()
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun cancellingFallbackSaveKeepsMainDraftAndExistingConsent() {
        val host = Robolectric.buildActivity(BatchSettingsTestActivity::class.java).setup()
        try {
            val activity = host.get()
            val provider = AiProvider(url = "https://example.test", key = "test")
            val main = SavedAiModel(provider.id, "initial-model")
            val draft = SavedAiModel(provider.id, "draft-model")
            val original = AiModelCatalog(listOf(provider), listOf(main, draft), main.id)
            store.aiCatalog.update { original }
            store.textFallback.save(original, listOf(draft))
            val fragment = SettingsFragment()
            activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
            fragment.fragmentBinding.aiRolesButton.performClick()
            val roles = ShadowDialog.getLatestDialog() as AlertDialog
            fun control(label: String) = (roles.window!!.decorView as ViewGroup).descendants
                .filterIsInstance<TextView>().first { it.isClickable && it.text.contains(label) }
            control(main.name).performClick()
            val choices = (ShadowDialog.getLatestDialog() as AlertDialog).listView
            val index = (0 until choices.count).first { choices.getItemAtPosition(it) == draft.name }
            choices.performItemClick(null, index, choices.adapter.getItemId(index))
            shadowOf(Looper.getMainLooper()).idle()
            control(activity.getString(R.string.text_fallback_settings)).performClick()
            val confirmation = ShadowDialog.getLatestDialog() as AlertDialog
            assertEquals(activity.getString(R.string.setup_save_roles),
                confirmation.findViewById<TextView>(android.R.id.message)!!.text.toString())
            confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(confirmation.isShowing)
            assertTrue(roles.isShowing)
            assertTrue(control(draft.name).isEnabled)
            assertEquals(original, store.aiCatalog.load())
            assertEquals(listOf(draft), store.textFallback.selected(original))

            roles.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(draft.id, store.aiCatalog.load().main)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun liveCheckUsesExplicitLocalProviderAndValidatesStructuredResponse() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val api = ApiSettings(server.url("/").toString(), "check-only", "demo")
            store.save(api.copy(modelName = "other", apiKey = "other-key"))
            val controller = SettingsNetworkController(LlmClient(context, store))
            val content = """{"items":[{"id":1,"translation":"OK"}],"glossary_used":{}}"""
            val response = JSONObject().put("choices", JSONArray().put(JSONObject()
                .put("message", JSONObject().put("content", content))))
            server.enqueue(MockResponse().setBody(response.toString()))
            controller.testTranslation(api)
            val request = server.takeRequest()
            assertEquals("/chat/completions", request.path)
            assertEquals("Bearer check-only", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("demo", body.getString("model"))
            assertTrue(body.getJSONArray("messages").toString().contains("Hello!"))
            assertEquals("other", store.load().modelName)
            server.enqueue(MockResponse().setBody(response.toString().replace("OK", "")))
            assertTrue(runCatching { controller.testTranslation(api) }.isFailure)
            server.enqueue(MockResponse().setBody(response.toString().replace("id\\\":1", "id\\\":2")))
            assertTrue(runCatching { controller.testTranslation(api) }.isFailure)
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody(response.toString()))
            assertTrue(runCatching { controller.testTranslation(api) }.isFailure)
            assertEquals(4, server.requestCount)
        }
    }
}
