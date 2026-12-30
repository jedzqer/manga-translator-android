package com.manga.translate.settings

import com.manga.translate.platform.AppLogger
import com.manga.translate.network.RequestProtocolCapabilities
import com.manga.translate.model.ApiFormat
import com.manga.translate.model.ThinkingLength
import java.net.URI
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class AiProvider(
    val id: String = UUID.randomUUID().toString(),
    val url: String = "",
    val key: String = "",
    val format: ApiFormat = ApiFormat.OPENAI_COMPATIBLE,
    val timeout: Int = SettingsStore.DEFAULT_API_TIMEOUT_SECONDS,
    val retries: Int = SettingsStore.DEFAULT_API_RETRY_COUNT,
    val custom: List<CustomRequestParameter> = emptyList()
) {
    val domain get() = runCatching { URI(url).host }.getOrNull() ?: url
    fun withConnection(url: String, key: String, format: ApiFormat, timeout: Int, retries: Int): AiProvider {
        // Floating caches use provider ID and model name to identify the deployment.
        val newId = if (this.url == url && this.format == format) id else UUID.randomUUID().toString()
        return copy(id = newId, url = url, key = key, format = format, timeout = timeout, retries = retries)
    }
    fun api(model: String) = ApiSettings(url, key, model, format, id)
}

internal data class ModelCapabilities(
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
    val efforts: List<String> = emptyList(),
    val limits: ModelContextLimits = ModelContextLimits()
)

internal data class SavedAiModel(
    val provider: String,
    val name: String,
    val id: String = UUID.randomUUID().toString(),
    val capabilities: ModelCapabilities = ModelCapabilities(),
    val parameters: LlmParameterSettings = LlmParameterSettings()
)

internal fun SavedAiModel.withEdits(cap: ModelCapabilities, params: LlmParameterSettings): SavedAiModel {
    if (cap.reasoning == capabilities.reasoning && cap.efforts == capabilities.efforts)
        return copy(capabilities = cap, parameters = params)
    val supported = cap.reasoning == true
    return copy(capabilities = cap.copy(efforts = cap.efforts.takeIf { supported }.orEmpty()),
        parameters = params.copy(effort = params.effort?.takeIf { supported && it in cap.efforts },
            enableThinking = params.enableThinking.takeIf { supported },
            thinkingLength = if (supported) params.thinkingLength else ThinkingLength.AUTO))
}

internal data class AiModelCatalog(
    val providers: List<AiProvider> = emptyList(),
    val models: List<SavedAiModel> = emptyList(),
    val main: String? = null,
    val vl: String? = null,
    val ocr: String? = null
) {
    fun model(id: String?) = models.find { it.id == id }
    fun provider(id: String?) = providers.find { it.id == id }
    fun api(id: String?) = model(id)?.let { provider(it.provider)?.api(it.name) }
    fun visionApi(id: String?) = api(id)?.takeIf { model(id)?.capabilities?.vision == true }
    fun find(settings: ApiSettings) = models.find { it.provider == settings.providerId && it.name == settings.modelName &&
        provider(it.provider)?.let { p -> p.url == settings.apiUrl && p.format == settings.apiFormat } == true }

    fun label(model: SavedAiModel): String {
        if (models.count { it.name == model.name } < 2) return model.name
        val p = requireNotNull(provider(model.provider))
        val sameDomain = providers.filter { it.domain == p.domain }
        val prefix = if (sameDomain.size == 1) p.domain else "${p.domain} (${sameDomain.indexOf(p) + 1})"
        return "$prefix / ${model.name}"
    }

    fun saveProvider(previousId: String, provider: AiProvider): AiModelCatalog {
        val previous = provider(previousId) ?: return copy(providers = providers + provider)
        val connections = providers.map { if (it.id == previousId) provider else it }
        if (previous.url == provider.url && previous.format == provider.format) return copy(providers = connections)
        return copy(providers = connections, models = models.map { model ->
            if (model.provider != previousId) model else model.copy(
                provider = provider.id, capabilities = ModelCapabilities(),
                parameters = model.parameters.copy(effort = null, enableThinking = null, thinkingLength = ThinkingLength.AUTO)
            )
        }, ocr = ocr.takeUnless { model(it)?.provider == previousId })
    }

    fun save(model: SavedAiModel): AiModelCatalog {
        require(provider(model.provider) != null)
        require(models.none { it.name == model.name && it.provider == model.provider && it.id != model.id })
        val list = if (model(model.id) == null) models + model else models.map { if (it.id == model.id) model else it }
        return copy(models = list, main = if (models.isEmpty()) model.id else main,
            ocr = ocr.takeUnless { it == model.id && model.capabilities.vision != true })
    }

    fun remove(ids: Set<String>) = copy(models = models.filterNot { it.id in ids },
        main = main.takeUnless { it in ids }, ocr = ocr.takeUnless { it in ids },
        vl = vl.takeUnless { it in ids })
}

/** One preference transaction covers additions, cascading deletion and role selections. */
internal class AiModelCatalogStore(private val storage: SettingsStoreStorage, private val migrate: () -> AiModelCatalog) {
    private var cachedRaw: String? = null
    private var cached: AiModelCatalog? = null
    private val locked = mutableMapOf<String, String>()

    fun existing(): AiModelCatalog? = synchronized(lock) {
        val raw = try {
            storage.prefs.getString(KEY, null) ?: return null
        } catch (_: ClassCastException) {
            return AiModelCatalog()
        }
        if (raw != cachedRaw || locked.isNotEmpty()) {
            locked.clear()
            cached = try {
                val root = JSONObject(raw)
                CredentialFields.catalog(root) { scope, ref ->
                    try {
                        storage.vault.open(scope, ref)
                    } catch (_: Exception) {
                        // Show the affected account without a usable key. Retry on the next read.
                        locked[scope] = ref
                        ""
                    }
                }
                readCatalog(root.toString())
            } catch (_: Exception) {
                // Keep damaged preferences intact until the user saves or restores a catalog.
                AppLogger.log("Settings", "Invalid AI model catalog")
                return AiModelCatalog()
            }
            cachedRaw = raw
        }
        cached
    }
    fun load(): AiModelCatalog = synchronized(lock) {
        existing() ?: run {
            locked.clear()
            cachedRaw = null
            cached = null
            storage.canMigrateCatalog = true
            migrate()
        }.also { initial ->
            if (storage.canMigrateCatalog) {
                runCatching { write(initial) }.onFailure { AppLogger.error("Settings", "Catalog encryption deferred") }
            }
        }
    }
    fun update(transform: (AiModelCatalog) -> AiModelCatalog) = synchronized(lock) {
        val current = load()
        // A transient Keystore failure must not turn the empty display state into a saved catalog.
        check((cachedRaw != null || storage.canMigrateCatalog) && storage.prefs.getString(KEY, null) == cachedRaw)
        write(transform(current))
    }

    private fun write(state: AiModelCatalog) = synchronized(CredentialFields) {
        check(storage.prefs.getString(KEY, null) == cachedRaw)
        val root = encode(state)
        val previous = mutableMapOf<String, String>()
        cachedRaw?.let { raw -> CredentialFields.catalog(JSONObject(raw)) { scope, ref ->
            previous[scope] = ref
            ref
        } }
        val unchanged = mutableMapOf<String, String>()
        cached?.let { catalog -> CredentialFields.catalog(encode(catalog)) { scope, key ->
            unchanged[scope] = key
            key
        } }
        CredentialFields.catalog(root) { scope, key ->
            val ref = previous[scope]
            when {
                key.isEmpty() && scope in locked -> locked.getValue(scope)
                ref != null && CredentialVault.isReference(ref) && unchanged[scope] == key -> ref
                else -> storage.vault.seal(scope, key)
            }
        }
        val raw = root.toString()
        storage.editSettings(setOf(KEY)) { putString(KEY, raw) }
        cached = state
        cachedRaw = raw
    }

    companion object {
        const val KEY = "ai_model_catalog_v1"
        private val lock = Any()

        fun readCatalog(raw: String): AiModelCatalog {
            val catalog = decode(JSONObject(raw))
            val providerIds = catalog.providers.map { it.id }.toSet()
            val modelIds = catalog.models.map { it.id }.toSet()
            require(providerIds.size == catalog.providers.size && providerIds.none(String::isBlank))
            require(modelIds.size == catalog.models.size && modelIds.none(String::isBlank))
            require(catalog.models.all { it.provider in providerIds && it.name.isNotBlank() })
            require(catalog.models.distinctBy { it.provider to it.name }.size == catalog.models.size)
            require(listOfNotNull(catalog.main, catalog.ocr, catalog.vl).all { it in modelIds })
            require(catalog.ocr == null || catalog.visionApi(catalog.ocr) != null)
            return catalog
        }
    }
}

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
private inline fun <reified T> JSONObject.optional(key: String): T? =
    if (isNull(key)) null else requireNotNull(opt(key) as? T) { "Invalid catalog field: $key" }
private fun JSONObject.string(key: String) = optional<String>(key)
private fun JSONObject.requiredString(key: String) = requireNotNull(string(key))
private fun JSONObject.int(key: String) = optional<Number>(key)?.let { number ->
    number.toInt().also { require(it.toDouble() == number.toDouble()) }
}
private fun JSONObject.requiredInt(key: String, range: IntRange): Int =
    requireNotNull(int(key)).also { require(it in range) }
private fun JSONObject.double(key: String) = optional<Number>(key)?.toDouble()?.also { require(it.isFinite()) }
private fun encode(c: AiModelCatalog) = JSONObject()
    .put("providers", JSONArray(c.providers.map { p -> JSONObject()
        .put("id", p.id).put("url", p.url).put("key", p.key).put("format", p.format.prefValue)
        .put("timeout", p.timeout).put("retries", p.retries)
        .put("custom", JSONArray(p.custom.map { JSONObject().put("key", it.key).put("value", it.value).put("enabled", it.enabled) }))
    }))
    .put("models", JSONArray(c.models.map { m ->
        val cap = m.capabilities
        val params = m.parameters
        JSONObject().put("id", m.id).put("provider", m.provider).put("name", m.name)
            .put("vision", cap.vision).put("reasoning", cap.reasoning).put("efforts", JSONArray(cap.efforts))
            .put("input", cap.limits.maxInputTokens).put("output", cap.limits.maxOutputTokens).put("context", cap.limits.contextWindowTokens)
            .put("temperature", params.temperature).put("topP", params.topP).put("topK", params.topK)
            .put("maxOutput", params.maxOutputTokens).put("enableThinking", params.enableThinking)
            .put("length", params.thinkingLength.prefValue).put("effort", params.effort)
            .put("frequency", params.frequencyPenalty).put("presence", params.presencePenalty)
    }))
    .put("main", c.main).put("vl", c.vl).put("ocr", c.ocr)

private fun decode(root: JSONObject) = AiModelCatalog(
    providers = root.getJSONArray("providers").objects().map { p ->
        val format = p.requiredString("format")
        AiProvider(
            id = p.requiredString("id"), url = p.requiredString("url"), key = p.requiredString("key"),
            format = ApiFormat.entries.single { it.prefValue == format },
            timeout = p.requiredInt("timeout", SettingsStore.MIN_API_TIMEOUT_SECONDS..SettingsStore.MAX_API_TIMEOUT_SECONDS),
            retries = p.requiredInt("retries", SettingsStore.MIN_API_RETRY_COUNT..SettingsStore.MAX_API_RETRY_COUNT),
            custom = p.getJSONArray("custom").objects().map {
                CustomRequestParameter(it.requiredString("key"), it.requiredString("value"), requireNotNull(it.optional<Boolean>("enabled")))
            }
        )
    },
    models = root.getJSONArray("models").objects().map { m ->
        val efforts = m.getJSONArray("efforts")
        SavedAiModel(m.requiredString("provider"), m.requiredString("name"), m.requiredString("id"),
            ModelCapabilities(m.optional<Boolean>("vision"), m.optional<Boolean>("reasoning"),
                (0 until efforts.length()).map { requireNotNull(efforts.opt(it) as? String) }, ModelContextLimits(m.int("input"), m.int("output"), m.int("context"))),
            LlmParameterSettings(m.double("temperature"), m.double("topP"), m.int("topK"), m.int("maxOutput"),
                m.optional<Boolean>("enableThinking"), ThinkingLength.fromPref(m.string("length")),
                m.double("frequency"), m.double("presence"), m.string("effort")))
    },
    main = root.string("main"), vl = root.string("vl"), ocr = root.string("ocr")
)

internal fun migrateAiCatalog(current: AiProviderProfile, profiles: AiProviderProfilesState,
    hasMainSettings: Boolean): AiModelCatalog {
    var result = AiModelCatalog()
    fun import(profile: AiProviderProfile, active: Boolean) {
        val api = profile.mainSettings
        val provider = AiProvider(url = api.apiUrl, key = api.apiKey, format = api.apiFormat,
            timeout = profile.apiTimeoutSeconds, retries = profile.apiRetryCount, custom = profile.customRequestParameters)
        val hasMain = api.apiUrl.isNotBlank() && (!active || hasMainSettings)
        if (hasMain) {
            result = result.copy(providers = result.providers + provider)
            if (api.modelName.isNotBlank()) {
                val limits = profile.modelContextEntries.find { it.identity == ModelContextIdentity.from(api) }?.limits
                val parameters = profile.llmParameters
                val effort = if (parameters.enableThinking == true)
                    RequestProtocolCapabilities.resolve(api).legacyEffort(parameters.thinkingLength) else null
                val model = SavedAiModel(provider.id, api.modelName, parameters = parameters.copy(effort = effort),
                    capabilities = ModelCapabilities(reasoning = true.takeIf { profile.llmParameters.enableThinking == true },
                        efforts = listOfNotNull(effort), limits = limits ?: ModelContextLimits()))
                result = result.copy(models = result.models + model, main = if (active) model.id else result.main)
            }
        }
        val ocr = profile.ocrSettings
        val inheritsMain = hasMain && (!ocr.useLocalOcr || ocr.apiSupplementEnabled || ocr.manualBubblesUseApi)
        if (!inheritsMain && ocr.modelName.isBlank() && ocr.apiUrl.isBlank() && ocr.apiKey.isBlank()) return
        val ocrProvider = provider.copy(url = ocr.apiUrl.ifBlank { api.apiUrl }, key = ocr.apiKey.ifBlank { api.apiKey.takeIf { ocr.apiUrl.isBlank() || ocr.apiUrl == api.apiUrl }.orEmpty() },
            format = ApiFormat.OPENAI_COMPATIBLE, timeout = ocr.timeoutSeconds)
        val p = if (hasMain && provider == ocrProvider) provider else
            ocrProvider.copy(id = UUID.randomUUID().toString(), timeout = ocr.timeoutSeconds, custom = emptyList()).also {
                result = result.copy(providers = result.providers + it)
            }
        val raw = ocr.modelName.ifBlank { api.modelName }
        if (raw.isBlank()) return
        val model = result.models.find { it.provider == p.id && it.name == raw } ?: SavedAiModel(p.id, raw)
        val previousMain = result.main
        result = result.save(model.copy(capabilities = model.capabilities.copy(vision = true)))
            .copy(main = previousMain, ocr = if (active) model.id else result.ocr)
    }
    import(current, true)
    profiles.profiles.filter { it.name != profiles.activeProfileName || it.copy(name = current.name) != current }
        .forEach { import(it, false) }
    return result
}
