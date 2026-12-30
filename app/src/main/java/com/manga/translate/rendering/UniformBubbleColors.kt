package com.manga.translate.rendering

import kotlin.math.abs

internal data class UniformBubbleColors(val paper: Int, val ink: Int)

/** Conservative fast path for flat fills. An ambiguous pixel sends the whole region to smart repair. */
internal fun uniformBubbleColors(pixels: IntArray, interior: ByteArray, width: Int): UniformBubbleColors? {
    fun channel(rgb: Int, shift: Int) = (rgb ushr shift) and 255
    fun close(a: Int, b: Int) = abs(channel(a, 16) - channel(b, 16)) <= 3 &&
        abs(channel(a, 8) - channel(b, 8)) <= 3 && abs(channel(a, 0) - channel(b, 0)) <= 3
    fun luminance(rgb: Int) = (channel(rgb, 16) * 3 + channel(rgb, 8) * 6 + channel(rgb, 0)) / 10
    fun inside(i: Int) = interior[i].toInt() != 0
    var paper = 0
    var ink = 0
    var area = 0
    var strokes = 0
    var solid = 0
    var rim = 0
    for (i in pixels.indices) {
        if (!inside(i)) continue
        val pixel = pixels[i]
        if (pixel ushr 24 != 255) return null
        area++
        // First interior pixel is on the rim. All other rim samples must agree.
        if (paper == 0) paper = pixel
        val edge = i < width || i >= pixels.size - width || i % width == 0 || i % width == width - 1 ||
            !inside(i - 1) || !inside(i + 1) || !inside(i - width) || !inside(i + width)
        if (edge) rim++
        if (close(pixel, paper)) continue
        if (edge) return null
        if (ink == 0) {
            ink = pixel
            if (abs(luminance(ink) - luminance(paper)) < 145) return null
        }
        if (!close(pixel, ink)) return null
        strokes++
        if (close(pixels[i - 1], ink) && close(pixels[i + 1], ink) &&
            close(pixels[i - width], ink) && close(pixels[i + width], ink)) solid++
    }
    // Reject sparse noise, fine screen dots and large illustration silhouettes.
    if (rim < 24 || strokes < 24 || strokes * 5 > area || solid * 5 < strokes) return null
    return UniformBubbleColors(paper, ink)
}
