package com.manga.translate.rendering

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import kotlin.math.abs

internal data class TypesetInk(val fill: Int, val outline: Int = Color.TRANSPARENT)

/** Draw both passes with the same shaped glyphs and restore the cached layout paint. */
internal inline fun drawTypesetOutline(paint: TextPaint, outline: Int, draw: () -> Unit) {
    if (outline != Color.TRANSPARENT) {
        val original = TextPaint(paint)
        try {
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = (paint.textSize * 0.09f).coerceAtLeast(1f)
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = outline
            draw()
        } finally {
            paint.set(original)
        }
    }
    draw()
}

private const val OTHER: Byte = 0
private const val PAPER: Byte = 1
private const val BLACK: Byte = 2
private const val BLACK_EDGE: Byte = 3
private const val NEUTRAL_GRAY: Byte = 4
private const val BLACK_LEVEL = 96
private const val PAPER_LEVEL = 240

/** A neutral transition touching both black ink and white paper can be a rasterized glyph edge. */
private fun classifyPaperAndBlack(source: Bitmap, interior: ByteArray): ByteArray {
    val width = source.width
    val height = source.height
    val row = IntArray(width)
    val kind = ByteArray(interior.size)
    for (y in 0 until height) {
        source.getPixels(row, 0, width, 0, y, width, 1)
        for (x in row.indices) {
            val i = y * width + x
            if (interior[i].toInt() == 0) continue
            val color = row[x]
            val light = maxOf(Color.red(color), Color.green(color), Color.blue(color))
            val dark = minOf(Color.red(color), Color.green(color), Color.blue(color))
            kind[i] = when {
                dark >= PAPER_LEVEL -> PAPER
                light - dark > 10 -> OTHER
                // Scanned black ink is often charcoal (60–90), with compression noise.
                light <= BLACK_LEVEL -> BLACK
                else -> NEUTRAL_GRAY
            }
        }
    }
    for (i in kind.indices) {
        if (kind[i] != NEUTRAL_GRAY) continue
        val x = i % width
        val y = i / width
        var touchesBlack = false
        var touchesPaper = false
        for (ny in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
            for (nx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                when (kind[ny * width + nx]) {
                    BLACK -> touchesBlack = true
                    PAPER -> touchesPaper = true
                }
            }
        }
        if (touchesBlack && touchesPaper) kind[i] = BLACK_EDGE
    }
    return kind
}

/** Conservative pre-model check, restricted to the detector's shrunken bubble contour. */
internal fun plainWhiteBubbleOverlay(
    source: Bitmap, polygon: List<Float>, bounds: RectF, allowFastFill: Boolean = false
): TypesetOverlays.Patch? {
    if (polygon.size < 6) return null
    val mask = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val interior = try {
        val path = Path().apply {
            moveTo(polygon[0], polygon[1])
            for (i in 2 until polygon.size step 2) lineTo(polygon[i], polygon[i + 1])
            close()
        }
        Canvas(mask).drawPath(path, Paint().apply { color = Color.WHITE })
        val pixels = IntArray(source.width * source.height)
        mask.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        ByteArray(pixels.size) { if (pixels[it] != Color.TRANSPARENT) 1 else 0 }
    } finally {
        mask.recycle()
    }
    if (isPlainBlackOnWhite(source, interior)) return TypesetOverlays.Patch(null, bounds, null)
    if (!allowFastFill) return null
    val pixels = IntArray(interior.size)
    source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
    val colors = uniformBubbleColors(pixels, interior, source.width) ?: return null
    for (i in pixels.indices) pixels[i] = if (interior[i].toInt() == 0) Color.TRANSPARENT else colors.paper
    return TypesetOverlays.Patch(Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888),
        bounds, TypesetInk(colors.ink))
}

internal fun isPlainBlackOnWhite(source: Bitmap, interior: ByteArray): Boolean {
    val width = source.width
    val kind = classifyPaperAndBlack(source, interior)
    var area = 0
    var paper = 0
    var black = 0
    var gray = 0
    var rim = 0
    var whiteRim = 0
    val visited = BooleanArray(kind.size)
    val queue = IntArray(kind.size)
    var head = 0
    var tail = 0
    fun visit(i: Int) {
        if (visited[i] || interior[i].toInt() == 0 || kind[i] == BLACK) return
        visited[i] = true
        queue[tail++] = i
    }
    for (i in kind.indices) {
        if (interior[i].toInt() == 0) continue
        area++
        when (kind[i]) {
            PAPER -> paper++
            BLACK -> black++
            NEUTRAL_GRAY -> gray++
            OTHER -> return false
        }
        val x = i % width
        val boundary = x == 0 || x == width - 1 || i < width || i >= kind.size - width ||
            interior[i - 1].toInt() == 0 || interior[i + 1].toInt() == 0 ||
            interior[i - width].toInt() == 0 || interior[i + width].toInt() == 0
        if (boundary) {
            rim++
            if (kind[i] == PAPER) whiteRim++
            visit(i)
        }
    }
    // Allow sparse scanning noise, while broad gray areas and nonwhite rims need the model.
    if (black < 8 || paper < area * 0.75 || gray * 400 > area || whiteRim < rim * 0.985) return false
    while (head < tail) {
        val i = queue[head++]
        val x = i % width
        if (x > 0) visit(i - 1)
        if (x + 1 < width) visit(i + 1)
        if (i >= width) visit(i - width)
        if (i + width < kind.size) visit(i + width)
    }
    // White-filled, black-outlined letters enclose substantial paper-colored cores.
    // Ordinary counters can remain, but ambiguous large cores go through style extraction.
    var enclosed = 0
    for (i in kind.indices) {
        if (kind[i] == PAPER && !visited[i]) enclosed++
    }
    return enclosed * 4 <= black
}

/** Count missed pixels in connected black glyphs with substantial, spatially distributed
 * model support. Detached marks and dark areas extending well beyond the prediction still
 * count against a white background. This mask correction is only used to assess the paper. */
private fun missedBlackInk(kind: ByteArray, strokes: ByteArray, width: Int): Int {
    val visited = BooleanArray(kind.size)
    val queue = IntArray(kind.size)
    var missed = 0
    for (seed in kind.indices) {
        if (visited[seed] || kind[seed] != BLACK || strokes[seed].toInt() == 0) continue
        var head = 0
        var tail = 0
        var predicted = 0
        val bounds = Rect(seed % width, seed / width, seed % width + 1, seed / width + 1)
        val detected = Rect(bounds)
        fun visit(i: Int) {
            if (visited[i] || (kind[i] != BLACK && kind[i] != BLACK_EDGE)) return
            visited[i] = true
            queue[tail++] = i
        }
        visit(seed)
        while (head < tail) {
            val i = queue[head++]
            val x = i % width
            val y = i / width
            bounds.union(x, y, x + 1, y + 1)
            if (strokes[i].toInt() != 0) {
                predicted++
                detected.union(x, y, x + 1, y + 1)
            }
            if (x > 0) visit(i - 1)
            if (x + 1 < width) visit(i + 1)
            if (i >= width) visit(i - width)
            if (i + width < kind.size) visit(i + width)
        }
        if (predicted * 8 < tail) continue
        detected.inset(-maxOf(2, detected.width() / 5), -maxOf(2, detected.height() / 5))
        if (detected.contains(bounds)) missed += tail - predicted
    }
    return missed
}

/** A null result requests background repair. White paper only needs the original ink style. */
internal fun whiteBubbleOverlay(
    source: Bitmap, interior: ByteArray, strokes: ByteArray, bounds: RectF
): TypesetOverlays.Patch? {
    val kind = classifyPaperAndBlack(source, interior)
    var background = 0
    var possibleMisses = 0
    var white = 0
    var inkPixels = 0
    var hasBlack = false
    var hasOtherInk = false
    for (i in kind.indices) {
        if (interior[i].toInt() == 0) continue
        if (strokes[i].toInt() != 0) {
            inkPixels++
            if (kind[i] == BLACK) hasBlack = true
            if (kind[i] == OTHER || kind[i] == NEUTRAL_GRAY) hasOtherInk = true
        } else {
            background++
            if (kind[i] == PAPER) white++
            if (kind[i] == BLACK || kind[i] == BLACK_EDGE) possibleMisses++
        }
    }
    if (inkPixels == 0 || white == 0) return null
    if (white < background * 0.985) {
        // Require visible paper and rule out colored or textured backgrounds before tracing glyphs.
        if (!hasBlack || white * 20 < background + inkPixels || white < (background - possibleMisses) * 0.985) return null
        background -= missedBlackInk(kind, strokes, source.width)
        if (white < background * 0.985) return null
    }
    if (hasBlack && !hasOtherInk) return TypesetOverlays.Patch(null, bounds, null)

    val row = IntArray(source.width)
    val reference = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val ink = try {
        for (y in 0 until source.height) {
            for (x in row.indices) {
                val index = y * row.size + x
                val sample = strokes[index].toInt() != 0 && interior[index].toInt() != 0 &&
                    !(hasBlack && kind[index] == BLACK_EDGE)
                row[x] = if (sample) Color.WHITE else Color.TRANSPARENT
            }
            reference.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        typesetInk(source, reference, addContrastOutline = false)
    } finally {
        reference.recycle()
    }
    val brightest = maxOf(Color.red(ink.fill), Color.green(ink.fill), Color.blue(ink.fill))
    val darkest = minOf(Color.red(ink.fill), Color.green(ink.fill), Color.blue(ink.fill))
    val plainBlack = brightest <= BLACK_LEVEL && brightest - darkest <= 10 && ink.outline == Color.TRANSPARENT
    return TypesetOverlays.Patch(null, bounds, ink.takeUnless { plainBlack })
}

/** Vote using changed stroke pixels, excluding transparent areas and near-background edges. */
internal fun typesetInk(source: Bitmap, repaired: Bitmap, addContrastOutline: Boolean = true): TypesetInk {
    val minDifference = if (addContrastOutline) 40 else 12
    val counts = IntArray(512)
    val sampled = IntArray(512)
    val reds = IntArray(512)
    val greens = IntArray(512)
    val blues = IntArray(512)
    val original = IntArray(source.width)
    val patch = IntArray(source.width)
    val backgrounds = IntArray(512)
    var winner = 0
    var brightness = 0L
    var covered = 0
    for (y in 0 until source.height) {
        source.getPixels(original, 0, source.width, 0, y, source.width, 1)
        repaired.getPixels(patch, 0, source.width, 0, y, source.width, 1)
        for (x in original.indices) {
            val bg = patch[x]
            if (Color.alpha(bg) == 0) continue
            backgrounds[(Color.red(bg) shr 5) * 64 + (Color.green(bg) shr 5) * 8 + (Color.blue(bg) shr 5)]++
            brightness += 299 * Color.red(bg) + 587 * Color.green(bg) + 114 * Color.blue(bg)
            covered++
            val r = Color.red(original[x])
            val g = Color.green(original[x])
            val b = Color.blue(original[x])
            val changed = colorDistance(original[x], bg) >= minDifference
            if (!addContrastOutline && !changed) continue
            val bin = (r shr 5) * 64 + (g shr 5) * 8 + (b shr 5)
            sampled[bin]++
            reds[bin] += r
            greens[bin] += g
            blues[bin] += b
            if (!changed) continue
            counts[bin]++
            if (counts[bin] > counts[winner]) winner = bin
        }
    }
    val count = counts[winner]
    if (count == 0) return TypesetInk(if (covered > 0 && brightness < covered * 128000L) Color.WHITE else Color.BLACK)
    fun inkColor(i: Int) = Color.rgb(reds[i] / sampled[i], greens[i] / sampled[i], blues[i] / sampled[i])
    val fill = inkColor(winner)
    // The inner color can match the restored background, so also consider the original
    // colors throughout the text mask. A pair must surround the fill across the text.
    val candidates = sampled.indices.filter {
        sampled[it] >= maxOf(2, count / 32) && colorDistance(fill, inkColor(it)) >= 96
    }
    val candidatesByFrequency = listOfNotNull(
        candidates.maxByOrNull { counts[it] }, candidates.maxByOrNull { sampled[it] }
    ).distinct()
    for (candidate in candidatesByFrequency) {
        val other = inkColor(candidate)
        val outlined = outlinedInk(source, repaired, fill, other, if (addContrastOutline) 0 else minDifference)
        if (outlined != null) return outlined
    }

    // A stroke close to the ground color may disappear from the changed-pixel vote.
    // Supply a legible edge when the sampled fill blends into part of the repaired area.
    if (!addContrastOutline) return TypesetInk(fill)
    val lowContrast = backgrounds.indices.sumOf { i ->
        val background = Color.rgb((i / 64) * 32 + 16, (i / 8 % 8) * 32 + 16, (i % 8) * 32 + 16)
        if (backgrounds[i] > 0 && ColorUtils.calculateContrast(fill, background) < 3.0) backgrounds[i] else 0
    }
    val outline = if (lowContrast * 8 < covered) Color.TRANSPARENT
        else if (ColorUtils.calculateLuminance(fill) > 0.18) Color.BLACK else Color.WHITE
    return TypesetInk(fill, outline)
}

private fun colorDistance(a: Int, b: Int): Int = maxOf(
    abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)),
    abs(Color.blue(a) - Color.blue(b))
)

/** An outline must surround most of its fill and extend across the same text. */
private fun outlinedInk(source: Bitmap, repaired: Bitmap, first: Int, second: Int, minDifference: Int): TypesetInk? {
    val stride = source.width + 2
    val labels = ByteArray(stride * (source.height + 2))
    val row = IntArray(source.width)
    val mask = IntArray(source.width)
    for (y in 0 until source.height) {
        source.getPixels(row, 0, row.size, 0, y, row.size, 1)
        repaired.getPixels(mask, 0, mask.size, 0, y, mask.size, 1)
        for (x in row.indices) {
            if (Color.alpha(mask[x]) == 0 || colorDistance(row[x], mask[x]) < minDifference) continue
            labels[(y + 1) * stride + x + 1] = when {
                colorDistance(row[x], first) <= 42 -> 1
                colorDistance(row[x], second) <= 42 -> 2
                else -> 0
            }
        }
    }
    val queue = IntArray(labels.size)
    val visited = ByteArray(labels.size)
    fun surroundsFill(wall: Byte): Boolean {
        val core = (3 - wall).toByte()
        var head = 0
        var tail = 0
        fun visit(i: Int) {
            if (labels[i] == wall || visited[i] == wall) return
            visited[i] = wall
            queue[tail++] = i
        }
        visit(0)
        while (head < tail) {
            val i = queue[head++]
            if (i % stride != 0) visit(i - 1)
            if (i % stride != stride - 1) visit(i + 1)
            if (i >= stride) visit(i - stride)
            if (i + stride < labels.size) visit(i + stride)
        }
        var total = 0
        var enclosed = 0
        val fillBounds = Rect()
        val outlineBounds = Rect()
        for (i in labels.indices) {
            val x = i % stride
            val y = i / stride
            if (labels[i] == wall) outlineBounds.union(x, y, x + 1, y + 1)
            if (labels[i] != core) continue
            total++
            if (visited[i] == wall) continue
            enclosed++
            fillBounds.union(x, y, x + 1, y + 1)
        }
        // A few closed counters or antialiased flecks cannot establish the style of all glyphs.
        // Require three quarters of the candidate fill to be enclosed, with substantial extent
        // along both axes. This still accepts an outline thicker than the fill itself.
        return enclosed >= 8 && enclosed * 4 >= total * 3 &&
            fillBounds.width() * 3 >= outlineBounds.width() &&
            fillBounds.height() * 3 >= outlineBounds.height()
    }
    return when {
        surroundsFill(2) -> TypesetInk(first, second)
        surroundsFill(1) -> TypesetInk(second, first)
        else -> null
    }
}
