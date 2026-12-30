package com.manga.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.platform.app.InstrumentationRegistry
import com.manga.translate.di.AppContainer
import com.manga.translate.di.appContainer
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.OcrBubble
import com.manga.translate.model.OcrMetadata
import com.manga.translate.model.PageOcrResult
import com.manga.translate.model.TranslationLanguage
import com.manga.translate.network.LlmBubbleTranslationRequestItem
import com.manga.translate.settings.AiProvider
import com.manga.translate.settings.SavedAiModel
import com.manga.translate.translation.buildDetectionStrategyTag
import com.manga.translate.translation.cachedLanguageSample
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit opt-in only. Ordinary connected tests must leave the library alone. */
class EmulatorDemoTest {
    @Test fun prepare() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("demo") == "Qingxu_API_35")
        check(android.os.Build.MODEL.contains("sdk_gphone"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.appContainer
        val catalog = app.settingsStore.aiCatalog
        val provider = AiProvider(url = "http://10.0.2.2:18765/v1", key = "local-demo", retries = 1)
        val model = SavedAiModel(provider.id, "manga-demo")
        val ocr = app.settingsStore.loadOcrApiSettings()
        check(ocr.useLocalOcr && !ocr.apiSupplementEnabled) { "Demo requires default local OCR" }
        check(catalog.load().providers.all { it.url == provider.url && it.key == provider.key }) {
            "Existing provider configuration preserved. Use an empty test profile."
        }
        val probe = runBlocking {
            app.llmClient.translateBubbleItems(
                listOf(LlmBubbleTranslationRequestItem(7, "出発しよう！")), emptyMap(),
                apiSettings = provider.api(model.name), retryCount = 0
            )
        }
        check(probe?.items?.single()?.translation == "出发吧！") { "Unexpected demo API response" }
        catalog.update { current ->
            if (current.api(current.main)?.modelName == model.name) current else {
                check(current.models.isEmpty() && current.providers.isEmpty())
                current.copy(providers = listOf(provider), models = listOf(model), main = model.id)
            }
        }
        if (args.getString("verify") == "true") verifyPipeline(app)
        val repo = app.libraryRepository
        val existing = repo.listFolders().map { it.name }
        val names = listOf("模拟漫画 A · 星夜列车", "模拟漫画 B · 海边车站", "模拟漫画 C · OCR 字样集")
        names.forEachIndexed { book, name ->
            if (name in existing && args.getString("fresh") != "true") return@forEachIndexed
            val stage = requireNotNull(repo.beginFolderImport(name, uniqueTarget = true))
            try {
                val raw = book == 2
                val pageCount = if (raw) 4 else 8
                for (page in 1..pageCount) {
                    val file = File(stage.folder, "0$page.png")
                    val bubbles = drawPage(file, book, page)
                    if (raw) continue // Exercise detection and recognition from pixels.
                    val strategy = buildDetectionStrategyTag(800, 1120)
                    val mode = "local_ppocrv6_small_rec|$strategy|bubbles_and_text"
                    app.ocrStore.save(file, PageOcrResult(file, 800, 1120, bubbles, mode,
                        OcrMetadata(sourceLastModified = file.lastModified(), sourceFileSize = file.length(),
                            language = TranslationLanguage.JA_TO_ZH.name, cacheMode = mode, engineModel = "local:$mode")))
                    check(context.cachedLanguageSample(file, TranslationLanguage.JA_TO_ZH, ocr, false) == bubbles.map { it.text })
                }
                checkNotNull(stage.commit())
            } finally {
                stage.discard()
            }
        }
    }

    private fun verifyPipeline(app: AppContainer) {
        val stage = checkNotNull(app.libraryRepository.beginFolderImport("OCR verification", uniqueTarget = true))
        try {
            val file = File(stage.folder, "probe.png")
            drawPage(file, book = 2, page = 1)
            val pipeline = app.createTranslationPipeline()
            val result = app.localModelMemoryManager.acquire("EmulatorDemo").use {
                runBlocking {
                    pipeline.translateImage(file, mutableMapOf(), forceOcr = true) { android.util.Log.i("EmulatorDemo", it) }
                }
            }
            checkNotNull(result) { "Translation failed. Check the EmulatorDemo and Pipeline logs." }
            pipeline.saveResult(file, result)
            val rows = checkNotNull(app.translationStore.load(file)).bubbles
            check(rows.all { it.translatedText.isNotBlank() }) { "Missing demo translation" }
            fun expectOnce(source: BubbleSource, text: String, top: Int) {
                val matches = rows.filter {
                    it.source == source && it.rect.centerY() in top.toFloat()..(top + 490f) && text in it.originalText
                }
                check(matches.size == 1) { "Expected one $source '$text' at y=$top. Found " +
                    rows.joinToString { "${it.source} ${it.originalText} ${it.rect}" } }
            }
            expectOnce(BubbleSource.BUBBLE_DETECTOR, "出発", 78)
            expectOnce(BubbleSource.BUBBLE_DETECTOR, "海が見える", 590)
            for (top in listOf(78, 590)) expectOnce(BubbleSource.TEXT_DETECTOR, "終点まで", top)
        } finally {
            app.translationStore.delete(File(stage.folder, "probe.png"))
            stage.discard()
        }
    }

    private fun drawPage(file: File, book: Int, page: Int): List<OcrBubble> {
        val lines = listOf("出発しよう！", "海が見えるよ。", "次はどこ？", "もうすぐ駅だ。", "星がきれい！", "また明日。")
        val bitmap = Bitmap.createBitmap(800, 1120, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bitmap)
            c.drawColor(Color.WHITE)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
            val ink = Color.rgb(25, 36, 57)
            val sky = if (book == 0) Color.rgb(58, 82, 139) else Color.rgb(136, 211, 223)
            val gold = Color.rgb(255, 203, 110)
            p.color = ink
            p.textSize = 26f
            c.drawText(if (book == 0) "NIGHT EXPRESS   /   0$page" else "SEASIDE   /   0$page", 400f, 49f, p)
            val bubbles = List(2) { i ->
                val top = 78f + 512f * i
                c.save()
                c.translate(0f, top)
                c.clipRect(28f, 0f, 772f, 490f)
                c.drawColor(sky)
                p.color = gold
                val x = if (i == 0) 130f + 12 * page else 670f - 12 * page
                c.drawCircle(x, 112f, 66f, p)
                p.color = ink
                c.drawRect(0f, 276f, 800f, 490f, p)
                repeat(12) { j ->
                    p.color = sky
                    val left = (j * 137 + page * 39) % 780f
                    c.drawRect(left, 292f + j * 16, left + 98f, 295f + j * 16, p)
                }
                c.translate((page * 43 + i * 120) % 440f - 35f, 0f)
                p.color = ink
                c.drawRoundRect(0f, 208f, 430f, 376f, 34f, 34f, p)
                p.color = Color.WHITE
                c.drawRoundRect(7f, 215f, 423f, 369f, 27f, 27f, p)
                repeat(5) { j ->
                    p.color = if ((page + j) % 3 == 0) gold else ink
                    c.drawRoundRect(24f + j * 80, 235f, 86f + j * 80, 302f, 9f, 9f, p)
                }
                p.color = Color.rgb(224, 79, 63)
                c.drawRect(7f, 322f, 423f, 340f, p)
                c.restore()
                val text = lines[(page - 1 + i + book * 3) % lines.size]
                if (book == 2) drawLettering(c, top, i, page, ink)
                val vertical = book == 2 && (i + page) % 2 == 0
                val center = if (i == 0) 550f else 250f
                val axis = if (i == 0) 655f else 145f
                val rect = if (vertical) RectF(axis - 86, top + 15, axis + 86, top + 384)
                    else RectF(center - 175, top + 22, center + 175, top + 170)
                p.color = Color.WHITE
                c.drawOval(rect, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 5f
                p.color = ink
                c.drawOval(rect, p)
                p.style = Paint.Style.FILL
                p.isFakeBoldText = book == 2 && page % 2 == 0
                p.textSize = if (vertical) 40f else 36f
                if (vertical) {
                    text.forEachIndexed { n, ch ->
                        c.drawText(ch.toString(), axis, rect.centerY() + 14 + (n - (text.length - 1) / 2f) * 44, p)
                    }
                } else c.drawText(text, center, rect.centerY() + 12f, p)
                OcrBubble(id = i, rect = rect, text = text, source = BubbleSource.BUBBLE_DETECTOR)
            }
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return bubbles
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawLettering(c: Canvas, top: Float, panel: Int, page: Int, ink: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = panel == 0
            textSize = if (panel == 0) 50f else 34f
            strokeWidth = 10f
            strokeJoin = Paint.Join.ROUND
        }
        val caption = listOf("終点まであと少し", "海辺の小さな駅", "急いでください", "最終列車が来た")[page - 1]
        c.save()
        c.translate(400f, top + 455)
        if (panel == 0) c.rotate(-5f)
        p.color = ink
        p.style = Paint.Style.STROKE
        c.drawText(caption, 0f, 0f, p)
        p.style = Paint.Style.FILL
        p.color = if (panel == 0) Color.YELLOW else Color.WHITE
        c.drawText(caption, 0f, 0f, p)
        c.restore()
    }
}
