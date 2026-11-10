package com.anik.notetaker.ink

import android.graphics.PointF
import android.graphics.RectF
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Turns a rough hand-drawn shape into a clean one: line, arrow, triangle, rectangle,
 * polygon, circle or ellipse. Returns the clean outline(s) as polylines, or null if the
 * input doesn't look like a shape (then the freehand stroke is kept).
 */
object ShapeRecognizer {

    fun recognize(points: List<PointF>): List<List<PointF>>? {
        if (points.size < 4) return null
        val length = pathLength(points)
        if (length < 30f) return null
        val first = points.first()
        val last = points.last()
        val chord = dist(first, last)

        // ---- straight line
        if (chord > 0.85f * length) return listOf(listOf(PointF(first.x, first.y), snapAngle(first, last)))

        val closed = chord < 0.22f * length
        if (!closed) {
            // ---- open polyline: arrow (line with a head) or angle
            val simplified = douglasPeucker(points, max(10f, length * 0.05f))
            if (simplified.size == 4) {
                // shaft then two head strokes drawn as one continuous gesture: a → b → c → d
                val (a, b, c, d) = simplified
                val shaft = dist(a, b)
                if (shaft > 2.5f * dist(b, c) && dist(b, d) < dist(b, c) * 1.2f) return arrow(a, b)
            }
            if (simplified.size == 3) return listOf(simplified.map { PointF(it.x, it.y) })
            return null
        }

        val bounds = RectF(first.x, first.y, first.x, first.y)
        points.forEach { bounds.union(it.x, it.y) }
        if (bounds.width() < 20f || bounds.height() < 20f) return null

        // ---- ellipse test: how far is each point from the ellipse that fits the bounding box?
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val rx = bounds.width() / 2f
        val ry = bounds.height() / 2f
        var err = 0f
        for (p in points) {
            val nx = (p.x - cx) / rx
            val ny = (p.y - cy) / ry
            err += abs(hypot(nx, ny) - 1f)
        }
        err /= points.size

        val poly = douglasPeucker(points, max(12f, length * 0.04f)).toMutableList()
        if (poly.size > 2 && dist(poly.first(), poly.last()) < length * 0.15f) poly.removeAt(poly.size - 1)
        val corners = poly.size

        if (corners in 3..4 && err > 0.09f) {
            if (corners == 3) return listOf(close(poly))
            // Rectangle: axis-aligned if edges are close to horizontal/vertical.
            val aligned = (0 until 4).all {
                val a = poly[it]
                val b = poly[(it + 1) % 4]
                val deg = Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).let { d -> abs(d) % 90.0 }
                deg < 14 || deg > 76
            }
            return if (aligned) {
                listOf(close(listOf(PointF(bounds.left, bounds.top), PointF(bounds.right, bounds.top),
                    PointF(bounds.right, bounds.bottom), PointF(bounds.left, bounds.bottom))))
            } else listOf(close(poly))
        }
        if (err < 0.16f) {
            var erx = rx
            var ery = ry
            if (abs(rx - ry) / max(rx, ry) < 0.12f) { val r = (rx + ry) / 2f; erx = r; ery = r }
            val out = ArrayList<PointF>()
            val n = 96
            for (i in 0..n) {
                val t = (i.toDouble() / n) * 2 * Math.PI
                out += PointF(cx + erx * cos(t).toFloat(), cy + ery * sin(t).toFloat())
            }
            return listOf(out)
        }
        if (corners in 5..8) return listOf(close(poly))
        return null
    }

    private fun arrow(a: PointF, b: PointF): List<List<PointF>> {
        val end = snapAngle(a, b)
        val ang = atan2(end.y - a.y, end.x - a.x)
        val head = min(dist(a, end) * 0.25f, 60f)
        val l = PointF(end.x - head * cos(ang - 0.5f), end.y - head * sin(ang - 0.5f))
        val r = PointF(end.x - head * cos(ang + 0.5f), end.y - head * sin(ang + 0.5f))
        return listOf(listOf(PointF(a.x, a.y), end), listOf(l, end, r))
    }

    /** Snap nearly horizontal/vertical/45° lines. */
    private fun snapAngle(a: PointF, b: PointF): PointF {
        val ang = Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()))
        val snapped = Math.round(ang / 45.0) * 45.0
        if (abs(ang - snapped) > 6) return PointF(b.x, b.y)
        val len = dist(a, b)
        val rad = Math.toRadians(snapped)
        return PointF(a.x + (len * cos(rad)).toFloat(), a.y + (len * sin(rad)).toFloat())
    }

    private fun close(poly: List<PointF>) = poly.map { PointF(it.x, it.y) } + PointF(poly[0].x, poly[0].y)

    fun pathLength(p: List<PointF>): Float {
        var l = 0f
        for (i in 1 until p.size) l += dist(p[i - 1], p[i])
        return l
    }

    private fun dist(a: PointF, b: PointF) = hypot(a.x - b.x, a.y - b.y)

    private fun douglasPeucker(pts: List<PointF>, eps: Float): List<PointF> {
        if (pts.size < 3) return pts
        val keep = BooleanArray(pts.size)
        keep[0] = true; keep[pts.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to pts.size - 1)
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            var maxD = 0f
            var idx = -1
            for (i in s + 1 until e) {
                val d = segDist(pts[i], pts[s], pts[e])
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > eps) {
                keep[idx] = true
                stack.addLast(s to idx); stack.addLast(idx to e)
            }
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }

    private fun segDist(p: PointF, a: PointF, b: PointF): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 == 0f) return dist(p, a)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    /** Densely samples a polyline into stroke inputs with even pressure. */
    fun toInputs(poly: List<PointF>, pressure: Float = 0.6f): MutableStrokeInputBatch {
        val batch = MutableStrokeInputBatch()
        var t = 0L
        for (i in poly.indices) {
            val a = poly[i]
            if (i == 0) {
                batch.add(InputToolType.STYLUS, a.x, a.y, t, pressure = pressure)
                continue
            }
            val prev = poly[i - 1]
            val steps = max(1, (dist(prev, a) / 3f).toInt())
            for (s in 1..steps) {
                val f = s.toFloat() / steps
                t += 2
                batch.add(InputToolType.STYLUS, prev.x + (a.x - prev.x) * f, prev.y + (a.y - prev.y) * f, t, pressure = pressure)
            }
        }
        return batch
    }
}
