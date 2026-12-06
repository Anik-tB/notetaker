package com.anik.notetaker.recognition

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class RawPoint(val x: Float, val y: Float, val t: Long)

internal data class RawStroke(
    val id: Long,
    val points: List<RawPoint>,
)

internal data class PreparedPoint(val x: Float, val y: Float, val t: Long)

internal data class PreparedStroke(
    val id: Long,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    val points: List<PreparedPoint>,
) {
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    val centerY: Float get() = (minY + maxY) * 0.5f
}

internal data class RecognitionChunk(
    val strokes: List<PreparedStroke>,
    val minX: Float,
    val minY: Float,
    val writingWidth: Float,
    val writingHeight: Float,
    val scale: Float,
    val margin: Float,
    val lineIndex: Int,
    val signature: String,
)

/**
 * Pure-Kotlin geometry preprocessing, line clustering, word chunking, point decimation, and
 * coordinate normalization for ML Kit Digital Ink.
 *
 * Bounding each recognizer call to a single short line segment prevents non-text drawings,
 * vertical dividers, and high-frequency stylus strokes from triggering unbounded FST
 * determinization inside libdigitalink.so.
 */
internal object InkSegmentation {
    // NoteTaker page units are ~150 DPI (A4 = 1240 x 1754).
    const val MAX_STROKE_HEIGHT = 420f
    const val MAX_GIANT_STROKE_WIDTH = 1200f
    const val MAX_GIANT_STROKE_HEIGHT = 200f
    const val MAX_DIVIDER_WIDTH = 1000f
    const val MAX_DIVIDER_HEIGHT = 28f

    const val MAX_POINTS_PER_STROKE = 64
    const val MAX_STROKES_PER_CHUNK = 16
    const val MAX_POINTS_PER_CHUNK = 420
    const val MAX_CHUNKS_PER_PAGE = 150

    const val MIN_DECIMATE_DIST_SQ = 6.25f // 2.5 units
    const val MAX_STEP_MS = 120L
    const val DEFAULT_STEP_MS = 4L
    const val STROKE_GAP_MS = 40L

    const val WRITING_MARGIN = 8f
    const val MIN_WRITING_AREA_DIM = 32f
    const val MAX_WRITING_AREA_DIM = 2048f

    private const val MAX_VALID_COORD = 100_000f

    /** Filters, decimates, and normalizes timestamps for a raw stroke; returns null for non-text shapes. */
    fun prepareStroke(raw: RawStroke): PreparedStroke? {
        if (raw.points.isEmpty()) return null

        val valid = ArrayList<RawPoint>(raw.points.size)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (p in raw.points) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (abs(p.x) > MAX_VALID_COORD || abs(p.y) > MAX_VALID_COORD) continue
            valid += p
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        if (valid.isEmpty()) return null

        val w = maxX - minX
        val h = maxY - minY
        if (h > MAX_STROKE_HEIGHT) return null
        if (w > MAX_GIANT_STROKE_WIDTH && h > MAX_GIANT_STROKE_HEIGHT) return null
        if (w > MAX_DIVIDER_WIDTH && h < MAX_DIVIDER_HEIGHT) return null

        val decimated = decimatePoints(valid, max(w, h))
        return PreparedStroke(
            id = raw.id,
            minX = minX,
            minY = minY,
            maxX = maxX,
            maxY = maxY,
            points = decimated,
        )
    }

    /** Segments raw page/selection strokes into bounded horizontal chunks ready for recognition. */
    fun buildChunks(rawStrokes: List<RawStroke>): List<RecognitionChunk> {
        val prepared = rawStrokes.mapNotNull(::prepareStroke)
        if (prepared.isEmpty()) return emptyList()

        val refHeight = estimateReferenceLineHeight(prepared)
        val lines = groupLines(prepared, refHeight)

        val chunks = ArrayList<RecognitionChunk>()
        for ((lineIdx, line) in lines.withIndex()) {
            val lineChunks = splitLineIntoChunks(line, lineIdx, refHeight)
            for (c in lineChunks) {
                chunks += c
                if (chunks.size >= MAX_CHUNKS_PER_PAGE) return chunks
            }
        }
        return chunks
    }

    private fun decimatePoints(valid: List<RawPoint>, maxSpan: Float): List<PreparedPoint> {
        // Normalize timestamps monotonically first so downsampled points keep accurate relative dt.
        val normalized = ArrayList<PreparedPoint>(valid.size)
        var t = 0L
        var prevRawT = valid[0].t
        normalized += PreparedPoint(valid[0].x, valid[0].y, 0L)
        for (i in 1 until valid.size) {
            val p = valid[i]
            val rawDt = p.t - prevRawT
            prevRawT = p.t
            val dt = if (rawDt > 0L) min(rawDt, MAX_STEP_MS) else DEFAULT_STEP_MS
            t += dt
            normalized += PreparedPoint(p.x, p.y, t)
        }

        if (normalized.size <= 2) return normalized

        val adaptiveDist = max(2.5f, maxSpan / 240f)
        val minDistSq = max(MIN_DECIMATE_DIST_SQ, adaptiveDist * adaptiveDist)

        val kept = ArrayList<PreparedPoint>(min(normalized.size, MAX_POINTS_PER_STROKE))
        var last = normalized[0]
        kept += last
        for (i in 1 until normalized.size - 1) {
            val pt = normalized[i]
            val dx = pt.x - last.x
            val dy = pt.y - last.y
            if (dx * dx + dy * dy >= minDistSq) {
                kept += pt
                last = pt
            }
        }
        val tail = normalized.last()
        if (tail.x != last.x || tail.y != last.y || kept.size == 1) {
            kept += tail
        }

        if (kept.size <= MAX_POINTS_PER_STROKE) return kept

        // Uniformly cap oversized strokes while always keeping both endpoints.
        val capped = ArrayList<PreparedPoint>(MAX_POINTS_PER_STROKE)
        val lastIdx = kept.size - 1
        for (i in 0 until MAX_POINTS_PER_STROKE) {
            val srcIdx = (i.toLong() * lastIdx / (MAX_POINTS_PER_STROKE - 1)).toInt()
            capped += kept[srcIdx]
        }
        return capped
    }

    private fun estimateReferenceLineHeight(strokes: List<PreparedStroke>): Float {
        val sample = strokes.asSequence()
            .map { it.height }
            .filter { it in 12f..220f }
            .sorted()
            .toList()
        if (sample.isEmpty()) return 48f
        return sample[sample.size / 2].coerceIn(24f, 160f)
    }

    private fun groupLines(strokes: List<PreparedStroke>, refHeight: Float): List<List<PreparedStroke>> {
        data class Line(
            val items: MutableList<PreparedStroke>,
            var top: Float,
            var bottom: Float,
        )

        val tallCutoff = max(refHeight * 2.6f, 180f)
        val maxLineSpan = max(refHeight * 3.2f, 200f)

        val normal = ArrayList<PreparedStroke>(strokes.size)
        val tall = ArrayList<PreparedStroke>()
        for (s in strokes) {
            if (s.height > tallCutoff) tall += s else normal += s
        }

        val lines = ArrayList<Line>()
        for (s in normal.sortedBy { it.centerY }) {
            val line = lines.lastOrNull()?.takeIf { cur ->
                val curSpan = cur.bottom - cur.top
                val curH = max(curSpan, refHeight * 0.75f)
                val cy = s.centerY
                val withinVerticalBand = cy >= cur.top - curH * 0.2f && cy <= cur.bottom + curH * 0.25f
                // Allow a vertical stroke starting right beneath an initial small dot/accent (e.g. 'i' dot)
                // to anchor the full letter line without merging distinct full-height ruled lines together.
                val expandingTinyHead = curSpan < refHeight * 0.5f && cy <= cur.bottom + refHeight * 0.65f
                val smallMarkNearBand = s.height < refHeight * 0.55f &&
                    cy >= cur.top - refHeight * 0.2f && cy <= cur.bottom + refHeight * 0.2f
                val combinedHeight = max(cur.bottom, s.maxY) - min(cur.top, s.minY)
                (withinVerticalBand || expandingTinyHead || smallMarkNearBand) && combinedHeight <= maxLineSpan
            }
            if (line == null) {
                lines += Line(mutableListOf(s), s.minY, s.maxY)
            } else {
                line.items += s
                line.top = min(line.top, s.minY)
                line.bottom = max(line.bottom, s.maxY)
            }
        }

        // Tall strokes stay isolated so a vertical bracket/heading never merges adjacent text lines.
        for (s in tall) {
            lines += Line(mutableListOf(s), s.minY, s.maxY)
        }

        lines.sortBy { it.top }
        return lines.map { it.items }
    }

    private fun splitLineIntoChunks(
        lineStrokes: List<PreparedStroke>,
        lineIndex: Int,
        refHeight: Float,
    ): List<RecognitionChunk> {
        var lineMinY = Float.POSITIVE_INFINITY
        var lineMaxY = Float.NEGATIVE_INFINITY
        for (s in lineStrokes) {
            if (s.minY < lineMinY) lineMinY = s.minY
            if (s.maxY > lineMaxY) lineMaxY = s.maxY
        }
        val lineHeight = max(lineMaxY - lineMinY, refHeight)

        // First split far-apart columns/sections by wide horizontal gaps, then group tight words.
        val sectionGap = max(lineHeight * 1.4f, 110f)
        val wordGap = max(lineHeight * 0.4f, 24f)

        val sortedByX = lineStrokes.sortedBy { it.minX }
        val sections = splitByHorizontalGap(sortedByX, sectionGap)

        val result = ArrayList<RecognitionChunk>()
        for (section in sections) {
            val words = splitByHorizontalGap(section, wordGap)
            val current = ArrayList<PreparedStroke>()
            var curPoints = 0

            fun flushCurrent() {
                if (current.isEmpty()) return
                buildChunk(current, lineIndex)?.let { result += it }
                current.clear()
                curPoints = 0
            }

            for (word in words) {
                val wordPoints = word.sumOf { it.points.size }
                if (word.size > MAX_STROKES_PER_CHUNK || wordPoints > MAX_POINTS_PER_CHUNK) {
                    flushCurrent()
                    if (isDenseScribble(word)) continue
                    // Oversized tight cluster (e.g., dense word/sketch): slice chronologically within caps.
                    for (piece in sliceOversizedCluster(word.sortedBy { it.id })) {
                        buildChunk(piece, lineIndex)?.let { result += it }
                    }
                    continue
                }
                val fits = current.isNotEmpty() &&
                    current.size + word.size <= MAX_STROKES_PER_CHUNK &&
                    curPoints + wordPoints <= MAX_POINTS_PER_CHUNK
                if (!fits) flushCurrent()
                current += word
                curPoints += wordPoints
            }
            flushCurrent()
        }
        return result
    }

    private fun splitByHorizontalGap(sortedByX: List<PreparedStroke>, gapThreshold: Float): List<List<PreparedStroke>> {
        val groups = ArrayList<MutableList<PreparedStroke>>()
        var groupMaxX = Float.NEGATIVE_INFINITY
        for (s in sortedByX) {
            val cur = groups.lastOrNull()
            if (cur == null || s.minX - groupMaxX > gapThreshold) {
                groups += mutableListOf(s)
                groupMaxX = s.maxX
            } else {
                cur += s
                if (s.maxX > groupMaxX) groupMaxX = s.maxX
            }
        }
        return groups
    }

    private fun sliceOversizedCluster(strokes: List<PreparedStroke>): List<List<PreparedStroke>> {
        val slices = ArrayList<List<PreparedStroke>>()
        var cur = ArrayList<PreparedStroke>()
        var pts = 0
        for (s in strokes) {
            val sPts = s.points.size
            if (cur.isNotEmpty() && (cur.size >= MAX_STROKES_PER_CHUNK || pts + sPts > MAX_POINTS_PER_CHUNK)) {
                slices += cur
                cur = ArrayList()
                pts = 0
            }
            cur += s
            pts += sPts
        }
        if (cur.isNotEmpty()) slices += cur
        return slices
    }

    private fun buildChunk(strokes: List<PreparedStroke>, lineIndex: Int): RecognitionChunk? {
        if (strokes.isEmpty()) return null
        // Restore chronological writing order inside each chunk for the ink recognizer.
        val ordered = strokes.sortedBy { it.id }

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (s in ordered) {
            if (s.minX < minX) minX = s.minX
            if (s.minY < minY) minY = s.minY
            if (s.maxX > maxX) maxX = s.maxX
            if (s.maxY > maxY) maxY = s.maxY
        }

        val rawW = max(maxX - minX, 0f)
        val rawH = max(maxY - minY, 0f)

        // Skip dense back-and-forth scribbles / shading blocks over the same small area.
        if (isDenseScribble(ordered, rawW)) return null

        val maxRawDim = max(rawW, rawH)
        val usableLimit = MAX_WRITING_AREA_DIM - 2f * WRITING_MARGIN
        val scale = if (maxRawDim > usableLimit) usableLimit / maxRawDim else 1f

        val writingW = (rawW * scale + 2f * WRITING_MARGIN).coerceIn(MIN_WRITING_AREA_DIM, MAX_WRITING_AREA_DIM)
        val writingH = (rawH * scale + 2f * WRITING_MARGIN).coerceIn(MIN_WRITING_AREA_DIM, MAX_WRITING_AREA_DIM)

        val sig = computeSignature(ordered)
        return RecognitionChunk(
            strokes = ordered,
            minX = minX,
            minY = minY,
            writingWidth = writingW,
            writingHeight = writingH,
            scale = scale,
            margin = WRITING_MARGIN,
            lineIndex = lineIndex,
            signature = sig,
        )
    }

    private fun isDenseScribble(strokes: List<PreparedStroke>, knownRawW: Float? = null): Boolean {
        if (strokes.size < 12) return false
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var sumWidths = 0f
        for (s in strokes) {
            if (knownRawW == null) {
                if (s.minX < minX) minX = s.minX
                if (s.maxX > maxX) maxX = s.maxX
            }
            sumWidths += s.width
        }
        val rawW = knownRawW ?: max(maxX - minX, 0f)
        return sumWidths > max(rawW, 1f) * 10f
    }

    private fun computeSignature(strokes: List<PreparedStroke>): String {
        var h = -3750763034362895579L // FNV-1a 64-bit offset basis
        fun mix(v: Long) {
            h = h xor v
            h *= 1099511628211L
        }
        mix(strokes.size.toLong())
        for (s in strokes) {
            mix(s.id)
            mix(s.points.size.toLong())
            mix(s.width.toRawBits().toLong())
            mix(s.height.toRawBits().toLong())
            val first = s.points.first()
            val last = s.points.last()
            mix(first.x.toRawBits().toLong())
            mix(first.y.toRawBits().toLong())
            mix(last.x.toRawBits().toLong())
            mix(last.y.toRawBits().toLong())
        }
        return java.lang.Long.toHexString(h)
    }
}
