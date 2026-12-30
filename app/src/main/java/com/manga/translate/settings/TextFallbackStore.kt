package com.manga.translate.settings

import android.content.Context
import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class FallbackRole(val pref: String) {
    TEXT("order"), VL("vision"), OCR("ocr");

    fun primary(catalog: AiModelCatalog) = when (this) {
        TEXT -> catalog.main
        VL -> catalog.vl ?: catalog.main
        OCR -> catalog.ocr
    }
}

/** Device-local consent. No keys, source text, endpoint or transferable catalog setting. */
internal class TextFallbackStore(context: Context) {
    private val prefs = context.getSharedPreferences("text_fallback_consent", Context.MODE_PRIVATE)
    @Volatile var lastAttempt: String? = null

    /** Import may change custom parameters even when IDs and service URLs stay identical. */
    fun revokeAll() {
        check(prefs.edit().clear().commit())
        lastAttempt = null
    }

    private fun identity(catalog: AiModelCatalog, model: SavedAiModel): String {
        val provider = requireNotNull(catalog.provider(model.provider))
        val fields = listOf(model.id, model.name, provider.id, provider.url, provider.format.name)
        val bytes = fields.joinToString("") { "${it.length}:$it" }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun candidates(catalog: AiModelCatalog, role: FallbackRole = FallbackRole.TEXT) = catalog.models.filter { model ->
        val api = catalog.api(model.id) ?: return@filter false
        val url = api.apiUrl.toHttpUrlOrNull() ?: return@filter false
        (role == FallbackRole.TEXT || model.capabilities.vision == true) &&
            model.id != role.primary(catalog) && api.isValid() && url.username.isEmpty() && url.password.isEmpty() &&
            url.query == null && url.fragment == null
    }

    fun selected(catalog: AiModelCatalog, role: FallbackRole = FallbackRole.TEXT): List<SavedAiModel> {
        val order = prefs.getString(role.pref, null)?.split(',') ?: return emptyList()
        val main = catalog.model(role.primary(catalog)) ?: return emptyList()
        if (catalog.provider(main.provider) == null || order.first() != identity(catalog, main)) return emptyList()
        val eligible = candidates(catalog, role).associateBy { identity(catalog, it) }
        return order.drop(1).mapNotNull(eligible::get).distinctBy { it.id }
    }

    fun imagePlan(catalog: AiModelCatalog, role: FallbackRole,
        choices: List<SavedAiModel> = selected(catalog, role)): ImageFallbackPlan {
        require(role != FallbackRole.TEXT)
        val primary = catalog.visionApi(role.primary(catalog))?.takeIf(ApiSettings::isValid)
        val selected = if (primary == null) emptyList() else choices
        return ImageFallbackPlan(role, primary?.destinationLabel(), selected.map { identity(catalog, it) },
            selected.map { requireNotNull(catalog.api(it.id)).destinationLabel() })
    }

    fun save(catalog: AiModelCatalog, order: List<SavedAiModel>, role: FallbackRole = FallbackRole.TEXT) {
        val main = catalog.model(role.primary(catalog))
        val eligible = order.distinctBy { it.id }.filter { it in candidates(catalog, role) }
        val consent = if (main == null || eligible.isEmpty()) null else
            (listOf(main) + eligible).joinToString(",") { identity(catalog, it) }
        prefs.edit().putString(role.pref, consent).apply()
    }
}

internal fun ApiSettings.destinationLabel(): String {
    val url = apiUrl.toHttpUrlOrNull() ?: return modelName
    // Paths can include private tokens. Distinguish deployments without rendering the path.
    val deployment = MessageDigest.getInstance("SHA-256").digest(url.encodedPath.toByteArray())
        .take(5).joinToString("") { "%02x".format(it) }
    return "${url.scheme}://${url.host}:${url.port} #$deployment / $modelName · ${apiFormat.name}"
}

/** The queue holds only the approved destinations and fingerprints, never credentials. */
internal data class ImageFallbackPlan(
    val role: FallbackRole,
    val primaryLabel: String?,
    val fingerprints: List<String>,
    val labels: List<String>
) {
    fun resolve(catalog: AiModelCatalog, store: TextFallbackStore, primary: ApiSettings): List<ApiSettings> {
        if (fingerprints.isEmpty() || catalog.visionApi(role.primary(catalog)) != primary.copy(translationStyle = null))
            return emptyList()
        val selected = store.selected(catalog, role)
        if (store.imagePlan(catalog, role, selected) != this) return emptyList()
        return selected.mapNotNull { catalog.visionApi(it.id) }
    }
}
