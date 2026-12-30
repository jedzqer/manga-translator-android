package com.manga.translate.floating

import android.graphics.Bitmap
import com.manga.translate.model.BubbleTranslation
import kotlin.math.abs

/** Text only. Bound individual responses as well as the number of screens. */
internal class FloatingHistory {
    data class Entry(val timestamp: Long, val text: String)
    private val entries = ArrayDeque<Entry>()

    fun record(bubbles: List<BubbleTranslation>, now: Long = System.currentTimeMillis()) {
        val text = buildString {
            for (bubble in bubbles) {
                if (bubble.translatedText.isBlank()) continue
                if (isNotEmpty()) append("\n\n")
                if (bubble.originalText.isNotBlank()) appendLine(bubble.originalText.take(2048))
                append(bubble.translatedText.take(4096))
                if (length >= 8192) break
            }
        }
        if (text.isEmpty()) return
        entries.addFirst(Entry(now, text))
        if (entries.size > 20) entries.removeLast()
    }

    fun recent() = entries.toList()
    fun clear() = entries.clear()
}

internal data class FloatingRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun sample(frame: Bitmap): IntArray {
        val w = frame.width
        val h = frame.height
        return IntArray(48 * 64) { index ->
            val x = (left + (index % 48 + 0.5f) * (100 - left - right) / 48) * w / 100
            val y = (top + (index / 48 + 0.5f) * (100 - top - bottom) / 64) * h / 100
            frame.getPixel(x.toInt().coerceIn(0, w - 1), y.toInt().coerceIn(0, h - 1))
        }
    }
}

internal fun IntArray.matchesScreen(other: IntArray, percent: Int = 3): Boolean {
    if (size != other.size || isEmpty()) return false
    var changed = 0
    for (i in indices) {
        val a = this[i]
        val b = other[i]
        val delta = abs((a shr 16 and 255) - (b shr 16 and 255)) +
            abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
        if (delta >= 96 && ++changed * 100 > size * percent) return false
    }
    return true
}

/** A changed page must settle for three observations. Count failed attempts too. */
internal class SettledPageGate(private var submitted: IntArray? = null) {
    private var candidate: IntArray? = null
    private var observations = 0
    private var lastAttempt: Long? = null

    fun resetCandidate() {
        candidate = null
        observations = 0
    }

    fun changed(frame: IntArray) = submitted?.matchesScreen(frame, 8) != true

    fun ready(frame: IntArray, now: Long): Boolean {
        if (!changed(frame)) {
            resetCandidate()
            return false
        }
        if (candidate?.matchesScreen(frame) != true) {
            candidate = frame
            observations = 0
        }
        if (++observations < 3 || lastAttempt?.let { now - it < 6000 } == true) return false
        submitted = frame
        lastAttempt = now
        resetCandidate()
        return true
    }
}

/** A raw screen includes our overlay. Only trust it between verified clean samples, for a bounded time. */
internal class OverlaySampleCache {
    private var baseline: IntArray? = null
    private var expires = 0L

    fun verify(before: IntArray, raw: IntArray?, after: IntArray, now: Long) {
        baseline = raw?.takeIf { before.matchesScreen(after) }
        expires = now + 15_000L
    }

    fun canSkip(raw: IntArray?, now: Long): Boolean =
        raw != null && now < expires && baseline?.matchesScreen(raw) == true

    fun needsRawFrame(now: Long) = baseline != null && now < expires
    fun clear() { baseline = null }
}
