package com.anik.notetaker.recognition

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

internal data class BoundsBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = max(0f, right - left)
    val height: Float get() = max(0f, bottom - top)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

internal data class ExistingTextBox(
    val id: Long,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fontSize: Float,
    val color: Int,
    val bold: Boolean,
    val font: Int,
    val text: String,
)

internal data class ScribbleTarget(
    val id: Long,
    val bounds: BoundsBox,
    val isText: Boolean,
)

internal data class WordToken(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val lineIndex: Int,
    val hit: Boolean,
)

internal data class ErasedTextRun(
    val x: Float,
    val y: Float,
    val text: String,
)

internal sealed interface ScribblePlacement {
    data class ReplaceWithNewText(
        val x: Float,
        val y: Float,
        val fontSize: Float,
        val text: String,
    ) : ScribblePlacement

    data class MergeIntoExistingText(
        val target: ExistingTextBox,
        val mergedText: String,
    ) : ScribblePlacement
}

/**
 * Pure-Kotlin heuristics for live Scribble mode: scratch-to-erase detection, multi-line
 * stroke flushing, 1:1 font-size stabilization, baseline/margin alignment, word-level erasing,
 * and same-line merging.
 */
internal object ScribbleEngine {
    const val HAND_FONT_ID = 0 // Matches Fonts.HAND

    const val MIN_FONT_SIZE = 11f
    const val MAX_FONT_SIZE = 108f

    private const val SCRATCH_MIN_WIDTH = 28f
    private const val SCRATCH_MIN_REVERSALS = 4
    private const val SCRATCH_MIN_STEP_X = 6f
    private const val SCRATCH_MIN_PATH_FACTOR = 2.4f

    /** Returns IDs of targets overlapped by a horizontal scratch-out gesture, or empty if not a scratch. */
    fun detectScratchTargets(
        strokePoints: List<RawPoint>,
        candidates: List<ScribbleTarget>,
    ): List<Long> {
        if (strokePoints.size < 6 || candidates.isEmpty()) return emptyList()

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var pathLen = 0f

        var reversals = 0
        var lastDir = 0
        var anchorX = strokePoints[0].x

        for (i in strokePoints.indices) {
            val p = strokePoints[i]
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y

            if (i > 0) {
                val prev = strokePoints[i - 1]
                pathLen += hypot(p.x - prev.x, p.y - prev.y)
            }

            val dx = p.x - anchorX
            if (abs(dx) >= SCRATCH_MIN_STEP_X) {
                val dir = if (dx > 0f) 1 else -1
                if (lastDir != 0 && dir != lastDir) reversals++
                lastDir = dir
                anchorX = p.x
            }
        }

        if (!minX.isFinite()) return emptyList()
        val w = maxX - minX
        val h = maxY - minY
        if (w < SCRATCH_MIN_WIDTH || reversals < SCRATCH_MIN_REVERSALS) return emptyList()
        if (pathLen < w * SCRATCH_MIN_PATH_FACTOR) return emptyList()
        if (h > w * 1.8f && h > 140f) return emptyList()

        val pad = 6f
        val sL = minX - pad
        val sT = minY - pad
        val sR = maxX + pad
        val sB = maxY + pad

        val hitIds = ArrayList<Long>()
        for (c in candidates) {
            val b = c.bounds
            val ix = min(sR, b.right) - max(sL, b.left)
            val iy = min(sB, b.bottom) - max(sT, b.top)
            if (ix <= 0f || iy <= 0f) continue

            val interArea = ix * iy
            val candArea = max(1f, b.width * b.height)
            val coversEnough = ix >= min(max(12f, b.width * 0.4f), 40f) &&
                iy >= min(max(8f, b.height * 0.35f), 20f)
            if (coversEnough || interArea >= candArea * 0.28f) {
                hitIds += c.id
            }
        }
        return hitIds
    }

    /** Returns true when a newly started/finished stroke jumps cleanly to a different line or far section. */
    fun shouldFlushBeforeNewStroke(
        pendingBounds: BoundsBox,
        newStrokeBounds: BoundsBox,
        estLineHeight: Float,
    ): Boolean {
        val h = estLineHeight.coerceIn(20f, 120f)
        val verticalOverlap = newStrokeBounds.top <= pendingBounds.bottom + h * 0.35f &&
            newStrokeBounds.bottom >= pendingBounds.top - h * 0.35f
        val cyDist = abs(pendingBounds.centerY - newStrokeBounds.centerY)
        if (!verticalOverlap && cyDist > max(h * 1.35f, 55f)) return true

        val hGap = when {
            newStrokeBounds.left > pendingBounds.right -> newStrokeBounds.left - pendingBounds.right
            pendingBounds.left > newStrokeBounds.right -> pendingBounds.left - newStrokeBounds.right
            else -> 0f
        }
        return hGap > max(h * 3.5f, 180f)
    }

    /** Chooses whether to merge recognized text into an adjacent box or place a matched-size box. */
    fun computePlacement(
        inkBounds: BoundsBox,
        recognizedText: String,
        existingTexts: List<ExistingTextBox>,
        pageWidth: Float,
        templateSpacing: Float? = null,
        templateTop: Float? = null,
        measuredFontSize: Float? = null,
    ): ScribblePlacement {
        val clean = recognizedText.trim()
        val isSingleLine = !clean.contains('\n')

        if (isSingleLine) {
            val mergeTarget = existingTexts
                .asSequence()
                .filter { e ->
                    e.font == HAND_FONT_ID &&
                        !e.text.contains('\n') &&
                        inkBounds.centerY >= e.y - e.fontSize * 0.25f &&
                        inkBounds.centerY <= e.y + e.height + e.fontSize * 0.35f &&
                        (inkBounds.left - (e.x + e.width)) in (-e.fontSize * 0.45f)..(e.fontSize * 2.4f) &&
                        (e.x + e.width + inkBounds.width) <= pageWidth + e.fontSize
                }
                .minByOrNull { abs(inkBounds.left - (it.x + it.width)) }

            if (mergeTarget != null) {
                return ScribblePlacement.MergeIntoExistingText(
                    target = mergeTarget,
                    mergedText = "${mergeTarget.text.trimEnd()} $clean",
                )
            }
        }

        val lines = clean.lines().size.coerceAtLeast(1)
        val fallbackSize = run {
            val perLineH = inkBounds.height / lines
            val hasTallGlyph = clean.any { c ->
                c.isUpperCase() || c in "bdfhkltijgpqy!|()[]{}0123456789/\\?"
            }
            val heightMultiplier = if (hasTallGlyph) 0.58f else 0.82f
            (perLineH * heightMultiplier).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
        }
        val rawSize = (measuredFontSize ?: fallbackSize).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

        // Only unify slight hand-size jitter (±20%) with nearby lines; preserve deliberate large/small text.
        val nearby = existingTexts
            .asSequence()
            .filter { abs(it.y - inkBounds.top) <= 320f }
            .minByOrNull { abs(it.y - inkBounds.top) }

        val finalSize = if (nearby != null &&
            rawSize in (nearby.fontSize * 0.82f)..(nearby.fontSize * 1.22f)
        ) {
            nearby.fontSize
        } else {
            rawSize
        }

        val leftAligned = existingTexts
            .asSequence()
            .filter { abs(it.y - inkBounds.top) <= 320f && abs(it.x - inkBounds.left) <= 18f }
            .minByOrNull { abs(it.y - inkBounds.top) }
        val finalX = (leftAligned?.x ?: inkBounds.left).coerceIn(10f, max(10f, pageWidth - 40f))

        var finalY = inkBounds.top
        if (lines == 1 && templateSpacing != null && templateTop != null && templateSpacing > 10f) {
            val estBaseline = inkBounds.top + finalSize * 0.92f
            if (estBaseline >= templateTop - templateSpacing * 0.35f) {
                val n = round((estBaseline - templateTop) / templateSpacing)
                val nearestLineY = templateTop + n * templateSpacing
                if (abs(estBaseline - nearestLineY) <= templateSpacing * 0.25f) {
                    finalY = (nearestLineY - finalSize * 0.92f).coerceAtLeast(4f)
                }
            }
        }

        return ScribblePlacement.ReplaceWithNewText(
            x = finalX,
            y = finalY,
            fontSize = finalSize,
            text = clean,
        )
    }

    /**
     * Splits a text box around erased word tokens so middle/end/start words disappear in place
     * without shifting remaining words sideways. Returns null if nothing was hit.
     */
    fun rebuildSurvivingRuns(tokens: List<WordToken>): List<ErasedTextRun>? {
        if (tokens.isEmpty() || tokens.none { it.hit }) return null
        val kept = tokens.filter { !it.hit }
        if (kept.isEmpty()) return emptyList()

        // If every line stays intact (no mid-line gap) and kept lines are contiguous, keep one clean paragraph box.
        val byLine = tokens.groupBy { it.lineIndex }.toSortedMap()
        val survivingWholeLines = ArrayList<Pair<Int, List<WordToken>>>()
        var canMergeAsOneParagraph = true
        for ((lineIdx, lineTokens) in byLine) {
            val lineKept = lineTokens.filter { !it.hit }
            if (lineKept.isEmpty()) continue
            if (lineKept.size != lineTokens.size) {
                canMergeAsOneParagraph = false
                break
            }
            survivingWholeLines += lineIdx to lineKept
        }
        if (canMergeAsOneParagraph && survivingWholeLines.size > 1) {
            var contiguous = true
            for (i in 1 until survivingWholeLines.size) {
                if (survivingWholeLines[i].first != survivingWholeLines[i - 1].first + 1) {
                    contiguous = false
                    break
                }
            }
            if (contiguous) {
                val firstTok = survivingWholeLines.first().second.first()
                val joined = survivingWholeLines.joinToString("\n") { (_, toks) ->
                    toks.joinToString(" ") { it.text }
                }
                return listOf(ErasedTextRun(firstTok.left, firstTok.top, joined))
            }
        }

        // Otherwise emit one run per contiguous horizontal sequence of surviving tokens on each line.
        val runs = ArrayList<ErasedTextRun>()
        for ((_, lineTokens) in byLine) {
            val cur = ArrayList<WordToken>()
            fun flushRun() {
                if (cur.isEmpty()) return
                runs += ErasedTextRun(
                    x = cur.first().left,
                    y = cur.first().top,
                    text = cur.joinToString(" ") { it.text },
                )
                cur.clear()
            }
            for (tok in lineTokens) {
                if (tok.hit) flushRun() else cur += tok
            }
            flushRun()
        }
        return runs
    }

    /** Returns squared distance from segment [ax, ay]->[bx, by] to axis-aligned box [left..right, top..bottom]. */
    fun segmentToRectDistSq(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): Float {
        // Fast exact check via sampling endpoints, midpoint, and clamping onto the rectangle.
        fun pointDistSq(px: Float, py: Float): Float {
            val cx = px.coerceIn(left, right)
            val cy = py.coerceIn(top, bottom)
            val dx = px - cx
            val dy = py - cy
            return dx * dx + dy * dy
        }
        // Sample 5 points along short erase segments plus closest X/Y projections onto box edges.
        var best = min(pointDistSq(ax, ay), pointDistSq(bx, by))
        if (best <= 1e-4f) return 0f

        val dx = bx - ax
        val dy = by - ay
        if (abs(dx) + abs(dy) <= 1e-4f) return best

        val candidateTs = floatArrayOf(
            0.25f, 0.5f, 0.75f,
            if (abs(dx) > 1e-5f) ((left - ax) / dx).coerceIn(0f, 1f) else 0f,
            if (abs(dx) > 1e-5f) ((right - ax) / dx).coerceIn(0f, 1f) else 0f,
            if (abs(dy) > 1e-5f) ((top - ay) / dy).coerceIn(0f, 1f) else 0f,
            if (abs(dy) > 1e-5f) ((bottom - ay) / dy).coerceIn(0f, 1f) else 0f,
        )
        for (t in candidateTs) {
            val d = pointDistSq(ax + t * dx, ay + t * dy)
            if (d < best) {
                best = d
                if (best <= 1e-4f) return 0f
            }
        }
        return best
    }
}
