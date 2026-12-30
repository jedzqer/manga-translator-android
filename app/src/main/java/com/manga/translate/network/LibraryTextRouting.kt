package com.manga.translate.network

import com.manga.translate.model.ApiFormat
import com.manga.translate.settings.ApiSettings
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import org.json.JSONObject

/** Opt-in only at the library text boundary. Floating, image and OCR calls never inherit a route. */
internal class LibraryTextRouting : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LibraryTextRouting>
    val formats = mutableMapOf<String, ApiFormat>()
}

internal data class ModelAttempt(
    val settings: ApiSettings,
    val timeoutMs: Int,
    val payload: JSONObject,
    val protocol: RequestProtocolCapabilities,
    val calibration: TextUsageCalibration.Session?
)

/** A fallback OCR result is never reusable under the primary deployment's metadata. */
internal class PageImageUsage : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PageImageUsage>
    @Volatile var usedFallback = false
        private set
    private val formats = mutableSetOf<ApiFormat>()

    @Synchronized fun record(api: ApiSettings, fallback: Boolean) {
        if (fallback) usedFallback = true
        formats.add(api.apiFormat)
    }

    @Synchronized fun format(primary: ApiFormat): String = when (formats.size) {
        0 -> primary.prefValue
        1 -> formats.first().prefValue
        else -> ""
    }
}
