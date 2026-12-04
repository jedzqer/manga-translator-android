package com.manga.translate.rendering

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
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

/** Vote using changed stroke pixels, excluding transparent areas and near-background edges. */
internal fun typesetInk(source: Bitmap, repaired: Bitmap): TypesetInk {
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
            val bin = (r shr 5) * 64 + (g shr 5) * 8 + (b shr 5)
            sampled[bin]++
            reds[bin] += r
            greens[bin] += g
            blues[bin] += b
            if (maxOf(abs(r - Color.red(bg)), abs(g - Color.green(bg)), abs(b - Color.blue(bg))) < 40) continue
            counts[bin]++
            if (counts[bin] > counts[winner]) winner = bin
        }
    }
    val count = counts[winner]
    if (count == 0) return TypesetInk(if (covered > 0 && brightness < covered * 128000L) Color.WHITE else Color.BLACK)
    fun inkColor(i: Int) = Color.rgb(reds[i] / sampled[i], greens[i] / sampled[i], blues[i] / sampled[i])
    val fill = inkColor(winner)
    // The inner color can match the restored background, so also consider the original
    // colors throughout the text mask. Only an enclosing contour establishes a pair.
    val candidates = sampled.indices.filter {
        sampled[it] >= maxOf(2, count / 32) && colorDistance(fill, inkColor(it)) >= 96
    }
    val candidatesByFrequency = listOfNotNull(
        candidates.maxByOrNull { counts[it] }, candidates.maxByOrNull { sampled[it] }
    ).distinct()
    for (candidate in candidatesByFrequency) {
        val other = inkColor(candidate)
        val enclosed = enclosedInk(source, repaired, fill, other)
        if (enclosed != null) return enclosed
    }

    // A stroke close to the ground color may disappear from the changed-pixel vote.
    // Supply a legible edge when the sampled fill blends into part of the repaired area.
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

/** Flood from outside each possible outline. Compare the amount of the opposite ink it encloses. */
private fun enclosedInk(source: Bitmap, repaired: Bitmap, first: Int, second: Int): TypesetInk? {
    val stride = source.width + 2
    val labels = ByteArray(stride * (source.height + 2))
    val row = IntArray(source.width)
    val mask = IntArray(source.width)
    for (y in 0 until source.height) {
        source.getPixels(row, 0, row.size, 0, y, row.size, 1)
        repaired.getPixels(mask, 0, mask.size, 0, y, mask.size, 1)
        for (x in row.indices) {
            if (Color.alpha(mask[x]) == 0) continue
            labels[(y + 1) * stride + x + 1] = when {
                colorDistance(row[x], first) <= 42 -> 1
                colorDistance(row[x], second) <= 42 -> 2
                else -> 0
            }
        }
    }
    val queue = IntArray(labels.size)
    val visited = ByteArray(labels.size)
    fun inside(wall: Byte): Int {
        val core = (3 - wall).toByte()
        var enclosed = labels.count { it == core }
        var head = 0
        var tail = 0
        fun visit(i: Int) {
            if (labels[i] == wall || visited[i] == wall) return
            visited[i] = wall
            if (labels[i] == core) enclosed--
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
        return enclosed
    }
    val firstInside = inside(2)
    val secondInside = inside(1)
    fun supported(score: Int, reverse: Int, label: Byte) =
        score >= maxOf(8, reverse * 2, labels.count { it == label } / 8)
    return when {
        supported(firstInside, secondInside, 1) -> TypesetInk(first, second)
        supported(secondInside, firstInside, 2) -> TypesetInk(second, first)
        else -> null
    }
}
