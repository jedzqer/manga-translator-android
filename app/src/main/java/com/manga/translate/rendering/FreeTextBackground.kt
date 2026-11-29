package com.manga.translate.rendering

import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint

/** Keep the backing attached to the shaped glyphs, including in vertical layouts. */
internal object FreeTextBackground {
    private val lightBacking = PorterDuffColorFilter(Color.rgb(160, 160, 160), PorterDuff.Mode.LIGHTEN)
    private val darkBacking = PorterDuffColorFilter(Color.rgb(95, 95, 95), PorterDuff.Mode.DARKEN)

    fun draw(patch: FreeTextInpaint.Patch?, page: RectF, dx: Float, dy: Float,
        paint: TextPaint, opacity: Int, drawText: () -> Unit) {
        if (opacity == 0) {
            drawText()
            return
        }
        val original = TextPaint(paint)
        try {
            val lightText = paint.color == Color.WHITE
            if (patch != null) {
                val samples = patch.samplingBitmap
                val region = patch.normalizedBounds
                val bounds = RectF(page.left + region.left * page.width() - dx,
                    page.top + region.top * page.height() - dy,
                    page.left + region.right * page.width() - dx,
                    page.top + region.bottom * page.height() - dy)
                paint.shader = BitmapShader(samples, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply {
                        setRectToRect(RectF(0f, 0f, samples.width.toFloat(), samples.height.toFloat()),
                            bounds, Matrix.ScaleToFit.FILL)
                    })
                }
                // Preserve local colors that already give the ink enough contrast.
                paint.colorFilter = if (lightText) darkBacking else lightBacking
                paint.isFilterBitmap = true
            } else {
                paint.color = if (lightText) Color.DKGRAY else Color.LTGRAY
            }
            paint.alpha = opacity
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeJoin = Paint.Join.ROUND
            val originalInkMayRemain = patch?.bitmap == null
            val width = if (originalInkMayRemain) 0.25f else 0.16f
            paint.strokeWidth = (paint.textSize * width).coerceAtLeast(2f)
            if (originalInkMayRemain) {
                val edgeColor = if (lightText) Color.DKGRAY else Color.LTGRAY
                paint.setShadowLayer((paint.textSize * 0.075f).coerceIn(1f, 5f), 0f, 0f,
                    (edgeColor and 0x00ffffff) or ((opacity * 2 / 3) shl 24))
            }
            drawText()
        } finally {
            paint.set(original)
        }
        drawText()
    }
}
