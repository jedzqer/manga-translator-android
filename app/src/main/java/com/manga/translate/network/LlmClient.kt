package com.manga.translate.network

import android.content.Context
import android.graphics.Bitmap
import com.manga.translate.R
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.platform.AppLogger
import com.manga.translate.platform.RequestPerfTrace
import com.manga.translate.settings.ApiSettings
import com.manga.translate.settings.destinationLabel
import com.manga.translate.settings.FallbackRole
import com.manga.translate.settings.ModelContextSettings
import com.manga.translate.settings.OCR_PROVIDER_ID
import com.manga.translate.settings.OcrApiSettings
import com.manga.translate.translation.FullTranslationSynopsis
import com.manga.translate.translation.ImageUploadApproval
import com.manga.translate.translation.TaskOutcomes
import com.manga.translate.translation.TextBudgetUnit
import com.manga.translate.translation.TextBatchPlan
import com.manga.translate.translation.Utf8TextTokenEstimator
import com.manga.translate.settings.SettingsStore
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 门面类：对外契约保持不变（构造器、LlmGateway 接口、全部公开方法与 companion 函数）。
 *
 * 拆分后的职责委托：
 * - HttpTransport：OkHttp 执行、超时、取消、请求头、连接配置；
 * - PayloadBuilder：请求体组装（OpenAI chat / OpenAI Responses / Gemini，含 OCR 与图片载荷）；
 * - ResponseParser：响应解析、结构化内容提取、模型列表解析；
 * - RetryHandler：重试判定与退避（重试次数来自 SettingsStore）。
 */
class LlmClient(
    context: Context,
    private val settingsStore: SettingsStore = SettingsStore(context.applicationContext)
) : LlmGateway {
    private val appContext = context.applicationContext
    private val httpTransport = HttpTransport()
    internal val modelDirectory = ModelsDevDirectory(appContext.cacheDir, httpTransport)
    private val payloadBuilder = PayloadBuilder(appContext, settingsStore)
    private val responseParser = ResponseParser()
    private val textUsageCalibration = TextUsageCalibration()
    private val retryHandler = RetryHandler(settingsStore)
    private val ocrConcurrencyLimiter = DynamicConcurrencyLimiter()

    override fun isConfigured(apiSettings: ApiSettings?): Boolean {
        return (apiSettings ?: settingsStore.load()).isValid()
    }

    override fun isOcrConfigured(): Boolean {
        return settingsStore.loadResolvedOcrApiSettings().isValid()
    }

    suspend fun translate(
        text: String,
        glossary: Map<String, String>,
        promptAsset: String = PayloadBuilder.PROMPT_CONFIG_ASSET,
        requestTimeoutMs: Int? = null,
        retryCount: Int = RetryHandler.RETRY_COUNT,
        apiSettings: ApiSettings? = null
    ): LlmTranslationResult? =
        withContext(Dispatchers.IO) {
            requestTextTranslation(
                text = text,
                glossary = glossary,
                promptAsset = promptAsset,
                requestTimeoutMs = requestTimeoutMs,
                retryCount = retryCount,
                apiSettings = apiSettings
            )
        }

    override suspend fun translateBubbleItems(
        items: List<LlmBubbleTranslationRequestItem>,
        glossary: Map<String, String>,
        promptAsset: String,
        requestTimeoutMs: Int?,
        retryCount: Int,
        apiSettings: ApiSettings?,
        glossaryProcessingEnabled: Boolean
    ): LlmBubbleTranslationResult? =
        withContext(Dispatchers.IO) {
            val settings = apiSettings ?: settingsStore.load()
            if (!settings.isValid()) return@withContext null
            if (items.isEmpty()) return@withContext LlmBubbleTranslationResult(emptyList(), emptyMap())
            require(items.map { it.id }.distinct().size == items.size)
            val grouped = items.groupBy { it.sourceId }
            require(grouped.values.flatten() == items) { "Source pages must be contiguous" }
            val units = grouped.map { (source, page) ->
                TextBudgetUnit(source, payloadBuilder.buildBubbleItemsUserPayload(page, emptyMap()))
            }
            val synopsis = if (promptAsset == "prompts/llm_prompts_FullTrans.json")
                currentCoroutineContext()[FullTranslationSynopsis]?.text else null
            val names = LinkedHashMap(glossary)
            val additions = linkedMapOf<String, String>()
            val results = runBudgetedText(units, settings, promptAsset, requestTimeoutMs, retryCount,
                glossaryProcessingEnabled, 8192,
                task = TextUsageCalibration.Task.BUBBLE_TRANSLATION,
                outputContract = StructuredTranslationOutput.TEXT_BUBBLES,
                composition = { TextUsageCalibration.Composition(names.isNotEmpty(), !synopsis.isNullOrEmpty()) },
                buildUser = { batch -> payloadBuilder.buildBubbleItemsUserPayload(
                    batch.flatMap { grouped.getValue(it.sourceId) }, names, synopsis) },
                parse = { content, batch -> responseParser.parseBubbleTranslationContent(
                    content, batch.flatMap { grouped.getValue(it.sourceId) }.map { it.id }) },
                minimumOutput = { batch -> 12 + batch.sumOf { grouped.getValue(it.sourceId).size } * 8 },
                onSuccess = { result ->
                    if (glossaryProcessingEnabled) result.glossaryUsed.forEach { (key, value) ->
                        if (!names.containsKey(key)) { names[key] = value; additions[key] = value }
                    }
                })
            LlmBubbleTranslationResult(results.flatMap { it.items }, additions)
        }

    override suspend fun extractGlossary(
        text: String,
        glossary: Map<String, String>,
        promptAsset: String
    ): Map<String, String>? = extractGlossaryPages(
        listOf(TextBudgetUnit("page", text)), glossary, promptAsset)

    /** Each unit is one whole image. Successful glossary batches are merged before the next plan. */
    internal suspend fun extractGlossaryPages(
        pages: List<TextBudgetUnit>,
        glossary: Map<String, String>,
        promptAsset: String,
        onSuccess: suspend (Map<String, String>) -> Unit = {}
    ): Map<String, String>? = withContext(Dispatchers.IO) {
        val settings = settingsStore.load()
        if (!settings.isValid()) return@withContext null
        val names = LinkedHashMap(glossary)
        val additions = linkedMapOf<String, String>()
        val synopsis = currentCoroutineContext()[FullTranslationSynopsis]
        val pending = pages.filterNot { synopsis?.isComplete(it.sourceId) == true }
        runBudgetedText(pending, settings, promptAsset, null, RetryHandler.RETRY_COUNT, true,
            if (synopsis != null) 8192 else 4096,
            task = TextUsageCalibration.Task.GLOSSARY,
            outputContract = if (synopsis == null) StructuredTranslationOutput.GLOSSARY
                else StructuredTranslationOutput.GLOSSARY_WITH_SYNOPSIS,
            composition = { TextUsageCalibration.Composition(names.isNotEmpty(), !synopsis?.text.isNullOrEmpty()) },
            buildUser = { batch -> payloadBuilder.buildUserPayload(
                batch.joinToString("\n") { it.serializedText }, names, synopsis?.text) },
            parse = { content, batch -> Triple(responseParser.parseGlossaryContentStrict(content),
                if (synopsis != null) responseParser.parseSynopsis(content) else null,
                batch.map { it.sourceId }) },
            onSuccess = { (extracted, summary, sourceIds) ->
                val fresh = extracted.filterKeys { !names.containsKey(it) }
                onSuccess(fresh)
                currentCoroutineContext().ensureActive()
                synopsis?.commit(sourceIds, requireNotNull(summary))
                names.putAll(fresh)
                names.putAll(glossary)
                additions.putAll(fresh)
            })
        additions
    }

    private suspend fun <T> runBudgetedText(
        units: List<TextBudgetUnit>, settings: ApiSettings, promptAsset: String,
        requestTimeoutMs: Int?, retryCount: Int, glossaryProcessingEnabled: Boolean,
        estimatedContentTokens: Int,
        task: TextUsageCalibration.Task,
        outputContract: StructuredTranslationOutput,
        composition: () -> TextUsageCalibration.Composition,
        buildUser: (List<TextBudgetUnit>) -> String,
        parse: (String, List<TextBudgetUnit>) -> T,
        minimumOutput: (List<TextBudgetUnit>) -> Int = { 12 },
        onSuccess: suspend (T) -> Unit
    ): List<T> {
        if (units.isEmpty()) return emptyList()
        val requestParameters = payloadBuilder.requestParameters(settings)
        val capability = settingsStore.loadModelContextSettings(settings)
        val payloadTemplate = payloadBuilder.buildPayload(settings, settings.modelName.trim(),
            promptAsset, settings.apiFormat, "", glossaryProcessingEnabled, requestParameters, outputContract)
        val calibration = textCalibration(requestParameters, capability, task, promptAsset, payloadTemplate, composition)
        val template = BudgetedTextTemplate(payloadTemplate, requestParameters.protocol, capability,
            estimatedContentTokens, calibration?.estimator ?: Utf8TextTokenEstimator)
        val timeout = requestTimeoutMs ?: RequestTimeoutPolicy.callTimeoutMs(settingsStore.timeoutMs(settings), units.size)
        val policy = retryHandler.buildRetryPolicy(retryCount, settingsStore.retries(settings))
        val route = currentCoroutineContext()[LibraryTextRouting]
        val alternatives = if (route == null || policy.maxAttempts < 2) emptyList() else {
            val catalog = settingsStore.aiCatalog.existing()
            if (catalog == null || catalog.find(settings)?.id != catalog.main) emptyList() else
                settingsStore.textFallback.selected(catalog).mapNotNull { model ->
                    val api = catalog.api(model.id)?.copy(translationStyle = settings.translationStyle)
                        ?: return@mapNotNull null
                    try {
                        val parameters = payloadBuilder.requestParameters(api)
                        val limits = settingsStore.loadModelContextSettings(api)
                        val base = payloadBuilder.buildPayload(api, api.modelName.trim(), promptAsset,
                            api.apiFormat, "", glossaryProcessingEnabled, parameters, outputContract)
                        val plan = BudgetedTextTemplate(base, parameters.protocol, limits, estimatedContentTokens)
                        val providerTimeout = settingsStore.timeoutMs(api)
                        model to { batch: List<TextBudgetUnit> ->
                            val body = plan.payload(buildUser(batch))
                            if (plan.check(body, batch.size == 1, minimumOutput(batch)) is TextBatchPlan.Ready)
                                ModelAttempt(api, RequestTimeoutPolicy.callTimeoutMs(providerTimeout, batch.size),
                                    body, parameters.protocol, null)
                            else null
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        AppLogger.log("LlmClient", "Skipped invalid fallback configuration")
                        null
                    }
                }
        }
        val context = currentCoroutineContext()[RequestBudgetContext] ?: RequestBudgetContext()
        val deadline = context.getOrStart(timeout, policy.maxAttempts)
        val attempts = currentCoroutineContext()[TextAttemptBudget] ?: TextAttemptBudget(
            ((units.size.toLong() * 2 - 1) * maxOf(3, policy.maxAttempts)).coerceAtMost(512).toInt())
        return withContext(context + attempts) {
            deadline.run {
                executeBudgetedText(units, template, buildUser,
                    send = { payload, batch ->
                        var parsed: T? = null
                        val candidates = alternatives.iterator()
                        fun nextFallback(): ModelAttempt? {
                            while (candidates.hasNext()) {
                                val (model, prepare) = candidates.next()
                                val live = settingsStore.aiCatalog.existing() ?: return null
                                if (live.api(live.main) != settings.copy(translationStyle = null)) return null
                                if (model !in settingsStore.textFallback.selected(live)) continue
                                val candidate = prepare(batch) ?: continue
                                if (live.api(model.id) != candidate.settings.copy(translationStyle = null)) continue
                                return candidate
                            }
                            return null
                        }
                        executeRequestWithRetry("text:$promptAsset", promptAsset, settings, timeout,
                            policy.maxAttempts, "response", { payload },
                            validateContent = { parsed = parse(it, batch) }, retryPolicyOverride = policy,
                            protocol = requestParameters.protocol, textCalibration = calibration,
                            fallback = ::nextFallback, onValidated = { api ->
                                if (route != null) batch.forEach { route.formats[it.sourceId] = api.apiFormat }
                            })
                            ?: throw LlmResponseException(LlmErrorCode.EmptyResponse,
                                appContext.getString(R.string.model_response_empty_content))
                        requireNotNull(parsed)
                    }, minimumOutput = minimumOutput, onSuccess = onSuccess)
            }
        }
    }

    suspend fun fetchModelList(
        apiUrl: String,
        apiKey: String,
        apiFormat: ApiFormat,
        timeoutMs: Int = settingsStore.loadApiTimeoutMs(),
        retries: Int = settingsStore.loadApiRetryCount()
    ): List<String> = withContext(Dispatchers.IO) {
        requestModelList(apiUrl, apiKey, apiFormat, timeoutMs, retries)
    }

    override suspend fun recognizeImageText(image: Bitmap, language: TranslationLanguage): String? =
        withContext(Dispatchers.IO) {
            val ocrSettings = settingsStore.loadResolvedOcrApiSettings()
            if (!ocrSettings.hasApiCredentials()) {
                return@withContext null
            }
            return@withContext recognizeWithModel(ocrSettings, image)
        }

    override suspend fun recognizePageRegions(image: Bitmap, requestedIds: List<Int>): Map<Int, String> =
        withContext(Dispatchers.IO) {
            require(requestedIds.isNotEmpty() && requestedIds.size == requestedIds.toSet().size)
            val settings = settingsStore.loadResolvedOcrApiSettings()
            if (!settings.hasApiCredentials()) throw LlmResponseException(
                LlmErrorCode.MissingApiSettings, "OCR API unavailable")
            val content = recognizeWithModel(settings, image, requestedIds)
                ?: throw LlmResponseException(LlmErrorCode.EmptyResponse, "Empty page OCR response")
            responseParser.parseImageItemsContent(content, requestedIds).items.associate {
                it.id to it.translation
            }
        }

    private fun reportFallback(api: ApiSettings, attempt: Int, retries: Int) {
        val label = api.destinationLabel()
        AppLogger.log("LlmClient", "Fallback attempt $attempt/$retries: $label")
        if (settingsStore.textFallback.lastAttempt != label) {
            settingsStore.textFallback.lastAttempt = label
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(appContext, appContext.getString(R.string.fallback_attempt, label),
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Resolve from the same catalog that supplied the confirmed route. Recheck on every retry. */
    private suspend fun imageAlternatives(role: FallbackRole, primary: ApiSettings): () -> ApiSettings? {
        val approval = currentCoroutineContext()[ImageUploadApproval] ?: return { null }
        val plan = approval.imagePlans.singleOrNull { it.role == role }
        if (plan == null || plan.fingerprints.isEmpty()) return { null }
        val store = settingsStore.textFallback
        val initial = settingsStore.aiCatalog.load()
        val queue = plan.resolve(initial, store, primary).iterator()
        return next@{
            if (!queue.hasNext()) return@next null
            val api = queue.next()
            val live = settingsStore.aiCatalog.load()
            if (role == FallbackRole.OCR && !approval.allowsUpload(settingsStore.loadResolvedOcrApiSettings())) {
                return@next null
            }
            if (api !in plan.resolve(live, store, primary)) return@next null
            api.copy(translationStyle = primary.translationStyle)
        }
    }

    private suspend fun recognizeWithModel(ocrSettings: OcrApiSettings, image: Bitmap,
        requestedIds: List<Int>? = null): String? {
        // Region refills and supplemental OCR resolve settings again after page preparation.
        if (currentCoroutineContext()[ImageUploadApproval]?.allowsUpload(ocrSettings) == false) {
            throw LlmRequestException(LlmErrorCode.MissingApiSettings, appContext.getString(R.string.queue_route_changed))
        }
        val api = ApiSettings(ocrSettings.apiUrl, ocrSettings.apiKey, ocrSettings.modelName, ocrSettings.format, ocrSettings.providerId)
        val usage = currentCoroutineContext()[PageImageUsage]
        val next = imageAlternatives(FallbackRole.OCR, api)
        val primaryRequest = httpTransport.buildJsonPostRequest(EndpointBuilder.buildEndpoint(api, api.modelName),
            payloadBuilder.buildImageOcrPayload(ocrSettings, image, requestedIds), api)
        val timeoutMs = ocrSettings.timeoutSeconds * 1000
        var lastErrorCode: String? = null
        var lastErrorBody: String? = null
        val retryPolicy = RetryPolicy(settingsStore.retries(api), RetryMode.CONFIGURABLE)
        val budget = (currentCoroutineContext()[RequestBudgetContext] ?: RequestBudgetContext())
            .getOrStart(timeoutMs, retryPolicy.maxAttempts)
        for (attempt in 1..retryPolicy.maxAttempts) {
            currentCoroutineContext().ensureActive()
            if (budget.remainingMs() == 0L) return null
            lastErrorCode = null
            lastErrorBody = null
            var retryAfter: String? = null
            val active = if (attempt == 1) api else next() ?: api
            val activeTimeout = if (active === api) timeoutMs else settingsStore.timeoutMs(active)
            val endpoint = EndpointBuilder.buildEndpoint(active, active.modelName)
            val request = if (active === api) primaryRequest else {
                val target = ocrSettings.copy(apiUrl = active.apiUrl, apiKey = active.apiKey,
                    format = active.apiFormat, modelName = active.modelName, providerId = active.providerId)
                val payload = payloadBuilder.buildImageOcrPayload(target, image, requestedIds)
                reportFallback(active, attempt, retryPolicy.maxAttempts)
                httpTransport.buildJsonPostRequest(endpoint, payload, active)
            }
            val result = try {
                ocrConcurrencyLimiter.withPermit(ocrSettings.apiOcrConcurrencyLimit) {
                    httpTransport.executeRequest(
                        request = request,
                        timeoutMs = budget.attemptTimeoutMs(activeTimeout),
                        pinDestination = active !== api || usage != null || currentCoroutineContext()[ImageUploadApproval] != null
                    ) { response ->
                        val code = response.code
                        retryAfter = response.header("Retry-After")
                        val body = response.body.string()
                        if (code !in 200..299) {
                            AppLogger.log(
                                "LlmClient",
                                "OCR HTTP $code on ${redactEndpoint(endpoint)}: ${responseParser.summarizeBody(body)}"
                            )
                            lastErrorCode = "HTTP $code"
                            lastErrorBody = body
                            null
                        } else {
                            val ocrContent = responseParser
                                .parseResponseContent(body, active.apiFormat)?.trim()
                            if (ocrContent != null &&
                                responseParser.isTruncatedResponse(body, active.apiFormat)
                            ) {
                                // 截断的 OCR 文本不完整，不能静默当正常结果使用。
                                AppLogger.log(
                                    "LlmClient",
                                    "Truncated OCR response on ${redactEndpoint(endpoint)}: " +
                                        responseParser.summarizeBody(body)
                                )
                                null
                            } else {
                                ocrContent
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log("LlmClient", "OCR request failed on ${redactEndpoint(endpoint)} (attempt $attempt)", e)
                lastErrorCode = "NETWORK_ERROR"
                null
            }
            if (result != null || !retryHandler.canRetry(attempt, retryPolicy, lastErrorCode, lastErrorBody) ||
                !retryHandler.backoffBeforeRetry(attempt, retryPolicy, lastErrorCode, retryAfter, budget)) {
                if (result != null) {
                    if (active !== api) currentCoroutineContext()[TaskOutcomes]?.used(active.destinationLabel())
                    usage?.record(active, active !== api)
                    return result
                }
                if (lastErrorCode != null) {
                    AppLogger.log(
                        "LlmClient",
                        "OCR request failed on ${redactEndpoint(endpoint)}: $lastErrorCode, body=${responseParser.summarizeBody(lastErrorBody)}"
                    )
                }
                return null
            }
        }
        return null
    }

    override suspend fun translateImageBubble(
        imageBase64: String,
        promptAsset: String,
        glossary: Map<String, String>,
        glossaryProcessingEnabled: Boolean,
        requestTimeoutMs: Int?,
        retryCount: Int,
        apiSettings: ApiSettings?
    ): LlmTranslationResult? = withContext(Dispatchers.IO) {
        requestImageContent(
            imageBase64 = imageBase64,
            promptAsset = promptAsset,
            glossary = glossary,
            glossaryProcessingEnabled = glossaryProcessingEnabled,
            requestTimeoutMs = requestTimeoutMs,
            retryCount = retryCount,
            apiSettings = apiSettings
        )?.let { content ->
            responseParser.parseImageTranslationContent(content)?.let { translation ->
                LlmTranslationResult(
                    translation,
                    if (glossaryProcessingEnabled && content.trim().let { it.startsWith("{") || it.startsWith("```") }) {
                        responseParser.parseGlossaryContent(content)
                    } else emptyMap()
                )
            }
        }
    }

    override suspend fun translateImageItems(
        imageBase64: String,
        requestedIds: List<Int>,
        promptAsset: String,
        glossary: Map<String, String>,
        glossaryProcessingEnabled: Boolean,
        requestTimeoutMs: Int,
        retryCount: Int,
        apiSettings: ApiSettings
    ): LlmBubbleTranslationResult? = withContext(Dispatchers.IO) {
        requestImageItems(listOf(imageBase64), requestedIds, promptAsset, glossary,
            glossaryProcessingEnabled, requestTimeoutMs, retryCount, apiSettings)
    }

    override suspend fun translateMultiImageItems(
        imagesBase64: List<String>,
        requestedIds: List<Int>,
        promptAsset: String,
        glossary: Map<String, String>,
        glossaryProcessingEnabled: Boolean,
        requestTimeoutMs: Int,
        retryCount: Int,
        apiSettings: ApiSettings
    ): LlmBubbleTranslationResult? = withContext(Dispatchers.IO) {
        requestImageItems(imagesBase64, requestedIds, promptAsset, glossary,
            glossaryProcessingEnabled, requestTimeoutMs, retryCount, apiSettings)
    }

    private suspend fun requestImageItems(
        imagesBase64: List<String>,
        requestedIds: List<Int>,
        promptAsset: String,
        glossary: Map<String, String>,
        glossaryProcessingEnabled: Boolean,
        requestTimeoutMs: Int,
        retryCount: Int,
        apiSettings: ApiSettings
    ): LlmBubbleTranslationResult? {
        var parsed: LlmBubbleTranslationResult? = null
        requestImageContent(imagesBase64.first(), promptAsset, glossary, glossaryProcessingEnabled,
            requestTimeoutMs, retryCount, apiSettings, requestedIds, imagesBase64,
            validateContent = { parsed = responseParser.parseImageItemsContent(it, requestedIds) })
            ?: return null
        return requireNotNull(parsed).let { result ->
            if (glossaryProcessingEnabled) result else result.copy(glossaryUsed = emptyMap())
        }
    }

    private fun textCalibration(
        parameters: PayloadBuilder.RequestParameters,
        context: ModelContextSettings,
        task: TextUsageCalibration.Task,
        promptAsset: String,
        template: JSONObject,
        composition: () -> TextUsageCalibration.Composition
    ): TextUsageCalibration.Session? {
        // Arbitrary custom parameters can add instructions, tools, modality or server-side state.
        if (!parameters.protocol.trustedTextInputUsage || parameters.custom.any {
                it.enabled && it.key.trim() != RequestProtocolCapabilities.CHAT_OUTPUT_OVERRIDE
            }) return null
        return textUsageCalibration.session(context, task, promptAsset, template, composition)
    }

    private suspend fun requestTextTranslation(
        text: String,
        glossary: Map<String, String>,
        promptAsset: String,
        requestTimeoutMs: Int? = null,
        retryCount: Int = RetryHandler.RETRY_COUNT,
        apiSettings: ApiSettings? = null
    ): LlmTranslationResult? {
        val settings = apiSettings ?: settingsStore.load()
        if (!settings.isValid()) return null
        val selectedModel = settings.modelName.trim()
        val userPayload = payloadBuilder.buildUserPayload(text, glossary)
        val requestParameters = payloadBuilder.requestParameters(settings)
        val payloadTemplate = payloadBuilder.buildPayload(
            settings, selectedModel, promptAsset, settings.apiFormat, "", true, requestParameters)
        val capability = settingsStore.loadModelContextSettings(settings)
        val composition = TextUsageCalibration.Composition(glossary.isNotEmpty(), false)
        val calibration = textCalibration(requestParameters, capability, TextUsageCalibration.Task.TRANSLATION,
            promptAsset, payloadTemplate) { composition }
        val template = BudgetedTextTemplate(payloadTemplate, requestParameters.protocol, capability, 4096,
            calibration?.estimator ?: Utf8TextTokenEstimator)
        val payload = template.payload(userPayload)
        val plan = template.check(payload, singlePage = true)
        if (plan is TextBatchPlan.Rejected) throw LlmResponseException(
            LlmErrorCode.Custom("TEXT_BUDGET_EXCEEDED"),
            "${plan.reason}: input=${plan.budget.inputTokens}, available=${plan.budget.availableInputTokens}",
            retryable = false)
        val timeout = requestTimeoutMs ?: RequestTimeoutPolicy.callTimeoutMs(settingsStore.timeoutMs(settings))
        val retryPolicy = retryHandler.buildRetryPolicy(retryCount, settingsStore.retries(settings))
        val budgetContext = currentCoroutineContext()[RequestBudgetContext] ?: RequestBudgetContext()
        val deadline = budgetContext.getOrStart(timeout, retryPolicy.maxAttempts)
        val attempts = currentCoroutineContext()[TextAttemptBudget]
            ?: TextAttemptBudget(retryPolicy.maxAttempts * 3)
        return withContext(budgetContext + attempts) {
            deadline.run {
                var parsed: LlmTranslationResult? = null
                executeRequestWithRetry(
                    operation = "text:$promptAsset", promptAsset = promptAsset, settings = settings,
                    requestTimeoutMs = timeout, retryCount = retryCount, contentLogLabel = "response",
                    buildPayload = { payload }, validateContent = { parsed = responseParser.parseTranslationContent(it) },
                    retryPolicyOverride = retryPolicy, protocol = requestParameters.protocol, textCalibration = calibration
                )
                parsed
            }
        }
    }

    private suspend fun requestImageContent(
        imageBase64: String,
        promptAsset: String,
        glossary: Map<String, String> = emptyMap(),
        glossaryProcessingEnabled: Boolean = false,
        requestTimeoutMs: Int? = null,
        retryCount: Int = RetryHandler.RETRY_COUNT,
        apiSettings: ApiSettings? = null,
        requestedIds: List<Int>? = null,
        imagesBase64: List<String> = listOf(imageBase64),
        validateContent: ((String) -> Unit)? = null
    ): String? {
        val settings = apiSettings ?: settingsStore.load()
        if (!settings.isValid()) return null
        val approval = currentCoroutineContext()[ImageUploadApproval]
        if (approval != null && !approval.allows(settings)) {
            throw LlmRequestException(LlmErrorCode.MissingApiSettings, appContext.getString(R.string.queue_route_changed))
        }
        val usage = currentCoroutineContext()[PageImageUsage]
        val next = imageAlternatives(FallbackRole.VL, settings)
        val requestParameters = payloadBuilder.requestParameters(settings)
        fun build(api: ApiSettings, parameters: PayloadBuilder.RequestParameters) =
            payloadBuilder.buildImageTranslationPayload(
                settings = api, modelName = api.modelName.trim(), imageBase64 = imageBase64,
                promptAsset = promptAsset, glossary = glossary, glossaryProcessingEnabled = glossaryProcessingEnabled,
                apiFormat = api.apiFormat, requestedIds = requestedIds, imagesBase64 = imagesBase64, parameters = parameters
            )
        return executeRequestWithRetry(
            operation = "image:$promptAsset",
            promptAsset = promptAsset,
            settings = settings,
            requestTimeoutMs = requestTimeoutMs,
            retryCount = retryCount,
            contentLogLabel = "image response",
            buildPayload = { build(settings, requestParameters) },
            sanitizePayloadForLog = { payloadBuilder.sanitizeModelIoForLog(it) },
            validateContent = validateContent,
            protocol = requestParameters.protocol,
            fallback = {
                next()?.let { api ->
                    val parameters = payloadBuilder.requestParameters(api)
                    val timeout = RequestTimeoutPolicy.callTimeoutMs(settingsStore.timeoutMs(api), imagesBase64.size)
                    ModelAttempt(api, timeout, build(api, parameters), parameters.protocol, null)
                }
            },
            onValidated = { usage?.record(it, it !== settings) }
        )
    }

    /**
     * 文本 / 图片两条请求路径的公共实现，封装两者完全重复的逻辑：
     * 重试循环、HTTP 调用、异常处理、RequestPerfTrace 追踪、
     * lastErrorCode / lastErrorBody / lastResponseException 状态管理以及 Model I/O 日志。
     *
     * 两条路径的差异全部通过参数注入：
     * - [operation]：RequestPerfTrace 的操作标识（"text:..." / "image:..."）；
     * - [promptAsset]：用于 "Model input" 日志；
     * - [contentLogLabel]：日志中的内容称谓（"response" / "image response"），
     *   决定 "Empty or invalid ... content" 与 "... invalid on" 两条日志的前缀；
     * - [buildPayload]：请求体构建；
     * - [sanitizePayloadForLog]：Model I/O 日志的脱敏函数（null 表示原样输出）。
     * - [validateContent]：结构化图片响应在记录成功前完成 JSON 和 ID 校验。
     */
    private suspend fun executeRequestWithRetry(
        operation: String,
        promptAsset: String,
        settings: ApiSettings,
        requestTimeoutMs: Int?,
        retryCount: Int,
        contentLogLabel: String,
        buildPayload: () -> JSONObject,
        sanitizePayloadForLog: ((JSONObject) -> String)? = null,
        validateContent: ((String) -> Unit)? = null,
        retryPolicyOverride: RetryPolicy? = null,
        protocol: RequestProtocolCapabilities,
        textCalibration: TextUsageCalibration.Session? = null,
        fallback: (() -> ModelAttempt?)? = null,
        onValidated: ((ApiSettings) -> Unit)? = null
    ): String? {
        val callTimeoutMs = RequestTimeoutPolicy.callTimeoutMs(requestTimeoutMs ?: settingsStore.timeoutMs(settings))
        val retryPolicy = retryPolicyOverride ?: retryHandler.buildRetryPolicy(retryCount, settingsStore.retries(settings))
        val budget = (currentCoroutineContext()[RequestBudgetContext] ?: RequestBudgetContext())
            .getOrStart(callTimeoutMs, retryPolicy.maxAttempts)
        return budget.run {
            executeRequestAttempts(operation, promptAsset, settings, callTimeoutMs, retryPolicy,
                contentLogLabel, buildPayload, sanitizePayloadForLog, budget, validateContent, protocol, textCalibration,
                fallback, onValidated)
        }
    }

    private suspend fun executeRequestAttempts(
        operation: String,
        promptAsset: String,
        settings: ApiSettings,
        timeoutMs: Int,
        retryPolicy: RetryPolicy,
        contentLogLabel: String,
        buildPayload: () -> JSONObject,
        sanitizePayloadForLog: ((JSONObject) -> String)?,
        budget: RequestTimeoutBudget,
        validateContent: ((String) -> Unit)?,
        protocol: RequestProtocolCapabilities,
        textCalibration: TextUsageCalibration.Session?,
        fallback: (() -> ModelAttempt?)?,
        onValidated: ((ApiSettings) -> Unit)?
    ): String? {
        val primary = ModelAttempt(settings, timeoutMs, buildPayload(), protocol, textCalibration)
        val logModelIo = settingsStore.loadModelIoLogging()
        val retries = retryPolicy.maxAttempts
        var lastErrorCode: String? = null
        var lastErrorBody: String? = null
        var lastResponseException: LlmResponseException? = null
        val requestTrace = RequestPerfTrace(
            tag = "LlmClient",
            operation = operation,
            enabled = logModelIo
        )
        for (attempt in 1..retries) {
            currentCoroutineContext().ensureActive()
            lastErrorCode = null
            lastErrorBody = null
            lastResponseException = null
            var retryAfter: String? = null
            var inputUsage: TextInputUsage? = null
            val active = if (attempt == 1) primary else fallback?.invoke() ?: primary
            val api = active.settings
            val endpoint = EndpointBuilder.buildEndpoint(api, api.modelName.trim())
            val payload = active.payload
            val protocol = active.protocol
            val request = httpTransport.buildJsonPostRequest(endpoint, payload, api)
            val observeInput = active.calibration?.let { calibration ->
                val estimatedBytes = Utf8TextTokenEstimator.estimate(payload.toString())
                if (estimatedBytes == request.body?.contentLength()) calibration.observer(estimatedBytes) else null
            }
            val attemptTimeoutMs = budget.attemptTimeoutMs(active.timeoutMs)
            currentCoroutineContext()[TextAttemptBudget]?.consume()
            if (active !== primary) reportFallback(api, attempt, retries)
            if (logModelIo && (attempt == 1 || fallback != null)) {
                AppLogger.log("LlmClient", "Model input ($promptAsset): ${sanitizePayloadForLog?.invoke(payload) ?: payload}")
                AppLogger.log("LlmClient", "Selected model: ${api.modelName}")
            }
            requestTrace.beginAttempt()
            val result = try {
                httpTransport.executeRequest(
                    request = request,
                    timeoutMs = attemptTimeoutMs,
                    // Uploading the request body must respect the configured request
                    // timeout instead of a fixed short cap.
                    writeTimeoutMs = attemptTimeoutMs,
                    pinDestination = active !== primary || retries == 1 || currentCoroutineContext()[PageImageUsage] != null ||
                        currentCoroutineContext()[ImageUploadApproval] != null || currentCoroutineContext()[LibraryTextRouting] != null
                ) { response ->
                    val code = response.code
                    requestTrace.recordStatus(code.toString())
                    retryAfter = response.header("Retry-After")
                    val body = response.body.string()
                    if (code !in 200..299) {
                        AppLogger.log(
                            "LlmClient",
                            "HTTP $code on ${redactEndpoint(endpoint)}: ${responseParser.summarizeBody(body)}"
                        )
                        if (operation.startsWith("text:") && isContextOverflow(code, body)) {
                            throw LlmResponseException(LlmErrorCode.Custom("CONTEXT_LENGTH_EXCEEDED"), body)
                        }
                        lastErrorCode = "HTTP $code"
                        lastErrorBody = body
                        null
                    } else {
                        // 截断优先于空内容判定，给用户更准确的错误原因（达到 max token 上限）。
                        val truncated = responseParser.isTruncatedResponse(body, protocol.format)
                        val content = if (truncated) null else responseParser.parseResponseContent(body, protocol.format)
                        if (truncated) {
                            val config = payload.optJSONObject("generationConfig")
                            val outputLimit = protocol.outputLimit(payload)
                            val thinkingConfig = config?.optJSONObject("thinkingConfig")
                            val thinkingEnabled = payload.opt("enable_thinking") as? Boolean
                            val effort = payload.optJSONObject("reasoning")?.opt("effort") as? String
                                ?: payload.opt("reasoning_effort") as? String
                            val thinkingBudget = protocol.fixedThinking(payload)
                            val (outputTokens, reasoningTokens) = responseParser.outputTokenUsage(body, protocol.format)
                            AppLogger.log(
                                "LlmClient",
                                "Truncated $contentLogLabel on ${redactEndpoint(endpoint)} " +
                                    "(prompt=$promptAsset, requestedOutputTokens=${outputLimit ?: "unset"}, " +
                                    "thinkingRequested=${thinkingEnabled ?: "unset"}, " +
                                    "reasoningEffort=${effort ?: "unset"}, requestedThinkingTokens=${thinkingBudget ?: "unset"}, " +
                                    "requestedThinkingLevel=${thinkingConfig?.opt("thinkingLevel") ?: "unset"}, " +
                                    "reportedOutputTokens=${outputTokens ?: "unavailable"}, " +
                                    "reportedReasoningTokens=${reasoningTokens ?: "unavailable"})"
                            )
                            requestTrace.recordStatus(LlmErrorCode.ResponseTruncated.value)
                            lastResponseException = LlmResponseException(
                                errorCode = LlmErrorCode.ResponseTruncated,
                                responseContent = appContext.getString(R.string.model_response_truncated),
                                cause = outputTokens?.takeIf { active === primary }?.let { TruncatedTokenUsage(it, reasoningTokens) }
                            )
                        } else if (content == null) {
                            AppLogger.log(
                                "LlmClient",
                                "Empty or invalid $contentLogLabel content from ${redactEndpoint(endpoint)}"
                            )
                            lastResponseException = LlmResponseException(
                                errorCode = LlmErrorCode.InvalidResponse,
                                responseContent = body.ifBlank {
                                    appContext.getString(R.string.model_response_empty_content)
                                }
                            )
                        } else {
                            validateContent?.invoke(content)
                            if (observeInput != null && response.priorResponse == null && response.request.url == request.url) {
                                inputUsage = responseParser.textInputUsage(body, protocol.format)
                            }
                            if (logModelIo) {
                                val loggedContent = if (sanitizePayloadForLog != null) {
                                    payloadBuilder.sanitizeModelIoForLog(content)
                                } else content
                                AppLogger.log("LlmClient", "Model output: $loggedContent")
                            }
                        }
                        content
                    }
                }
            } catch (e: LlmResponseException) {
                requestTrace.recordStatus(e.errorCode.value)
                lastResponseException = e
                null
            } catch (e: InterruptedIOException) {
                AppLogger.log("LlmClient", "Request timeout on ${redactEndpoint(endpoint)} (attempt $attempt)", e)
                requestTrace.recordStatus(LlmErrorCode.Timeout.value)
                lastErrorCode = LlmErrorCode.Timeout.value
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log("LlmClient", "Request failed on ${redactEndpoint(endpoint)} (attempt $attempt)", e)
                requestTrace.recordStatus(LlmErrorCode.NetworkError.value)
                lastErrorCode = LlmErrorCode.NetworkError.value
                null
            }
            currentCoroutineContext().ensureActive()
            budget.requireRemainingMs()
            val responseException = lastResponseException
            if (responseException != null) {
                // Invalid / empty content is retried by the caller's
                // executeWithModelResponseRetries; retrying here too would multiply the
                // attempt counts into up to retries x silentRetries real HTTP requests.
                requestTrace.logSummary("invalid_response")
                // 首字母大写以保持原日志格式："Response invalid on ..." / "Image response invalid on ..."
                AppLogger.log(
                    "LlmClient",
                    "${contentLogLabel.replaceFirstChar { it.uppercaseChar() }} invalid on ${redactEndpoint(endpoint)}: " +
                        responseParser.summarizeBody(responseException.responseContent)
                )
                throw responseException
            }
            if (result != null || !retryHandler.canRetry(attempt, retryPolicy, lastErrorCode, lastErrorBody) ||
                !retryHandler.backoffBeforeRetry(attempt, retryPolicy, lastErrorCode, retryAfter, budget)) {
                if (result != null) {
                    if (active !== primary) currentCoroutineContext()[TaskOutcomes]?.used(api.destinationLabel())
                    onValidated?.invoke(api)
                    inputUsage?.let { observeInput?.invoke(it) }
                    requestTrace.logSummary(if (validateContent != null) "validated_response" else "response_received")
                    return result
                }
                val errorCode = lastErrorCode
                if (errorCode != null) {
                    requestTrace.logSummary("failed")
                    AppLogger.log(
                        "LlmClient",
                        "Request failed on ${redactEndpoint(endpoint)}: $lastErrorCode, body=${responseParser.summarizeBody(lastErrorBody)}"
                    )
                    throw LlmRequestException(LlmErrorCode.from(errorCode), lastErrorBody)
                }
                requestTrace.logSummary("empty")
                return null
            }
        }
        return null
    }

    private suspend fun requestModelList(
        apiUrl: String,
        apiKey: String,
        apiFormat: ApiFormat,
        timeoutMs: Int,
        retries: Int
    ): List<String> {
        if (apiUrl.isBlank()) {
            throw LlmRequestException("MISSING_URL")
        }
        val endpoint = when (apiFormat) {
            ApiFormat.OPENAI_COMPATIBLE,
            ApiFormat.OPENAI_RESPONSES -> EndpointBuilder.buildOpenAiCompatibleModelsEndpoint(apiUrl)
            ApiFormat.GEMINI -> EndpointBuilder.buildGeminiModelsEndpoint(apiUrl, apiKey)
        }
        var lastErrorCode: String? = null
        var lastErrorBody: String? = null
        val retryPolicy = RetryPolicy(retries, RetryMode.DEFAULT)
        val budget = (currentCoroutineContext()[RequestBudgetContext] ?: RequestBudgetContext())
            .getOrStart(timeoutMs, retryPolicy.maxAttempts)
        for (attempt in 1..retryPolicy.maxAttempts) {
            currentCoroutineContext().ensureActive()
            lastErrorCode = null
            lastErrorBody = null
            var retryAfter: String? = null
            val attemptTimeoutMs = budget.attemptTimeoutMs(timeoutMs)
            val result = try {
                httpTransport.executeRequest(
                    request = httpTransport.buildModelListRequest(endpoint, apiKey, apiFormat),
                    timeoutMs = attemptTimeoutMs,
                    pinDestination = retries == 1
                ) { response ->
                    val code = response.code
                    retryAfter = response.header("Retry-After")
                    val body = response.body.string()
                    if (code !in 200..299) {
                        AppLogger.log(
                            "LlmClient",
                            "Model list HTTP $code on ${redactEndpoint(endpoint)}: ${responseParser.summarizeBody(body)}"
                        )
                        lastErrorCode = "HTTP $code"
                        lastErrorBody = body
                        null
                    } else {
                        val models = responseParser.parseModelList(body, apiFormat)
                        if (models.isEmpty()) {
                            lastErrorCode = "EMPTY_RESPONSE"
                            lastErrorBody = body
                        }
                        models
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log(
                    "LlmClient",
                    "Model list request failed on ${redactEndpoint(endpoint)} (attempt $attempt)",
                    e
                )
                lastErrorCode = "NETWORK_ERROR"
                null
            }
            if (!result.isNullOrEmpty() || !retryHandler.canRetry(attempt, retryPolicy, lastErrorCode, lastErrorBody) ||
                !retryHandler.backoffBeforeRetry(attempt, retryPolicy, lastErrorCode, retryAfter, budget)) {
                if (!result.isNullOrEmpty()) {
                    return result
                }
                if (lastErrorCode != null) {
                    AppLogger.log(
                        "LlmClient",
                        "Model list failed on ${redactEndpoint(endpoint)}: $lastErrorCode, body=${responseParser.summarizeBody(lastErrorBody)}"
                    )
                    throw LlmRequestException(lastErrorCode, lastErrorBody)
                }
                return emptyList()
            }
        }
        return emptyList()
    }

    private fun redactEndpoint(endpoint: String): String =
        EndpointBuilder.redactEndpoint(endpoint)

    companion object {
        internal fun buildOpenAiCompatibleChatEndpoint(baseUrl: String): String {
            return EndpointBuilder.buildOpenAiCompatibleChatEndpoint(baseUrl)
        }

        internal fun buildOpenAiResponsesApiEndpoint(baseUrl: String): String {
            return EndpointBuilder.buildOpenAiResponsesApiEndpoint(baseUrl)
        }

        internal fun buildOpenAiCompatibleModelsEndpoint(baseUrl: String): String {
            return EndpointBuilder.buildOpenAiCompatibleModelsEndpoint(baseUrl)
        }

        fun reservedRequestKeys(apiFormat: ApiFormat): Set<String> {
            return ReservedRequestKeys.forFormat(apiFormat)
        }
    }

    override fun resourceContext(): Context = appContext
}
