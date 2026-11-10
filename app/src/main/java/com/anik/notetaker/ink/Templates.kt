package com.anik.notetaker.ink

import android.graphics.Canvas
import android.graphics.Paint
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.data.Template
import kotlin.math.sqrt

/** Draws paper templates in page units (A4 width = 1240). */
object Templates {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.6f; style = Paint.Style.STROKE }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var y0 = 0f
    private var y1 = Float.MAX_VALUE
    private fun inRange(y: Float) = y >= y0 - 4f && y <= y1 + 4f

    /** Draws the template; only rows between [from] and [to] (page units) are emitted.
     *  Synchronized: shared paints/range are used from the UI thread and export threads. */
    @Synchronized
    fun draw(canvas: Canvas, template: Template, paper: Int, w: Float, h: Float, from: Float = 0f, to: Float = h) {
        y0 = from; y1 = to
        val dark = PaperColors.isDark(paper)
        line.color = if (dark) 0x33FFFFFF else 0x2E1E3A8A
        accent.color = if (dark) 0x55FF8A8A else 0x66E05252
        dot.color = if (dark) 0x55FFFFFF else 0x551E3A8A
        when (template) {
            Template.BLANK -> Unit
            Template.LINED -> lines(canvas, w, h, spacing = 50f, top = 150f, margin = true)
            Template.NARROW -> lines(canvas, w, h, spacing = 38f, top = 130f, margin = true)
            Template.GRID -> grid(canvas, w, h, 40f)
            Template.DOTS -> dots(canvas, w, h, 40f)
            Template.CORNELL -> cornell(canvas, w, h)
            Template.TODO -> todo(canvas, w, h)
            Template.MUSIC -> music(canvas, w, h)
            Template.ISOMETRIC -> isometric(canvas, w, h)
            Template.PLANNER -> planner(canvas, w, h)
        }
    }

    private fun lines(c: Canvas, w: Float, h: Float, spacing: Float, top: Float, margin: Boolean) {
        var y = top
        while (y < h - 40f) {
            if (inRange(y)) c.drawLine(0f, y, w, y, line)
            y += spacing
        }
        if (margin) c.drawLine(w * 0.12f, maxOf(0f, y0 - 4f), w * 0.12f, minOf(h, y1 + 4f), accent)
    }

    private fun grid(c: Canvas, w: Float, h: Float, s: Float) {
        var x = s
        while (x < w) { c.drawLine(x, maxOf(0f, y0 - 4f), x, minOf(h, y1 + 4f), line); x += s }
        var y = s
        while (y < h) { if (inRange(y)) c.drawLine(0f, y, w, y, line); y += s }
    }

    private fun dots(c: Canvas, w: Float, h: Float, s: Float) {
        var y = s
        while (y < h) {
            if (inRange(y)) {
                var x = s
                while (x < w) { c.drawCircle(x, y, 2.4f, dot); x += s }
            }
            y += s
        }
    }

    private fun cornell(c: Canvas, w: Float, h: Float) {
        val cue = w * 0.3f
        val summaryTop = h * 0.8f
        c.drawLine(0f, 140f, w, 140f, accent)
        var y = 190f
        while (y < summaryTop) { if (inRange(y)) c.drawLine(cue, y, w, y, line); y += 46f }
        c.drawLine(cue, 140f, cue, summaryTop, accent)
        c.drawLine(0f, summaryTop, w, summaryTop, accent)
    }

    private fun todo(c: Canvas, w: Float, h: Float) {
        var y = 160f
        val box = 28f
        while (y < h - 60f) {
            if (inRange(y)) {
                c.drawRoundRect(70f, y - box - 4f, 70f + box, y - 4f, 5f, 5f, line)
                c.drawLine(120f, y, w - 60f, y, line)
            }
            y += 64f
        }
    }

    private fun music(c: Canvas, w: Float, h: Float) {
        var top = 140f
        while (top + 4 * 16f < h - 60f) {
            if (inRange(top) || inRange(top + 64f)) for (i in 0 until 5) c.drawLine(70f, top + i * 16f, w - 70f, top + i * 16f, line)
            top += 150f
        }
    }

    private fun isometric(c: Canvas, w: Float, h: Float) {
        val s = 44f
        val dy = s * sqrt(3f) / 2f
        var row = 0
        var y = 0f
        while (y < h) {
            if (inRange(y)) {
                var x = if (row % 2 == 0) 0f else s / 2f
                while (x < w) { c.drawCircle(x, y, 2.4f, dot); x += s }
            }
            y += dy
            row++
        }
    }

    private fun planner(c: Canvas, w: Float, h: Float) {
        c.drawLine(60f, 150f, w - 60f, 150f, accent)
        val hoursLeft = 60f
        val split = w * 0.62f
        var y = 210f
        val step = (h * 0.85f - 210f) / 15f
        for (i in 0..15) {
            c.drawLine(hoursLeft, y, split - 30f, y, line)
            y += step
        }
        c.drawLine(split, 150f, split, h - 80f, line)
        // right column: to-do boxes
        var ty = 230f
        while (ty < h - 100f) {
            c.drawRoundRect(split + 30f, ty - 26f, split + 54f, ty - 2f, 4f, 4f, line)
            c.drawLine(split + 70f, ty, w - 60f, ty, line)
            ty += 56f
        }
    }
}
