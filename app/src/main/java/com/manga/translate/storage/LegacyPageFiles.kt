package com.manga.translate.storage

import com.manga.translate.platform.ImageFileSupport
import java.io.File
import java.io.IOException

internal object LegacyPageFiles {
    private fun isSharedName(stem: String) = stem.startsWith('.') || stem.endsWith(".ocr") ||
        stem == "glossary" || stem.startsWith("glossary_") || stem == "synopsis" || stem.startsWith("synopsis_")

    fun removeRecoveryFile(image: File) {
        val folder = image.absoluteFile.parentFile ?: return
        val stem = image.nameWithoutExtension
        val file = File(folder, "$stem.json")
        if (isSharedName(stem) || !file.isFile) return
        if (folder.list()?.none { it.substringBeforeLast('.') == stem &&
                ImageFileSupport.isSupportedSourceImageFileName(it) } == true) file.delete()
    }

    /** Match the old filename rule only here. Non-page files such as OCR and glossaries stay independent. */
    fun legacyPages(folder: File): Sequence<Pair<String, StoredPage>> = sequence {
        val files = folder.list() ?: throw IOException("Could not enumerate chapter")
        val images = files.filter(ImageFileSupport::isSupportedSourceImageFileName).groupBy { it.substringBeforeLast('.') }
        for (name in files) {
            if (!name.endsWith(".json")) continue
            val source = File(folder, name)
            if (!source.isFile) continue
            val stem = name.removeSuffix(".json")
            val matches = images[stem].orEmpty()
            val json = TranslationJson.readLegacy(source)
            if (name.endsWith(".ocr.json") && OcrStore.migrateCache(source, json)) continue
            if (json.optJSONArray("bubbles") == null && isSharedName(stem)) continue
            val image = json.optString("image")
            val targets = when {
                image in matches -> listOf(image)
                matches.isNotEmpty() -> matches // Previous releases displayed the shared file on each page.
                json.optJSONArray("bubbles") != null && File(image).name == image &&
                    image.substringBeforeLast('.') == stem && ImageFileSupport.isSupportedSourceImageFileName(image) -> listOf(image)
                else -> continue
            }
            for (target in targets) yield(target to TranslationJson.legacy(source, target, json))
        }
    }
}
