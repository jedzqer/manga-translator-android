package com.manga.translate

import android.content.Context
import android.graphics.Bitmap
import com.manga.translate.di.appContainer
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.storage.FolderTranslationTaskDescriptor
import com.manga.translate.storage.TranslationTaskDescriptor
import androidx.test.core.app.ApplicationProvider
import com.manga.translate.model.ApiFormat
import com.manga.translate.network.*
import com.manga.translate.settings.*
import com.manga.translate.translation.*
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ResilienceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = SettingsStore(context)
    private val primary = AiProvider(url = "https://one.test", key = "one")
    private val backup = AiProvider(url = "https://two.test", key = "two", format = ApiFormat.OPENAI_RESPONSES)
    private val first = SavedAiModel(primary.id, "first")
    private val second = SavedAiModel(backup.id, "second")
    private val catalog = AiModelCatalog(listOf(primary, backup), listOf(first, second), main = first.id)

    @Test fun consentIsBoundToEndpointsModelsAndOrder() {
        val store = settings.textFallback
        assertTrue(store.selected(catalog).isEmpty())
        store.save(catalog, listOf(second, second))
        assertEquals(listOf(second), store.selected(catalog))
        assertTrue(store.selected(catalog.copy(providers = listOf(primary, backup.copy(url = "https://new.test")))).isEmpty())
        assertTrue(store.selected(catalog.copy(models = listOf(first, second.copy(name = "other")))).isEmpty())
        assertTrue(store.selected(catalog.copy(main = second.id)).isEmpty())
        store.save(catalog, emptyList())
        assertTrue(store.selected(catalog).isEmpty())
    }

    @Test fun onlyTemporaryErrorsAllowFailover() {
        val handler = RetryHandler(settings)
        val policy = RetryPolicy(2, RetryMode.CONFIGURABLE)
        for (status in listOf(401, 403, 402, 422)) assertFalse(handler.canRetry(1, policy, "HTTP $status", ""))
        for (body in listOf("content_filter", "content policy", "invalid_api_key", "insufficient_quota")) {
            assertFalse(handler.canRetry(1, policy, "HTTP 503", body))
        }
        assertTrue(handler.canRetry(1, policy, "HTTP 503", ""))
        assertFalse(handler.canRetry(2, policy, "HTTP 503", ""))
    }

    @Test fun fallbackUsesOwnProtocolCredentialsAndOneRemainingAttempt() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val active = catalog.copy(providers = listOf(primary.copy(url = server.url("/a").toString()),
                backup.copy(url = server.url("/b").toString())))
            settings.aiCatalog.update { active }
            settings.textFallback.save(active, listOf(second))
            server.enqueue(MockResponse().setResponseCode(503))
            val content = """{"items":[{"id":1,"translation":"A"},{"id":2,"translation":"B"}],"glossary_used":{}}"""
            server.enqueue(MockResponse().setBody(JSONObject().put("output_text", content).toString()))
            val route = LibraryTextRouting()
            val result = withContext(route) {
                LlmClient(context, settings).translateBubbleItems(listOf(LlmBubbleTranslationRequestItem(1, "a", "p1"),
                    LlmBubbleTranslationRequestItem(2, "b", "p2")), emptyMap(), retryCount = 2)
            }
            assertEquals(listOf("A", "B"), result!!.items.map { it.translation })
            assertEquals(2, server.requestCount)
            assertEquals("Bearer one", server.takeRequest().getHeader("Authorization"))
            val request = server.takeRequest()
            assertEquals("Bearer two", request.getHeader("Authorization"))
            assertEquals("/b/responses", request.path)
            assertEquals("second", JSONObject(request.body.readUtf8()).getString("model"))
            assertEquals(ApiFormat.OPENAI_RESPONSES, route.formats["p2"])
        }
    }

    @Test fun canceledBackoffDoesNotContactFallback() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val live = catalog.copy(providers = listOf(primary.copy(url = server.url("/a").toString()),
                backup.copy(url = server.url("/b").toString())))
            settings.aiCatalog.update { live }
            settings.textFallback.save(live, listOf(second))
            server.enqueue(MockResponse().setResponseCode(503))
            val job = launch(Dispatchers.IO + LibraryTextRouting()) {
                LlmClient(context, settings).translateBubbleItems(listOf(LlmBubbleTranslationRequestItem(1, "a")),
                    emptyMap(), retryCount = 2)
            }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun visionConsentRequiresCapabilitiesMatchingRoleAndLiveDestination() {
        val enabled = catalog.copy(models = catalog.models.map { it.copy(capabilities = ModelCapabilities(vision = true)) },
            ocr = first.id, vl = first.id)
        val store = settings.textFallback
        assertTrue(store.candidates(catalog, FallbackRole.VL).isEmpty())
        store.save(enabled, listOf(enabled.models.last()), FallbackRole.VL)
        assertTrue(store.selected(enabled, FallbackRole.OCR).isEmpty())
        val plan = store.imagePlan(enabled, FallbackRole.VL)
        val api = enabled.api(first.id)!!
        assertEquals(listOf(enabled.api(second.id)), plan.resolve(enabled, store, api))
        assertTrue(plan.resolve(enabled, store, api.copy(apiUrl = "https://changed.test")).isEmpty())
        assertTrue(plan.resolve(enabled.copy(models = catalog.models), store, api).isEmpty())
        store.save(enabled, emptyList(), FallbackRole.VL)
        assertTrue(plan.resolve(enabled, store, api).isEmpty())
    }

    private fun imageRoute(server: MockWebServer, vl: Boolean): ImageUploadApproval {
        val active = catalog.copy(providers = listOf(primary.copy(url = server.url("/a").toString(), retries = 2),
            backup.copy(url = server.url("/b").toString())),
            models = catalog.models.map { it.copy(capabilities = ModelCapabilities(vision = true)) },
            ocr = first.id, vl = first.id)
        settings.aiCatalog.update { active }
        settings.saveOcrApiSettings(settings.loadOcrApiSettings().copy(useLocalOcr = true, apiSupplementEnabled = true))
        settings.textFallback.save(active, listOf(active.models.last()), if (vl) FallbackRole.VL else FallbackRole.OCR)
        val task = FolderTranslationTaskDescriptor("folder", listOf("page"), false, false, false, vl,
            TranslationLanguage.JA_TO_ZH)
        return ImageUploadApproval.capture(settings, TranslationTaskDescriptor("folder", tasks = listOf(task)))
    }

    @Test fun confirmedVlAndSupplementUseOnlyOwnOrderedRoutes() = runBlocking {
        for (vl in listOf(true, false)) MockWebServer().use { server ->
            server.start()
            val approval = imageRoute(server, vl)
            val usage = PageImageUsage()
            val client = LlmClient(context, settings)
            server.enqueue(MockResponse().setResponseCode(503))
            val content = """{"items":[{"id":1,"translation":"ok"}]}"""
            server.enqueue(MockResponse().setBody(JSONObject().put("output_text", content).toString()))
            val text = withContext(approval + usage) {
                if (vl) client.translateMultiImageItems(listOf("YQ==", "Yg=="), listOf(1),
                    VlPageTranslationCoordinator.PROMPT_ASSET, emptyMap(), false, 10000, 2,
                    settings.visualTranslationModel()!!)!!.items.single().translation
                else client.recognizePageRegions(Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888), listOf(1))[1]
            }
            assertEquals("ok", text)
            assertTrue(usage.usedFallback)
            assertEquals(ApiFormat.OPENAI_RESPONSES.prefValue, usage.format(ApiFormat.OPENAI_COMPATIBLE))
            assertEquals(2, server.requestCount)
            assertEquals("Bearer one", server.takeRequest().getHeader("Authorization"))
            val request = server.takeRequest()
            assertEquals("Bearer two", request.getHeader("Authorization"))
            assertEquals("/b/responses", request.path)
            assertTrue(request.body.readUtf8().contains("input_image"))
        }
    }

    @Test fun floatingAndUnapprovedVlNeverReuseLibraryConsent() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            imageRoute(server, true)
            val client = LlmClient(context, settings)
            val api = settings.visualTranslationModel()!!
            val floating = ImageUploadApproval.captureFloating(settings.loadResolvedOcrApiSettings(), api)
            repeat(2) { server.enqueue(MockResponse().setResponseCode(503)) }
            val failure = runCatching {
                withContext(floating) {
                    client.translateImageItems("YQ==", listOf(1), VlPageTranslationCoordinator.PROMPT_ASSET,
                        emptyMap(), false, 10000, 2, api)
                }
            }.exceptionOrNull()
            assertTrue(failure is LlmRequestException)
            assertEquals(2, server.requestCount)
            repeat(2) { assertEquals("/a/chat/completions", server.takeRequest().path) }
        }
    }

    @Test fun queuedUploadChecksAllSourcesEvenWhenSizeAndTimestampMatch() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (vl in listOf(true, false)) {
                val folder = context.cacheDir.resolve("queued-$vl").apply { mkdirs() }
                val images = (1..3).map { folder.resolve("$it.jpg").apply { writeText("before") } }
                val approval = imageRoute(server, vl).copy(sources = images.associate { it.path to it.sourceDigest() })
                assertTrue(approval.changedSources().isEmpty())
                val time = images.first().lastModified()
                images.first().writeText("change")
                images.first().setLastModified(time)
                assertTrue(images[1].delete())
                assertEquals(images.take(2).map { it.path }, approval.changedSources())
                assertTrue(folder.renameTo(context.cacheDir.resolve("moved-$vl")))
                assertEquals(images.map { it.path }, approval.changedSources())
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun approvalIsInvalidAfterFullImageToggleOrRestore() {
        MockWebServer().use { server ->
            server.start()
            imageRoute(server, true)
            val prefs = context.appContainer.libraryPreferencesGateway
            val folder = context.cacheDir.resolve("vl-approval")
            val task = FolderTranslationTaskDescriptor(folder.absolutePath, listOf("page"), false, false, false,
                true, TranslationLanguage.JA_TO_ZH)
            val descriptor = TranslationTaskDescriptor("folder", tasks = listOf(task))
            prefs.setVlFullVisualEnabled(folder, false)
            val approval = ImageUploadApproval.capture(settings, descriptor, prefs)
            assertEquals(false, approval.fullVisualByFolder[folder.absolutePath])
            prefs.setVlFullVisualEnabled(folder, true)
            assertNotEquals(approval, ImageUploadApproval.capture(settings, descriptor, prefs))
            prefs.setVlFullVisualEnabled(folder, false)
            settings.textFallback.revokeAll()
            assertNotEquals(approval, ImageUploadApproval.capture(settings, descriptor, prefs))
        }
    }

    @Test fun retryAfterBeyondDeadlinePreventsAnyFallback() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val approval = imageRoute(server, true)
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
            val failure = runCatching {
                withContext(approval) {
                    LlmClient(context, settings).translateImageItems("YQ==", listOf(1),
                        VlPageTranslationCoordinator.PROMPT_ASSET, emptyMap(), false, 1000, 2,
                        settings.visualTranslationModel()!!)
                }
            }.exceptionOrNull()
            assertEquals(LlmErrorCode.Timeout, (failure as LlmRequestException).errorCode)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun approvedImageCannotFollowRedirectToAnotherProvider() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val approval = imageRoute(server, true)
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", server.url("/other")))
            server.enqueue(MockResponse().setResponseCode(403))
            val failure = runCatching {
                withContext(approval) {
                    LlmClient(context, settings).translateImageItems("YQ==", listOf(1),
                        VlPageTranslationCoordinator.PROMPT_ASSET, emptyMap(), false, 3000, 2,
                        settings.visualTranslationModel()!!)
                }
            }.exceptionOrNull()
            assertEquals(LlmErrorCode.Http(307), (failure as LlmRequestException).errorCode)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun mixedPageCannotBeCachedEvenAfterPrimarySucceedsAgain() {
        val usage = PageImageUsage()
        usage.record(primary.api("first"), false)
        assertFalse(usage.usedFallback)
        usage.record(backup.api("second"), true)
        usage.record(primary.api("first"), false)
        assertTrue(usage.usedFallback)
        assertEquals("", usage.format(primary.format))
    }

    @Test fun changedDestinationNeverReusesFloatingApprovalOrStoresUrlSecrets() = runBlocking {
        val source = primary.copy(url = "https://user:password@one.test/path?token=private").api("first")
        val approval = ImageUploadApproval.captureFloating(settings.loadResolvedOcrApiSettings(), source)
        assertFalse(approval.toString().contains("password"))
        assertFalse(approval.toString().contains("private"))
        assertTrue(approval.allows(source))
        val failure = runCatching {
            withContext(approval) {
                LlmClient(context, settings).translateImageItems("YQ==", listOf(1),
                    VlPageTranslationCoordinator.PROMPT_ASSET, emptyMap(), false, 1000, 1,
                    source.copy(apiUrl = "https://changed.invalid"))
            }
        }.exceptionOrNull()
        assertEquals(LlmErrorCode.MissingApiSettings, (failure as LlmRequestException).errorCode)
    }
}
