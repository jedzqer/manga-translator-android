package com.manga.translate.rendering

import com.manga.translate.model.BubbleLayoutMode
import java.io.File
import com.manga.translate.di.appContainer
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.TextPaint
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.TranslationResult
import com.manga.translate.platform.AppLogger
import com.manga.translate.platform.ImageProcessingGuards
import com.manga.translate.settings.SettingsStore
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BubbleRenderer(context: Context) {
    private companion object {
        private const val DEFAULT_TEXT_COLOR = 0xFF1B1B1B.toInt()
    }

    private val appContext = context.applicationContext
    private val bubbleRenderSettings = SettingsStore(appContext).loadNormalBubbleRenderSettings()
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DEFAULT_TEXT_COLOR
        applyInitialTypefaceSettings(this)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val bubbleBounds = RectF()

    suspend fun render(
        source: Bitmap,
        translation: TranslationResult,
        layoutMode: BubbleLayoutMode,
        imageFile: File? = null,
        previousImage: File? = null,
        nextImage: File? = null
    ): Bitmap {
        ensureTypefaceAsync()
        return ImageProcessingGuards.withRenderPermit(
            width = source.width,
            height = source.height,
            tag = "BubbleRenderer"
        ) {
            try {
                renderInternal(source, translation, layoutMode, imageFile?.takeIf {
                    it.parentFile?.let(appContext.appContainer.libraryPreferencesGateway::isTypesettingEnabled) == true
                }, previousImage, nextImage)
            } catch (e: OutOfMemoryError) {
                AppLogger.log(
                    "BubbleRenderer",
                    "Render OOM for ${source.width}x${source.height}, bubbles=${translation.bubbles.size}",
                    e
                )
                throw e
            }
        }
    }

    private fun applyInitialTypefaceSettings(paint: TextPaint) {
        val typeface = BubbleFontResolver.resolveTypeface(
            appContext,
            bubbleRenderSettings.font,
            customUrl = bubbleRenderSettings.customFontUrl,
            customFileName = bubbleRenderSettings.customFontFileName,
            tag = "normal"
        )
        val style = if (bubbleRenderSettings.isBold) Typeface.BOLD else Typeface.NORMAL
        paint.typeface = Typeface.create(typeface, style)
    }

    private suspend fun ensureTypefaceAsync() {
        val typeface = withContext(Dispatchers.IO) {
            BubbleFontResolver.ensureTypeface(
                appContext,
                bubbleRenderSettings.font,
                bubbleRenderSettings.customFontUrl,
                bubbleRenderSettings.customFontFileName,
                "normal"
            )
        }
        val style = if (bubbleRenderSettings.isBold) Typeface.BOLD else Typeface.NORMAL
        textPaint.typeface = Typeface.create(typeface, style)
    }

    private suspend fun renderInternal(
        source: Bitmap,
        translation: TranslationResult,
        layoutMode: BubbleLayoutMode,
        typesetFile: File?,
        previousImage: File?,
        nextImage: File?
    ): Bitmap {
        val output = ensureMutableArgbBitmap(source)
        // When render mutates the caller's bitmap, preserve an untouched image for
        // background sampling so overlapping free bubbles do not sample prior fills.
        val samplingBitmap = if (output === source && translation.bubbles.any { typesetFile == null || it.source != BubbleSource.TEXT_DETECTOR }) {
            source.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw OutOfMemoryError("Failed to allocate bitmap sampling snapshot")
        } else {
            source
        }
        val canvas = Canvas(output)
        val scaleX = if (translation.width > 0) {
            output.width.toFloat() / translation.width.toFloat()
        } else {
            1f
        }
        val scaleY = if (translation.height > 0) {
            output.height.toFloat() / translation.height.toFloat()
        } else {
            1f
        }
        try {
            val inkColors = mutableMapOf<BubbleTranslation, TypesetInk>()
            val repaired = mutableSetOf<BubbleTranslation>()
            val originals = mutableSetOf<BubbleTranslation>()
            if (typesetFile != null) {
                val page = RectF(0f, 0f, output.width.toFloat(), output.height.toFloat())
                for (bubble in translation.bubbles) {
                    val region = TypesetRegion.from(bubble, translation.width, translation.height, bubbleRenderSettings,
                        previous = previousImage, next = nextImage) ?: continue
                    val patch = try {
                        appContext.appContainer.typesetOverlays.patch(typesetFile, region)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.log("Typesetting", "Export repair failed for ${typesetFile.name}", e)
                        null
                    } catch (e: LinkageError) {
                        AppLogger.log("Typesetting", "Native repair unavailable", e)
                        null
                    }
                    if (patch == null || patch.keepOriginal) {
                        originals.add(bubble)
                        continue
                    }
                    patch.ink?.let { inkColors[bubble] = it }
                    val bitmap = patch.bitmap ?: continue
                    repaired.add(bubble)
                    try {
                        if (bubble.maskContour == null) patch.draw(canvas, page) else {
                            val geometry = PageBubbleGeometry(bubble, translation.width, translation.height, page, resolveBubbleShrinkPercent(bubble))
                            canvas.withClip(geometry.displayPath) { patch.draw(this, page) }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
            val page = RectF(0f, 0f, output.width.toFloat(), output.height.toFloat())
            val layouts = BubbleTextLayoutCache()
            val avoidance = BubbleTextAvoidance(layouts, layoutMode, textPaint, Layout.Alignment.ALIGN_CENTER)
            val geometries = translation.bubbles.mapIndexed { index, bubble ->
                PageBubbleGeometry(bubble, translation.width, translation.height, page,
                    resolveBubbleShrinkPercent(bubble)).also {
                    if (bubble !in originals) avoidance.add(index, it.textRect, bubble.text.trim(), textFill(bubble),
                        BubbleTextPlacement.spillsAcrossPage(bubble.rect, translation.height))
                }
            }
            avoidance.resolve()
            for ((index, bubble) in translation.bubbles.withIndex()) {
                val text = bubble.text.trim()
                if (text.isBlank() || bubble in originals) continue
                val opacityAlpha = resolveBubbleOpacityAlpha(bubble)
                val typeset = bubble in repaired
                val useAutoAdaptColor = bubble !in inkColors && if (bubble.source.isFreeBubble) {
                    bubbleRenderSettings.autoAdaptFreeBubbleColor
                } else {
                    bubbleRenderSettings.autoAdaptBubbleColor
                }
                val bubbleFillColor = if (useAutoAdaptColor) {
                    val sampleLeft = bubble.rect.left * scaleX
                    val sampleTop = bubble.rect.top * scaleY
                    val sampleRight = bubble.rect.right * scaleX
                    val sampleBottom = bubble.rect.bottom * scaleY
                    BubbleColorSampler.sampleBackgroundColor(
                        samplingBitmap, sampleLeft, sampleTop, sampleRight, sampleBottom,
                        outside = bubble.source == BubbleSource.TEXT_DETECTOR,
                        contour = bubble.maskContour?.let { points -> FloatArray(points.size) { i ->
                            points[i] * if (i % 2 == 0) output.width else output.height
                        } }
                    ) ?: Color.WHITE
                } else {
                    Color.WHITE
                }
                fillPaint.color = bubbleFillColor
                textPaint.color = inkColors[bubble]?.fill ?: if (useAutoAdaptColor) {
                    BubbleTextColorResolver.resolveContrastingTextColor(
                        backgroundColor = bubbleFillColor,
                        darkTextColor = DEFAULT_TEXT_COLOR
                    )
                } else {
                    DEFAULT_TEXT_COLOR
                }
                fillPaint.alpha = opacityAlpha
                val geometry = geometries[index]
                val bubblePath = geometry.displayPath
                val patch = if (!typeset && bubble.source.isFreeBubble && useAutoAdaptColor && opacityAlpha > 0) {
                    val region = RectF(
                        bubble.rect.left * scaleX / output.width, bubble.rect.top * scaleY / output.height,
                        bubble.rect.right * scaleX / output.width, bubble.rect.bottom * scaleY / output.height
                    )
                    FreeTextInpaint.create(appContext, samplingBitmap, null, region)
                        ?: FreeTextInpaint.preview(samplingBitmap, null, region)
                } else null
                try {
                    patch?.let {
                        canvas.withClip(bubblePath) {
                            it.draw(this, RectF(0f, 0f, output.width.toFloat(), output.height.toFloat()), opacityAlpha)
                        }
                    }
                    drawBubble(
                        canvas = canvas,
                        text = text,
                        geometry = geometry,
                        textFillPercent = textFill(bubble),
                        textRect = avoidance.rect(index, geometry.textRect),
                        layouts = layouts,
                        layoutMode = layoutMode,
                        clipTextToPath = typeset || bubble in inkColors,
                        outline = inkColors[bubble]?.outline ?: Color.TRANSPARENT,
                        fillBackground = !typeset && !(bubble.source.isFreeBubble && useAutoAdaptColor),
                        startFromTop = BubbleTextPlacement.spillsAcrossPage(bubble.rect, translation.height),
                        freeTextPatch = patch,
                        backingAlpha = if (!typeset && bubble.source.isFreeBubble && useAutoAdaptColor) opacityAlpha else 0
                    )
                } finally {
                    patch?.bitmap?.recycle()
                    patch?.samplingBitmap?.recycle()
                }
            }
        } finally {
            if (samplingBitmap !== source && !samplingBitmap.isRecycled) {
                samplingBitmap.recycle()
            }
        }
        return output
    }

    private fun ensureMutableArgbBitmap(source: Bitmap): Bitmap {
        return if (source.config == Bitmap.Config.ARGB_8888 && source.isMutable) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
                ?: throw OutOfMemoryError("Failed to allocate mutable ARGB_8888 bitmap copy")
        }
    }

    private fun resolveBubbleShrinkPercent(bubble: BubbleTranslation): Int {
        return if (bubble.source.usesFreeBubbleShrink) {
            -bubbleRenderSettings.freeBubbleSizeAdjustPercent
        } else if (bubble.source == BubbleSource.MANUAL) {
            0
        } else {
            bubbleRenderSettings.shrinkPercent
        }
    }

    private fun resolveBubbleOpacityAlpha(bubble: BubbleTranslation): Int {
        val opacityPercent = if (bubble.source.isFreeBubble) {
            bubbleRenderSettings.freeBubbleOpacityPercent
        } else {
            bubbleRenderSettings.opacityPercent
        }
        return ((opacityPercent.coerceIn(0, 100) / 100f) * 255f).toInt()
    }

    private fun textFill(bubble: BubbleTranslation) = if (bubble.source == BubbleSource.TEXT_DETECTOR)
        bubbleRenderSettings.freeBubbleTextFillPercent else bubbleRenderSettings.textFillPercent

    private fun drawBubble(
        canvas: Canvas,
        text: String,
        geometry: PageBubbleGeometry,
        textRect: RectF,
        layouts: BubbleTextLayoutCache,
        textFillPercent: Int,
        layoutMode: BubbleLayoutMode,
        clipTextToPath: Boolean,
        outline: Int,
        fillBackground: Boolean,
        startFromTop: Boolean,
        freeTextPatch: FreeTextInpaint.Patch?,
        backingAlpha: Int
    ) {
        val path = geometry.displayPath
        path.computeBounds(bubbleBounds, true)
        if (bubbleBounds.width() <= 0f || bubbleBounds.height() <= 0f) return
        if (textRect.width() <= 0f || textRect.height() <= 0f) return
        if (fillBackground) canvas.drawPath(path, fillPaint)
        val checkpoint = canvas.save()
        try {
            if (clipTextToPath) canvas.clipPath(path)
            geometry.drawInLayoutCoordinates(canvas) {
                drawTextInRect(this, layouts, text, textRect, textFillPercent, layoutMode, startFromTop,
                    freeTextPatch, backingAlpha, geometry.layoutPage, outline)
            }
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    private fun drawTextInRect(
        canvas: Canvas,
        layouts: BubbleTextLayoutCache,
        rawText: String,
        rect: RectF,
        textFillPercent: Int,
        layoutMode: BubbleLayoutMode,
        startFromTop: Boolean,
        freeTextPatch: FreeTextInpaint.Patch?,
        backingAlpha: Int,
        pageBounds: RectF,
        outline: Int
    ) {
        val prepared = layouts.prepare(layoutMode, rawText, rect.width().toInt().coerceAtLeast(1),
            rect.height().toInt().coerceAtLeast(1), textFillPercent, textPaint, Layout.Alignment.ALIGN_CENTER)
        if (prepared is BubbleTextLayoutPreparer.Vertical) {
            canvas.withClip(rect) {
                val draw = { VerticalTextRenderer.draw(this, rect, prepared.paint, prepared.layout, startFromTop) }
                FreeTextBackground.draw(freeTextPatch, pageBounds, 0f, 0f, prepared.paint, backingAlpha) {
                    drawTypesetOutline(prepared.paint, outline, draw)
                }
            }
        } else if (prepared is BubbleTextLayoutPreparer.Horizontal) {
            val layout = prepared.layout
            val left = BubbleTextPlacement.horizontalTextLeft(rect, layout.width)
            val top = BubbleTextPlacement.horizontalTextTop(rect, layout.height, startFromTop)
            canvas.withClip(rect) {
                withTranslation(left, top) {
                    val draw = { layout.draw(this) }
                    FreeTextBackground.draw(freeTextPatch, pageBounds, left, top, prepared.paint, backingAlpha) {
                        drawTypesetOutline(prepared.paint, outline, draw)
                    }
                }
            }
        }
    }
}
