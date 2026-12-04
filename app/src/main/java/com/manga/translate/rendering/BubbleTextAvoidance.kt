package com.manga.translate.rendering

import android.graphics.RectF
import android.text.Layout
import android.text.TextPaint
import com.manga.translate.model.BubbleLayoutMode
import kotlin.math.abs

/** A page-local plan. Only intersecting text areas require measuring lines or columns. */
internal class BubbleTextAvoidance(
    private val cache: BubbleTextLayoutCache,
    private val mode: BubbleLayoutMode,
    private val paint: TextPaint,
    private val alignment: Layout.Alignment
) {
    private class Entry(val area: RectF, val text: String, val fill: Int, val pinned: Boolean) {
        var available = RectF(area)
        var placement: Placement? = null
    }

    private class Placement(val rect: RectF, val ink: List<RectF>, val size: Float)
    private val entries = mutableMapOf<Int, Entry>()

    fun add(index: Int, area: RectF, text: String, fill: Int, pinned: Boolean = false) {
        if (!area.isEmpty && text.isNotBlank()) entries[index] = Entry(area, text, fill, pinned)
    }

    fun rect(index: Int, original: RectF): RectF = entries[index]?.placement?.rect ?: original

    fun resolve() {
        val sorted = entries.values.sortedBy { it.area.left }
        for ((i, a) in sorted.withIndex()) {
            for (j in i + 1 until sorted.size) {
                val b = sorted[j]
                if (b.area.left >= a.area.right) break
                if (!RectF.intersects(a.available, b.available) || a.pinned && b.pinned) continue
                val first = a.placement ?: measure(a, a.area).also { a.placement = it }
                val second = b.placement ?: measure(b, b.area).also { b.placement = it }
                if (!collides(first, second)) continue
                separate(a, first, b, second)
            }
        }
    }

    private fun collides(a: Placement, b: Placement): Boolean =
        a.ink.any { line -> b.ink.any { RectF.intersects(line, it) } }

    // A later pair must not undo a successful placement or push text into a third neighbour.
    private fun introducesCollision(entry: Entry, other: Entry, old: Placement, next: Placement): Boolean {
        if (old === next) return false
        return entries.values.any { neighbour ->
            if (neighbour === entry || neighbour === other ||
                !RectF.intersects(entry.available, neighbour.available)) return@any false
            val placed = neighbour.placement ?: measure(neighbour, neighbour.area).also { neighbour.placement = it }
            collides(next, placed) && !collides(old, placed)
        }
    }

    private class Option(val entry: Entry, val space: RectF, val placement: Placement)

    private fun separate(a: Entry, first: Placement, b: Entry, second: Placement) {
        val (x, y) = choosePlacement(a, first, b, second, allowReflow = false)
            ?: choosePlacement(a, first, b, second, allowReflow = true) ?: return
        for (option in listOf(x, y)) {
            option.entry.available = option.space
            option.entry.placement = option.placement
        }
    }

    private fun choosePlacement(
        a: Entry, first: Placement, b: Entry, second: Placement, allowReflow: Boolean
    ): Pair<Option, Option>? {
        var best: Pair<Option, Option>? = null
        var bestScale = 0f
        var bestMovement = Float.MAX_VALUE
        for (horizontal in listOf(true, false)) {
            fun start(r: RectF) = if (horizontal) r.left else r.top
            fun end(r: RectF) = if (horizontal) r.right else r.bottom
            val aFirst = start(a.available) + end(a.available) <= start(b.available) + end(b.available)
            val (before, after) = if (aFirst) a to b else b to a
            val (p, q) = if (aFirst) first to second else second to first
            val low = q.ink.minOf { start(it) }
            val high = p.ink.maxOf { end(it) }
            val gap = minOf(p.size, q.size) * 0.08f
            // Unequal margins may allow both texts to move, but not by equal amounts.
            val beforeSlack = if (before.pinned) 0f else p.ink.minOf { start(it) } - start(before.available)
            val afterSlack = if (after.pinned) 0f else end(after.available) - q.ink.maxOf { end(it) }
            val minBoundary = high - beforeSlack + gap / 2
            val maxBoundary = low + afterSlack - gap / 2
            val middle = (low + high) / 2
            val balanced = if (minBoundary <= maxBoundary) middle.coerceIn(minBoundary, maxBoundary) else middle
            for (boundary in listOf(low - gap / 2, high + gap / 2, balanced)) {
                val left = RectF(before.available)
                val right = RectF(after.available)
                if (horizontal) {
                    left.right = minOf(left.right, boundary - gap / 2)
                    right.left = maxOf(right.left, boundary + gap / 2)
                } else {
                    left.bottom = minOf(left.bottom, boundary - gap / 2)
                    right.top = maxOf(right.top, boundary + gap / 2)
                }
                val x = fit(before, p, left, allowReflow) ?: continue
                val y = fit(after, q, right, allowReflow) ?: continue
                val scale = minOf(x.size / p.size, y.size / q.size, 1f)
                fun movement(old: RectF, new: RectF) =
                    abs(old.centerX() - new.centerX()) + abs(old.centerY() - new.centerY())
                val distance = movement(p.rect, x.rect) + movement(q.rect, y.rect)
                if (scale > bestScale || scale == bestScale && distance < bestMovement) {
                    if (introducesCollision(before, after, p, x) || introducesCollision(after, before, q, y)) continue
                    bestScale = scale
                    bestMovement = distance
                    best = Option(before, left, x) to Option(after, right, y)
                }
            }
        }
        return best
    }

    private fun fit(entry: Entry, current: Placement, space: RectF, allowReflow: Boolean): Placement? {
        if (space.width() < 1 || space.height() < 1) return null
        val minX = space.left - current.ink.minOf { it.left }
        val maxX = space.right - current.ink.maxOf { it.right }
        val minY = space.top - current.ink.minOf { it.top }
        val maxY = space.bottom - current.ink.maxOf { it.bottom }
        if (minX <= maxX && minY <= maxY) {
            val dx = 0f.coerceIn(minX, maxX)
            val dy = 0f.coerceIn(minY, maxY)
            if (dx == 0f && dy == 0f) return current
            if (entry.pinned) return null
            fun shifted(r: RectF) = RectF(r).apply { offset(dx, dy) }
            return Placement(shifted(current.rect), current.ink.map(::shifted), current.size)
        }
        if (entry.pinned || !allowReflow) return null
        val fitted = measure(entry, space)
        val minimumSize = minOf(current.size, BubbleTextScaling.READABLE_TEXT_SIZE_PX)
        return fitted.takeIf { it.size >= minimumSize && it.ink.isNotEmpty() && it.ink.all(space::contains) }
    }

    private fun measure(entry: Entry, rect: RectF): Placement {
        val prepared = cache.prepare(mode, entry.text, rect.width().toInt(), rect.height().toInt(),
            entry.fill, paint, alignment)
        val ink = when (prepared) {
            is BubbleTextLayoutPreparer.Horizontal -> with(prepared.layout) {
                val x = BubbleTextPlacement.horizontalTextLeft(rect, width)
                val y = BubbleTextPlacement.horizontalTextTop(rect, height, entry.pinned)
                (0 until lineCount).filter { getLineRight(it) > getLineLeft(it) }.map {
                    RectF(x + getLineLeft(it), y + getLineTop(it), x + getLineRight(it), y + getLineBottom(it))
                }
            }
            is BubbleTextLayoutPreparer.Vertical -> with(prepared.layout) {
                val right = rect.centerX() + totalWidth / 2
                val top = rect.top + BubbleTextPlacement.verticalExtraTopPadding(rect, totalHeight, entry.pinned)
                glyphs.filter { it.text.isNotBlank() }.groupBy { it.column }.map { (column, letters) ->
                    RectF(right - (column + 1) * columnWidth, top + letters.minOf { it.row } * lineHeight,
                        right - column * columnWidth, top + (letters.maxOf { it.row } + 1) * lineHeight)
                }
            }
        }
        return Placement(RectF(rect), ink, prepared.paint.textSize)
    }
}
