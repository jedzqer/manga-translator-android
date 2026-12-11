package com.manga.translate.network

import android.util.JsonReader
import android.util.JsonToken
import com.manga.translate.settings.ModelCapabilities
import com.manga.translate.settings.ModelContextLimits
import java.io.File
import java.io.Reader
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Only the public directory is fetched. Provider URLs, model queries and keys stay on device. */
internal class ModelsDevDirectory(cacheDir: File, private val transport: HttpTransport) {
    private val file = File(cacheDir, "models-dev.json")

    suspend fun lookup(endpoint: String, model: String): ModelCapabilities? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!file.exists() || System.currentTimeMillis() - file.lastModified() > 86_400_000L) {
                val temp = File.createTempFile("models-dev-", ".tmp", file.parentFile)
                try {
                    transport.executeRequest(Request.Builder().url("https://models.dev/api.json").build(), 15000) {
                        check(it.isSuccessful)
                        temp.outputStream().use { out -> it.body.byteStream().copyTo(out) }
                    }
                    val match = temp.bufferedReader().use { parse(it, endpoint, model) }
                    temp.renameTo(file)
                    return@withLock match
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!file.exists()) return@withLock null
                } finally {
                    temp.delete()
                }
            }
            file.bufferedReader().use { parse(it, endpoint, model) }
        }
    }

    companion object {
        private val lock = Mutex()
        private val official = mapOf("openai" to "api.openai.com", "google" to "generativelanguage.googleapis.com",
            "anthropic" to "api.anthropic.com", "deepseek" to "api.deepseek.com", "openrouter" to "openrouter.ai")

        internal fun parse(source: Reader, endpoint: String, model: String): ModelCapabilities? {
            val host = URI(endpoint).host ?: return null
            val exact = mutableSetOf<ModelCapabilities>()
            val other = mutableSetOf<ModelCapabilities>()
            JsonReader(source).use { reader ->
                reader.fields { provider ->
                    var apiHost: String? = official[provider]
                    var capabilities: ModelCapabilities? = null
                    reader.fields { key ->
                        when (key) {
                            "api" -> if (reader.peek() == JsonToken.STRING) {
                                val address = reader.nextString()
                                apiHost = runCatching { URI(address).host }.getOrNull() ?: apiHost
                            } else reader.skipValue()
                            "models" -> reader.fields { id ->
                                if (id == model) capabilities = readModel(reader) else reader.skipValue()
                            }
                            else -> reader.skipValue()
                        }
                    }
                    capabilities?.let { if (host.equals(apiHost, true)) exact.add(it) else other.add(it) }
                }
            }
            return (exact.ifEmpty { other }).singleOrNull()
        }

        private fun JsonReader.fields(read: (String) -> Unit) {
            if (peek() != JsonToken.BEGIN_OBJECT) { skipValue(); return }
            beginObject()
            while (hasNext()) read(nextName())
            endObject()
        }

        private fun JsonReader.strings(): List<String> = buildList {
            beginArray()
            while (hasNext()) {
                if (peek() == JsonToken.STRING) add(nextString()) else skipValue()
            }
            endArray()
        }

        private fun readModel(reader: JsonReader): ModelCapabilities {
            var vision: Boolean? = null
            var reasoning: Boolean? = null
            var efforts = emptyList<String>()
            val limits = mutableMapOf<String, Int>()
            reader.fields { key ->
                when (key) {
                    "modalities" -> reader.fields { modality ->
                        if (modality == "input" && reader.peek() == JsonToken.BEGIN_ARRAY)
                            vision = "image" in reader.strings() else reader.skipValue()
                    }
                    "reasoning" -> if (reader.peek() == JsonToken.BOOLEAN) reasoning = reader.nextBoolean() else reader.skipValue()
                    "limit" -> reader.fields { name ->
                        if (reader.peek() == JsonToken.NUMBER) reader.nextString().toIntOrNull()?.takeIf { it > 0 }
                            ?.let { limits[name] = it } else reader.skipValue()
                    }
                    "reasoning_options" -> if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            var type = ""
                            var values = emptyList<String>()
                            reader.fields { field ->
                                when (field) {
                                    "type" -> if (reader.peek() == JsonToken.STRING) type = reader.nextString() else reader.skipValue()
                                    "values" -> if (reader.peek() == JsonToken.BEGIN_ARRAY) values = reader.strings() else reader.skipValue()
                                    else -> reader.skipValue()
                                }
                            }
                            if (type == "effort") efforts = values
                        }
                        reader.endArray()
                    } else reader.skipValue()
                    else -> reader.skipValue()
                }
            }
            return ModelCapabilities(vision, reasoning, efforts, ModelContextLimits(limits["input"], limits["output"], limits["context"]))
        }
    }
}
