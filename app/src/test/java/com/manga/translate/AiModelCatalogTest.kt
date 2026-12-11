package com.manga.translate

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.ThinkingLength
import com.manga.translate.network.EndpointBuilder
import com.manga.translate.network.RequestProtocolCapabilities
import com.manga.translate.network.ModelsDevDirectory
import com.manga.translate.network.PayloadBuilder
import com.manga.translate.settings.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AiModelCatalogTest {
    @Test fun previouslyRestoredBrokenCatalogCanBeOpenedWithoutOverwritingIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        val broken = """{"providers":[],"models":[],"main":"missing"}"""
        prefs.edit().putString(AiModelCatalogStore.KEY, broken).commit()
        val store = SettingsStore(context)
        assertNull(store.visualTranslationModel())
        assertTrue(store.aiCatalog.load().models.isEmpty())
        assertEquals(broken, prefs.getString(AiModelCatalogStore.KEY, null))
    }

    @Test fun endpointAndProtocolChangesRequireFreshCapabilities() {
        val provider = AiProvider(url = "https://first.example", key = "key")
        val model = SavedAiModel(provider.id, "default", capabilities = ModelCapabilities(
            vision = true, reasoning = true, efforts = listOf("high"), limits = ModelContextLimits(2000)))
        val catalog = AiModelCatalog(providers = listOf(provider)).save(model).copy(vl = model.id, ocr = model.id)
        val rotated = provider.withConnection(provider.url, "new-key", provider.format, 90, 2)
        assertEquals(model.capabilities, catalog.saveProvider(provider.id, rotated).model(model.id)?.capabilities)
        for (changed in listOf(
            provider.withConnection("https://other.example", provider.key, provider.format, 90, 2),
            provider.withConnection(provider.url, provider.key, ApiFormat.GEMINI, 90, 2)
        )) {
            val updated = catalog.saveProvider(provider.id, changed)
            assertNotEquals(provider.id, changed.id)
            assertEquals(changed.api(model.name), updated.api(updated.main))
            assertEquals(ModelCapabilities(), updated.model(model.id)?.capabilities)
            assertNull(updated.visionApi(updated.vl))
            assertNull(updated.ocr)
        }
    }

    @Test fun geminiFullEndpointUsesSelectedModelAndListsFromVersionRoot() {
        val endpoint = "https://gateway.example/proxy/v1/models/A:generateContent?tenant=7"
        assertEquals("https://gateway.example/proxy/v1/models/B:generateContent?tenant=7&key=k",
            EndpointBuilder.buildGeminiGenerateEndpoint(endpoint, "models/B", "k"))
        assertEquals("https://gateway.example/proxy/v1/models?tenant=7&key=k",
            EndpointBuilder.buildGeminiModelsEndpoint(endpoint, "k"))
    }

    @Test fun migratedExplicitOffSurvivesEditingVisionAndReachesChatGateway() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        store.save(ApiSettings("https://gateway.example", "key", "old"))
        store.saveLlmParameters(LlmParameterSettings(enableThinking = false))
        store.aiCatalog.update { catalog ->
            val model = requireNotNull(catalog.model(catalog.main))
            catalog.save(model.withEdits(model.capabilities.copy(vision = true), model.parameters))
        }
        val api = store.load()
        val payload = PayloadBuilder(context, store).buildPayload(api, api.modelName,
            "prompts/llm_prompts.json", api.apiFormat, "test")
        assertEquals(false, payload.getBoolean("enable_thinking"))
    }

    @Test fun geminiBudgetControlsAndResponsesEffortControlsMatchPayloads() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        fun payload(provider: AiProvider, name: String, params: LlmParameterSettings): org.json.JSONObject {
            val model = SavedAiModel(provider.id, name, parameters = params)
            store.aiCatalog.update { AiModelCatalog(providers = listOf(provider)).save(model) }
            val api = store.load()
            return PayloadBuilder(context, store).buildPayload(api, name, "prompts/llm_prompts.json", api.apiFormat, "test")
        }
        val gemini = AiProvider(url = "https://generativelanguage.googleapis.com/v1beta", format = ApiFormat.GEMINI)
        val name = "gemini-2.5-pro"
        val budget = RequestProtocolCapabilities.resolve(gemini.api(name))
        assertTrue(budget.supportsThinkingBudget)
        assertFalse(budget.supportsNamedEffort)
        val geminiPayload = payload(gemini, name, LlmParameterSettings(enableThinking = true, thinkingLength = ThinkingLength.HIGH))
        assertEquals(24576, geminiPayload.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getInt("thinkingBudget"))
        val responses = AiProvider(url = "https://gateway.example/v1", format = ApiFormat.OPENAI_RESPONSES)
        val levels = RequestProtocolCapabilities.resolve(responses.api("model"))
        assertFalse(levels.supportsThinkingBudget)
        assertTrue(levels.supportsNamedEffort)
        for (effort in listOf(null, "high", "max")) {
            val result = payload(responses, "model", LlmParameterSettings(effort = effort))
            if (effort == null) assertFalse(result.has("reasoning"))
            else assertEquals(effort, result.getJSONObject("reasoning").getString("effort"))
        }
    }

    @Test fun directoryUsesRawIdAndEndpointAndPreservesUnknownFields() {
        val json = """{
            "gateway":{"models":{"model/id":{"reasoning":false,"modalities":{"input":["text"]}}},"api":"https://gateway.example/v1"},
            "deepseek":{"api":null,"models":{"model/id":{"reasoning":true,"limit":{"context":1000,"output":400},
                "reasoning_options":[{"type":"effort","values":["high","max"]}]}}}
        }"""
        val official = ModelsDevDirectory.parse(json.reader(), "https://api.deepseek.com/v1", "model/id")!!
        assertNull(official.vision)
        assertEquals(true, official.reasoning)
        assertEquals(listOf("high", "max"), official.efforts)
        assertEquals(ModelContextLimits(null, 400, 1000), official.limits)
        val gateway = ModelsDevDirectory.parse(json.reader(), "https://gateway.example/v2", "model/id")!!
        assertEquals(false, gateway.vision)
        assertNull(ModelsDevDirectory.parse(json.reader(), "https://other.example", "model/id"))
        assertNull(ModelsDevDirectory.parse(json.reader(), "https://gateway.example", "unknown"))
    }

    @Test fun upgradePreservesResponsesEffortAndSeparateOcrConnection() {
        val store = SettingsStore(ApplicationProvider.getApplicationContext<Context>())
        store.save(ApiSettings("https://api.openai.com/v1", "main-key", "gpt-5.2", ApiFormat.OPENAI_RESPONSES))
        store.saveLlmParameters(LlmParameterSettings(enableThinking = true, thinkingLength = ThinkingLength.XHIGH))
        store.saveOcrApiSettings(store.loadOcrApiSettings().copy(useLocalOcr = false, modelName = "vision",
            apiKey = "ocr-key", timeoutSeconds = 83))

        val catalog = store.aiCatalog.load()
        val main = requireNotNull(catalog.model(catalog.main))
        assertEquals("xhigh", main.parameters.effort)
        assertEquals(listOf("xhigh"), main.capabilities.efforts)
        assertNull(main.capabilities.vision)
        val ocr = store.loadResolvedOcrApiSettings()
        assertEquals("vision", ocr.modelName)
        assertEquals("ocr-key", ocr.apiKey)
        assertEquals("https://api.openai.com/v1", ocr.apiUrl)
        assertEquals(ApiFormat.OPENAI_COMPATIBLE, ocr.format)
        assertEquals(83, ocr.timeoutSeconds)
        assertNull(store.visualTranslationModel())
    }

    @Test fun rolesAndEffortSurviveReloadAndUseSelectedProtocol() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        val textProvider = AiProvider(url = "https://text.example/v1", key = "key")
        val visionProvider = AiProvider(url = "https://vision.example/v1", key = "vision-key",
            format = ApiFormat.OPENAI_RESPONSES, timeout = 97, retries = 3)
        val text = SavedAiModel(textProvider.id, "same")
        val vision = SavedAiModel(visionProvider.id, "same",
            capabilities = ModelCapabilities(true, true, listOf("high", "max")),
            parameters = LlmParameterSettings(effort = "max", thinkingLength = ThinkingLength.LOW))
        store.aiCatalog.update { AiModelCatalog(providers = listOf(textProvider, visionProvider))
            .save(text).save(vision).copy(vl = vision.id, ocr = vision.id) }

        val reloaded = SettingsStore(context)
        val catalog = reloaded.aiCatalog.load()
        assertEquals("text.example / same", catalog.label(text))
        assertEquals("vision.example / same", catalog.label(vision))
        assertEquals(textProvider.api("same"), reloaded.load())
        val visual = reloaded.visualTranslationModel()!!
        assertEquals(visionProvider.api("same"), visual)
        assertEquals(97000, reloaded.timeoutMs(visual))
        val ocr = reloaded.loadResolvedOcrApiSettings()
        assertEquals(visionProvider.id, ocr.providerId)
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val payload = try { PayloadBuilder(context, reloaded).buildImageOcrPayload(ocr, bitmap) } finally { bitmap.recycle() }
        assertEquals("same", payload.getString("model"))
        assertTrue(payload.has("input"))
        assertEquals("max", payload.getJSONObject("reasoning").getString("effort"))

        reloaded.aiCatalog.update { it.save(vision.copy(capabilities = vision.capabilities.copy(vision = false))) }
        assertNull(store.visualTranslationModel())
        assertNull(store.aiCatalog.load().ocr)
        store.aiCatalog.update { it.remove(setOf(vision.id)) }
        assertNull(store.visualTranslationModel())
        assertEquals("same", store.aiCatalog.load().label(text))
    }
}
