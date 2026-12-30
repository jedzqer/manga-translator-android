package com.manga.translate.translation

import com.manga.translate.library.LibraryPreferencesGateway
import com.manga.translate.settings.ApiSettings
import com.manga.translate.settings.FallbackRole
import com.manga.translate.settings.ImageFallbackPlan
import com.manga.translate.settings.OcrApiSettings
import com.manga.translate.settings.SettingsStore
import com.manga.translate.settings.destinationLabel
import com.manga.translate.storage.TranslationTaskDescriptor
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Per-submission image destinations. Do not retain provider credentials or persist approval. */
internal data class ImageUploadApproval(
    private val ocr: String?,
    private val vision: String?,
    private val manual: Boolean = false,
    val sources: Map<String, String?> = emptyMap(),
    val textDestinations: List<String> = emptyList(),
    val imagePlans: List<ImageFallbackPlan> = emptyList(),
    val fullVisualByFolder: Map<String, Boolean> = emptyMap()
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ImageUploadApproval> {
        private fun destination(model: ApiSettings) =
            listOf(model.providerId, model.apiUrl, model.modelName, model.apiFormat.prefValue)
                .joinToString("") { "${it.length}:$it" }.toByteArray().let { input ->
                    java.security.MessageDigest.getInstance("SHA-256").digest(input)
                        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
                }

        private fun destination(settings: OcrApiSettings, manual: Boolean = false): String? = when {
            manual && settings.manualBubblesUseApi -> "manual/" + settings.cacheIdentity()
            !settings.useLocalOcr -> "api/" + settings.cacheIdentity()
            settings.apiSupplementEnabled -> "supplement/" + settings.cacheIdentity()
            else -> null
        }

        fun captureFloating(settings: OcrApiSettings, model: ApiSettings?, manual: Boolean = false) =
            if (model != null) ImageUploadApproval(null, destination(model))
            else ImageUploadApproval(destination(settings, manual), null, manual)

        fun capture(settings: OcrApiSettings, model: ApiSettings?) =
            ImageUploadApproval(destination(settings), model?.let(::destination))

        fun capture(store: SettingsStore, descriptor: TranslationTaskDescriptor,
            preferences: LibraryPreferencesGateway? = null): ImageUploadApproval {
            val usesOcr = descriptor.tasks.any { !it.useVlDirectTranslate || it.fullTranslate }
            val usesVision = descriptor.tasks.any { it.useVlDirectTranslate && !it.fullTranslate }
            val ocr = if (usesOcr) destination(store.loadResolvedOcrApiSettings()) else null
            val catalog = store.aiCatalog.load()
            return ImageUploadApproval(
                ocr,
                if (usesVision) store.visualTranslationModel()?.let(::destination) else null,
                textDestinations = if (!usesOcr) emptyList() else buildList {
                    catalog.api(catalog.main)?.let { add(it.destinationLabel()) }
                    store.textFallback.selected(catalog).forEach { model ->
                        catalog.api(model.id)?.let { add(it.destinationLabel()) }
                    }
                },
                imagePlans = buildList {
                    if (ocr != null) add(store.textFallback.imagePlan(catalog, FallbackRole.OCR))
                    if (usesVision) add(store.textFallback.imagePlan(catalog, FallbackRole.VL))
                },
                fullVisualByFolder = if (preferences == null) emptyMap() else descriptor.tasks
                    .filter { it.useVlDirectTranslate && !it.fullTranslate }
                    .associate { it.folderPath to preferences.isVlFullVisualEnabled(File(it.folderPath)) }
            )
        }
    }

    suspend fun withSources(descriptor: TranslationTaskDescriptor): ImageUploadApproval {
        if (imagePlans.isEmpty()) return this
        val paths = descriptor.tasks.flatMap { it.imagePaths }
        return copy(sources = paths.associateWith { File(it).sourceDigest() })
    }

    suspend fun changedSources(): List<String> = sources.keys.filterNot { matches(File(it)) }

    suspend fun matches(file: File): Boolean {
        if (imagePlans.isEmpty()) return true
        val expected = sources[file.absolutePath] ?: return false
        return expected == file.sourceDigest()
    }

    fun allows(settings: OcrApiSettings) = destination(settings, manual) == ocr
    fun allowsUpload(settings: OcrApiSettings) = ocr != null && allows(settings)
    fun allows(model: ApiSettings) = destination(model) == vision
}

internal suspend fun File.sourceDigest(): String? {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    return try {
        if (!isFile) return null
        inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().toHexString()
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
