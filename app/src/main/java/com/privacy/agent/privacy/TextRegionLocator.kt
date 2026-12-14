package com.privacy.agent.privacy

import android.graphics.RectF

/**
 * Projects a substring range inside an OCR/accessibility text region back to
 * image coordinates. Accessibility text often represents a whole TextView and
 * does not include Android's visual soft-wraps, so a plain character ratio can
 * place masks far from the visible text. This helper estimates visual wrapped
 * lines before slicing the box.
 */
object TextRegionLocator {

    private data class VisualLine(
        val start: Int,
        val end: Int,
        val maxUnits: Float
    )

    fun locate(parent: RectF?, text: String, range: IntRange, placeholder: String): RectF? {
        if (parent == null || text.isEmpty()) return parent

        val safeStart = range.first.coerceIn(0, text.lastIndex)
        val safeEndExclusive = (range.last + 1).coerceIn(safeStart + 1, text.length)
        val lines = buildVisualLines(parent, text)
        val lineIndex = lines.indexOfFirst { safeStart >= it.start && safeStart < it.end }
            .let { if (it >= 0) it else lines.indexOfLast { safeStart >= it.start }.coerceAtLeast(0) }
        val line = lines.getOrElse(lineIndex) { VisualLine(0, text.length, textUnits(text)) }

        val lineHeight = (parent.height() / lines.size.coerceAtLeast(1))
            .coerceAtLeast(8f)
            .coerceAtMost(parent.height().coerceAtLeast(8f))
        val top = parent.top + lineHeight * lineIndex
        val bottom = (top + lineHeight).coerceAtMost(parent.bottom)

        val startInLine = safeStart.coerceIn(line.start, line.end)
        val endInLine = safeEndExclusive.coerceIn(startInLine + 1, line.end)
        val beforeUnits = textUnits(text, line.start, startInLine)
        val redactedUnits = textUnits(text, startInLine, endInLine).coerceAtLeast(0.6f)
        val denominator = denominatorUnits(parent, text, line, lines)

        val left = parent.left + parent.width() * (beforeUnits / denominator)
        val right = parent.left + parent.width() * ((beforeUnits + redactedUnits) / denominator)

        return expandForPlaceholder(
            RectF(left, top, right, bottom),
            parent,
            placeholder
        )
    }

    private fun buildVisualLines(parent: RectF, text: String): List<VisualLine> {
        val explicitLines = text.count { it == '\n' || it == '\r' } + 1
        var lineHeight = (parent.height() / explicitLines.coerceAtLeast(1)).coerceIn(16f, 32f)
        var lines = wrapText(text, maxUnitsFor(parent, lineHeight))

        repeat(2) {
            lineHeight = (parent.height() / lines.size.coerceAtLeast(1)).coerceIn(14f, 34f)
            lines = wrapText(text, maxUnitsFor(parent, lineHeight))
        }
        return lines.ifEmpty { listOf(VisualLine(0, text.length, textUnits(text).coerceAtLeast(1f))) }
    }

    private fun maxUnitsFor(parent: RectF, lineHeight: Float): Float {
        val cjkCharWidth = (lineHeight * 0.78f).coerceAtLeast(8f)
        return (parent.width() / cjkCharWidth).coerceIn(6f, 80f)
    }

    private fun wrapText(text: String, maxUnits: Float): List<VisualLine> {
        val lines = mutableListOf<VisualLine>()
        var lineStart = 0
        var units = 0f
        var i = 0

        while (i < text.length) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r') {
                lines += VisualLine(lineStart, i.coerceAtLeast(lineStart + 1), maxUnits)
                lineStart = i + 1
                units = 0f
                i++
                continue
            }

            val unit = charUnit(ch)
            if (units > 0f && units + unit > maxUnits) {
                lines += VisualLine(lineStart, i, maxUnits)
                lineStart = i
                units = 0f
            }
            units += unit
            i++
        }

        if (lineStart < text.length) {
            lines += VisualLine(lineStart, text.length, maxUnits)
        }
        return lines
    }

    private fun denominatorUnits(parent: RectF, text: String, line: VisualLine, lines: List<VisualLine>): Float {
        val lineUnits = textUnits(text, line.start, line.end).coerceAtLeast(1f)
        val looksLikeBlock = lines.size > 1 || text.length > 80 || parent.height() > parent.width() * 0.35f
        return if (looksLikeBlock) {
            maxOf(line.maxUnits, lineUnits)
        } else {
            lineUnits
        }
    }

    private fun textUnits(text: String, start: Int = 0, end: Int = text.length): Float {
        var units = 0f
        val safeStart = start.coerceIn(0, text.length)
        val safeEnd = end.coerceIn(safeStart, text.length)
        for (i in safeStart until safeEnd) {
            units += charUnit(text[i])
        }
        return units
    }

    private fun charUnit(ch: Char): Float {
        return when {
            ch.isWhitespace() -> 0.35f
            ch.code in 0x20..0x7E -> 0.58f
            else -> 1.0f
        }
    }

    private fun expandForPlaceholder(box: RectF, parent: RectF, placeholder: String): RectF {
        val minHeight = minOf(30f, maxOf(14f, box.height()))
        val labelWidth = placeholder.length * minHeight * 0.62f + 18f
        val minWidth = minOf(maxOf(72f, labelWidth), parent.width())
        val result = RectF(box)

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
        result.top = result.top.coerceAtLeast(parent.top)
        result.right = result.right.coerceAtMost(parent.right)
        result.bottom = result.bottom.coerceAtMost(parent.bottom)
        return result
    }
}
