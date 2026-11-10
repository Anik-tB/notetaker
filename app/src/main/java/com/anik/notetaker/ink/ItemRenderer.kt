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
        for (it in items) if (it is InkItem && it.kind.isHighlighter) drawInk(canvas, it, pageToScreen)
        for (it in items) if (it is InkItem && !it.kind.isHighlighter) drawInk(canvas, it, pageToScreen)
        for (it in items) if (it is TextItem) drawText(canvas, it, darkPaper)
    }

    fun drawInk(canvas: Canvas, item: InkItem, pageToScreen: Matrix) {
        // The renderer needs an affine transform without perspective; ours always is.
        strokes.draw(canvas, item.stroke, pageToScreen)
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
