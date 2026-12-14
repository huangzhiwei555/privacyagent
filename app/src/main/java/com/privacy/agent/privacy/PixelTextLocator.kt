package com.privacy.agent.privacy

import android.graphics.Bitmap
import android.graphics.RectF

/**
 * Locates a substring from visible pixels inside a text-line box.
 *
 * Text layout estimation is inherently approximate when the target app's
 * TextView font, padding and wrapping are unknown. This locator uses the
 * screenshot itself as evidence: it binarizes the candidate text line, finds
 * ink columns/glyph runs, and maps the sensitive substring's character range
 * onto those runs. It is most reliable for privacy identifiers such as phone
 * numbers, ID numbers, bank cards and emails, which are exactly the cases the
 * rule redactor handles.
 */
object PixelTextLocator {

    private data class InkRun(val left: Int, val right: Int)
    private data class InkLine(val top: Int, val bottom: Int)

    fun locate(
        bitmap: Bitmap,
        parent: RectF,
        text: String,
        range: IntRange,
        placeholder: String
    ): RectF? {
        if (text.isEmpty() || parent.width() < 4f || parent.height() < 4f) return null

        val crop = clamp(parent, bitmap.width, bitmap.height) ?: return null
        val width = crop.width()
        val height = crop.height()
        if (width < 4 || height < 4) return null

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, crop.left, crop.top, width, height)

        val darkThreshold = chooseDarkThreshold(pixels)
        val columnInk = IntArray(width)
        val rowInk = IntArray(height)

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                if (isTextPixel(pixels[rowOffset + x], darkThreshold)) {
                    columnInk[x]++
                    rowInk[y]++
                }
            }
        }

        val visiblePositions = text.indices.filter { !text[it].isWhitespace() }
        if (visiblePositions.isEmpty()) return null

        val startChar = range.first.coerceIn(0, text.lastIndex)
        val endCharExclusive = (range.last + 1).coerceIn(startChar + 1, text.length)
        val startVisible = visiblePositions.indexOfFirst { it >= startChar }
        val endVisibleExclusive = visiblePositions.indexOfLast { it < endCharExclusive } + 1
        if (startVisible < 0 || endVisibleExclusive <= startVisible) return null

        val lines = rowLines(rowInk, width)
        val selectedLine = selectLine(lines, text, startVisible, visiblePositions.size)
            ?: inkBounds(rowInk, minInk = maxOf(1, width / 80))?.let { InkLine(it.first, it.second) }
            ?: return null

        val lineColumnInk = IntArray(width)
        for (y in selectedLine.top..selectedLine.bottom) {
            val rowOffset = y * width
            for (x in 0 until width) {
                if (isTextPixel(pixels[rowOffset + x], darkThreshold)) {
                    lineColumnInk[x]++
                }
            }
        }

        val runs = columnRuns(lineColumnInk, selectedLine.bottom - selectedLine.top + 1)
        if (runs.isEmpty()) return null

        val lineVisibleRange = lineVisibleRange(text, visiblePositions.size, selectedLine, lines, startVisible)
        val localStart = (startVisible - lineVisibleRange.first).coerceAtLeast(0)
        val localEnd = (endVisibleExclusive - lineVisibleRange.first)
            .coerceIn(localStart + 1, lineVisibleRange.last + 1 - lineVisibleRange.first)
        val selected = selectRuns(
            runs,
            lineVisibleRange.last + 1 - lineVisibleRange.first,
            localStart,
            localEnd
        ) ?: return null

        return expandForPlaceholder(
            RectF(
                (crop.left + selected.left).toFloat(),
                (crop.top + selectedLine.top).toFloat(),
                (crop.left + selected.right + 1).toFloat(),
                (crop.top + selectedLine.bottom + 1).toFloat()
            ),
            parent,
            placeholder
        )
    }

    private fun clamp(box: RectF, bitmapWidth: Int, bitmapHeight: Int): android.graphics.Rect? {
        val padX = (box.width() * 0.04f).coerceIn(2f, 10f)
        val padY = (box.height() * 0.20f).coerceIn(1f, 8f)
        val left = kotlin.math.floor(box.left - padX).toInt().coerceIn(0, bitmapWidth - 1)
        val top = kotlin.math.floor(box.top - padY).toInt().coerceIn(0, bitmapHeight - 1)
        val right = kotlin.math.ceil(box.right + padX).toInt().coerceIn(left + 1, bitmapWidth)
        val bottom = kotlin.math.ceil(box.bottom + padY).toInt().coerceIn(top + 1, bitmapHeight)
        if (right <= left || bottom <= top) return null
        return android.graphics.Rect(left, top, right, bottom)
    }

    private fun chooseDarkThreshold(pixels: IntArray): Int {
        var sum = 0L
        var min = 255
        pixels.forEach { color ->
            val luma = luma(color)
            sum += luma
            if (luma < min) min = luma
        }
        val avg = (sum / pixels.size.coerceAtLeast(1)).toInt()
        return ((avg + min) / 2).coerceIn(70, 190)
    }

    private fun isTextPixel(color: Int, threshold: Int): Boolean {
        val alpha = color ushr 24
        if (alpha < 32) return false
        return luma(color) <= threshold
    }

    private fun luma(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    private fun inkBounds(ink: IntArray, minInk: Int): Pair<Int, Int>? {
        val first = ink.indexOfFirst { it >= minInk }
        if (first < 0) return null
        val last = ink.indexOfLast { it >= minInk }
        return first to last
    }

    private fun rowLines(rowInk: IntArray, width: Int): List<InkLine> {
        val minInk = maxOf(1, width / 90)
        val raw = mutableListOf<InkLine>()
        var start = -1

        rowInk.forEachIndexed { y, count ->
            if (count >= minInk) {
                if (start < 0) start = y
            } else if (start >= 0) {
                raw += InkLine(start, y - 1)
                start = -1
            }
        }
        if (start >= 0) raw += InkLine(start, rowInk.lastIndex)

        val merged = mutableListOf<InkLine>()
        raw.filter { it.bottom - it.top + 1 >= 2 }.forEach { line ->
            val prev = merged.lastOrNull()
            if (prev != null && line.top - prev.bottom <= 3) {
                merged[merged.lastIndex] = InkLine(prev.top, line.bottom)
            } else {
                merged += line
            }
        }
        return merged
    }

    private fun selectLine(
        lines: List<InkLine>,
        text: String,
        startVisible: Int,
        visibleCharCount: Int
    ): InkLine? {
        if (lines.isEmpty() || visibleCharCount <= 0) return null
        if (lines.size == 1) return lines.first()

        if (text.any { it == '\n' || it == '\r' }) {
            val explicitLineIndex = explicitLineIndex(text, startVisible)
            if (explicitLineIndex in lines.indices) return lines[explicitLineIndex]
        }

        val index = kotlin.math.floor(startVisible.toFloat() / visibleCharCount * lines.size)
            .toInt()
            .coerceIn(0, lines.lastIndex)
        return lines[index]
    }

    private fun explicitLineIndex(text: String, visibleIndex: Int): Int {
        var line = 0
        var visible = 0
        text.forEach { ch ->
            if (visible == visibleIndex) return line
            if (ch == '\n' || ch == '\r') {
                line++
            } else if (!ch.isWhitespace()) {
                visible++
            }
        }
        return -1
    }

    private fun lineVisibleRange(
        text: String,
        totalVisible: Int,
        selectedLine: InkLine,
        lines: List<InkLine>,
        startVisible: Int
    ): IntRange {
        val lineIndex = lines.indexOf(selectedLine).coerceAtLeast(0)
        if (text.any { it == '\n' || it == '\r' }) {
            val explicit = explicitVisibleRanges(text)
            if (explicit.size == lines.size && lineIndex in explicit.indices) {
                return explicit[lineIndex]
            }
        }

        val perLine = kotlin.math.ceil(totalVisible.toDouble() / lines.size.coerceAtLeast(1)).toInt()
            .coerceAtLeast(1)
        val start = (lineIndex * perLine).coerceIn(0, totalVisible - 1)
        val end = minOf(totalVisible - 1, start + perLine - 1)
        return if (startVisible in start..end) start..end else startVisible..minOf(totalVisible - 1, startVisible + perLine - 1)
    }

    private fun explicitVisibleRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var visible = 0
        var lineStart = 0
        text.forEach { ch ->
            if (ch == '\n' || ch == '\r') {
                if (visible > lineStart) ranges += lineStart until visible
                lineStart = visible
            } else if (!ch.isWhitespace()) {
                visible++
            }
        }
        if (visible > lineStart) ranges += lineStart until visible
        return ranges
    }

    private fun columnRuns(columnInk: IntArray, height: Int): List<InkRun> {
        val minInk = maxOf(1, (height * 0.08f).toInt())
        val raw = mutableListOf<InkRun>()
        var start = -1

        columnInk.forEachIndexed { x, count ->
            if (count >= minInk) {
                if (start < 0) start = x
            } else if (start >= 0) {
                raw += InkRun(start, x - 1)
                start = -1
            }
        }
        if (start >= 0) raw += InkRun(start, columnInk.lastIndex)

        if (raw.isEmpty()) return emptyList()

        val merged = mutableListOf<InkRun>()
        raw.forEach { run ->
            val prev = merged.lastOrNull()
            if (prev != null && run.left - prev.right <= 3) {
                merged[merged.lastIndex] = InkRun(prev.left, run.right)
            } else if (run.right - run.left + 1 >= 1) {
                merged += run
            }
        }
        return merged
    }

    private fun selectRuns(
        runs: List<InkRun>,
        visibleCharCount: Int,
        startVisible: Int,
        endVisibleExclusive: Int
    ): InkRun? {
        if (runs.isEmpty() || visibleCharCount <= 0) return null

        if (runs.size >= visibleCharCount * 0.7f) {
            val scale = runs.size.toFloat() / visibleCharCount
            val runStart = kotlin.math.floor(startVisible * scale).toInt().coerceIn(0, runs.lastIndex)
            val runEnd = kotlin.math.ceil(endVisibleExclusive * scale).toInt()
                .coerceIn(runStart + 1, runs.size)
            val selected = runs.subList(runStart, runEnd)
            return InkRun(selected.minOf { it.left }, selected.maxOf { it.right })
        }

        val fullLeft = runs.minOf { it.left }
        val fullRight = runs.maxOf { it.right }
        val fullWidth = (fullRight - fullLeft + 1).coerceAtLeast(1)
        val left = fullLeft + fullWidth * startVisible / visibleCharCount
        val right = fullLeft + fullWidth * endVisibleExclusive / visibleCharCount
        return InkRun(left, right.coerceAtLeast(left + 1))
    }

    private fun expandForPlaceholder(box: RectF, parent: RectF, placeholder: String): RectF {
        val result = RectF(box)
        val minHeight = result.height().coerceIn(18f, maxOf(18f, parent.height()))
        val minWidth = minOf(maxOf(72f, placeholder.length * minHeight * 0.62f + 18f), parent.width())

        if (result.width() < minWidth) {
            val center = result.centerX()
            result.left = center - minWidth / 2f
            result.right = center + minWidth / 2f
        }
        if (result.height() < minHeight) {
            val center = result.centerY()
            result.top = center - minHeight / 2f
            result.bottom = center + minHeight / 2f
        }

        result.left = result.left.coerceAtLeast(parent.left)
        result.right = result.right.coerceAtMost(parent.right)
        result.top = result.top.coerceAtLeast(parent.top)
        result.bottom = result.bottom.coerceAtMost(parent.bottom)
        return result
    }
}
