package com.anik.notetaker.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.data.Template

/**
 * Draws page items in page coordinates. Not thread-safe: use one instance per thread
 * (the UI thread has its own; exports/thumbnails create their own).
 */
class ItemRenderer {
    private val strokes = CanvasStrokeRenderer.create()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val scratch = Matrix()
    private val layouts = HashMap<Long, StaticLayout>()

    /**
     * Z-order: images, then highlighters, then ink, then typed text. Highlighters sit under ink,
     * like a real highlighter on printed text.
     */
    fun drawItems(canvas: Canvas, items: List<PageItem>, pageToScreen: Matrix, darkPaper: Boolean = false) {
        for (it in items) if (it is ImageItem) drawImage(canvas, it)
        for (it in items) if (it is StickyItem) drawSticky(canvas, it)
        for (it in items) if (it is InkItem && it.kind.isHighlighter) drawInk(canvas, it, pageToScreen)
        for (it in items) if (it is InkItem && !it.kind.isHighlighter) drawInk(canvas, it, pageToScreen)
        for (it in items) if (it is TextItem) drawText(canvas, it, darkPaper)
    }

    fun drawInk(canvas: Canvas, item: InkItem, pageToScreen: Matrix) {
        // The renderer needs an affine transform without perspective; ours always is.
        strokes.draw(canvas, item.stroke, pageToScreen)
    }

    private val stickyFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stickyShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1A000000 }
    private val stickyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val stickyLayouts = HashMap<Long, Pair<Int, StaticLayout>>()

    fun drawSticky(canvas: Canvas, item: StickyItem) {
        val r = minOf(item.w, item.h) * 0.03f
        canvas.drawRoundRect(item.x + 2f, item.y + 5f, item.x + item.w + 2f, item.y + item.h + 5f, r, r, stickyShadow)
        stickyFill.color = item.color
        canvas.drawRoundRect(item.x, item.y, item.x + item.w, item.y + item.h, r, r, stickyFill)
        if (item.text.isEmpty()) return
        val pad = minOf(item.w, item.h) * 0.09f
        val layout = stickyLayout(item, pad)
        canvas.save()
        canvas.translate(item.x + pad, item.y + (item.h - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    /** Largest font (≤ fontSize) at which the text fits the note, like the web app's fitSticky. */
    private fun stickyLayout(item: StickyItem, pad: Float): StaticLayout {
        val sig = arrayOf<Any>(item.text, item.w, item.h, item.fontSize, item.color).contentHashCode()
        stickyLayouts[item.id]?.let { (s, l) -> if (s == sig) return l }
        val width = (item.w - pad * 2).toInt().coerceAtLeast(10)
        val maxH = item.h - pad * 2
        stickyPaint.color = if (PaperColors.isDark(item.color)) 0xFFFFFFFF.toInt() else 0xFF1D1F24.toInt()
        var size = item.fontSize.coerceAtLeast(8f)
        var layout: StaticLayout
        while (true) {
            stickyPaint.textSize = size
            layout = StaticLayout.Builder.obtain(item.text, 0, item.text.length, stickyPaint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.1f).build()
            val widest = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: 0f
            if ((layout.height <= maxH && widest <= width + 0.5f) || size <= 8f) break
            size = (size * 0.9f).coerceAtLeast(8f)
        }
        if (stickyLayouts.size > 400) stickyLayouts.clear()
        stickyLayouts[item.id] = sig to layout
        return layout
    }

    fun drawImage(canvas: Canvas, item: ImageItem) {
        val bmp = item.bitmap ?: return
        canvas.drawBitmap(bmp, null, item.rect, bitmapPaint)
    }

    fun drawText(canvas: Canvas, item: TextItem, darkPaper: Boolean = false) {
        val layout = layoutFor(item, darkPaper)
        canvas.save()
        canvas.translate(item.x, item.y)
        layout.draw(canvas)
        canvas.restore()
    }

    fun layoutFor(item: TextItem, darkPaper: Boolean = false): StaticLayout {
        val key = item.id * 2 + if (darkPaper) 1 else 0
        layouts[key]?.let { return it }
        textPaint.textSize = item.fontSize
        // Black text on dark paper would vanish: flip pure black to white there.
        textPaint.color = if (darkPaper && item.color == 0xFF000000.toInt()) 0xFFFFFFFF.toInt() else item.color
        textPaint.typeface = if (item.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val l = StaticLayout.Builder.obtain(item.text, 0, item.text.length, textPaint, item.width.toInt().coerceAtLeast(20))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.15f)
            .build()
        item.measuredHeight = l.height.toFloat()
        if (layouts.size > 400) layouts.clear()
        layouts[key] = l
        return l
    }

    companion object {
        /**
         * Renders a full page (paper, template, background bitmap, items) for export/thumbnails.
         * [scale] = output pixels per page unit.
         */
        fun renderPage(
            canvas: Canvas,
            page: Page,
            items: List<PageItem>,
            background: Bitmap?,
            scale: Float,
            renderer: ItemRenderer = ItemRenderer(),
        ) {
            canvas.save()
            canvas.scale(scale, scale)
            canvas.drawColor(page.paperColor)
            if (background != null) {
                canvas.drawBitmap(background, null, RectF(0f, 0f, page.width, page.height),
                    Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                Templates.draw(canvas, Template.of(page.template), page.paperColor, page.width, page.height)
            }
            val m = Matrix().apply { setScale(scale, scale) }
            items.filterIsInstance<TextItem>().forEach { renderer.layoutFor(it, PaperColors.isDark(page.paperColor)) }
            renderer.drawItems(canvas, items, m, PaperColors.isDark(page.paperColor))
            canvas.restore()
        }
    }
}
