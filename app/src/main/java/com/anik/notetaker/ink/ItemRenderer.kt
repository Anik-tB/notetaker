package com.anik.notetaker.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.data.Template

/** Text fonts shared by the web and the pad. */
object Fonts {
    const val SANS = 0
    const val HAND = 1

    /** Excalifont — Excalidraw's hand-drawn font (SIL OFL 1.1), res/font/excalifont.ttf. */
    val hand: Typeface by lazy {
        runCatching { com.anik.notetaker.NoteApp.instance.resources.getFont(com.anik.notetaker.R.font.excalifont) }.getOrDefault(Typeface.DEFAULT)
    }

    fun typeface(font: Int, bold: Boolean = false): Typeface = when {
        font == HAND -> hand
        bold -> Typeface.DEFAULT_BOLD
        else -> Typeface.DEFAULT
    }
}

/**
 * Draws page items in page coordinates. Not thread-safe: use one instance per thread
 * (the UI thread has its own; exports/thumbnails create their own).
 */
class ItemRenderer {
    private val strokes = CanvasStrokeRenderer.create()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val scratch = Matrix()
    /** A laid-out text box, with what it was laid out from (an edited box keeps its id). */
    private class CachedLayout(val text: String, val size: Float, val width: Int, val color: Int, val bold: Boolean, val font: Int, val layout: StaticLayout)
    private val layouts = HashMap<Long, CachedLayout>()

    /**
     * Z-order: images, then highlighters, then ink, then typed text. Highlighters sit under ink,
     * like a real highlighter on printed text.
     */
    /** [all] = every item on the page (connectors find the notes they join there). */
    fun drawItems(canvas: Canvas, items: List<PageItem>, pageToScreen: Matrix, darkPaper: Boolean = false, all: List<PageItem> = items) {
        for (it in items) if (it is DataItem && it.kind == "frame") drawFrame(canvas, it, darkPaper)
        for (it in items) if (it is ImageItem) drawImage(canvas, it)
        for (it in items) if (it is StickyItem) drawSticky(canvas, it)
        if (items.any { it is DataItem && it.kind == "conn" }) {
            val byId = all.associateBy { it.id }
            for (it in items) if (it is DataItem && it.kind == "conn") drawConnector(canvas, it, byId)
        }
        for (it in items) if (it is InkItem && it.kind.isHighlighter) drawInk(canvas, it, pageToScreen)
        for (it in items) if (it is InkItem && !it.kind.isHighlighter) drawInk(canvas, it, pageToScreen)
        for (it in items) if (it is TextItem) drawText(canvas, it, darkPaper)
        for (it in items) if (it is DataItem && it.kind == "plink") drawPageLink(canvas, it, darkPaper)
        for (it in items) if (it is DataItem && it.kind == "emo") drawEmoji(canvas, it)
        for (it in items) if (it is DataItem && it.kind == "cmt") drawComment(canvas, it)
    }

    // ---------------------------------------------------------------- board objects (same look as web/app.js)
    private val objPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val objText = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPath = android.graphics.Path()

    fun drawFrame(canvas: Canvas, it: DataItem, dark: Boolean) {
        val d = it.data
        val x = d.optDouble("x").toFloat(); val y = d.optDouble("y").toFloat(); val w = d.optDouble("w").toFloat(); val h = d.optDouble("h").toFloat()
        objPaint.style = Paint.Style.FILL; objPaint.color = d.optInt("c", -1)
        canvas.drawRect(x, y, x + w, y + h, objPaint)
        objPaint.style = Paint.Style.STROKE; objPaint.strokeWidth = 2f; objPaint.color = if (dark) 0x40FFFFFF else 0x29000000
        canvas.drawRect(x, y, x + w, y + h, objPaint)
        objText.textSize = 26f; objText.typeface = Typeface.DEFAULT_BOLD; objText.color = if (dark) 0xCCFFFFFF.toInt() else 0xBF282C34.toInt()
        canvas.drawText(d.optString("v", "Frame").take(80), x + 2f, y - 14f, objText)
    }

    private fun boxOf(item: PageItem): RectF = when (item) {
        is StickyItem -> RectF(item.x, item.y, item.x + item.w, item.y + item.h)
        is DataItem -> if (item.kind == "frame") RectF(item.bounds).apply { top += 44f } else item.bounds
        else -> item.bounds
    }

    fun drawConnector(canvas: Canvas, it: DataItem, byId: Map<Long, PageItem>) {
        val d = it.data
        fun end(k: String): Pair<RectF?, PointF> {
            val o = d.optJSONObject(k) ?: org.json.JSONObject()
            val target = o.optString("id").toLongOrNull()?.let { byId[it] }?.takeIf { it !is DataItem || it.kind != "conn" }
            return (target?.let(::boxOf)) to PointF(o.optDouble("x").toFloat(), o.optDouble("y").toFloat())
        }
        val (ba, pa) = end("a"); val (bb, pb) = end("b")
        val ac = ba?.let { PointF(it.centerX(), it.centerY()) } ?: pa
        val bc = bb?.let { PointF(it.centerX(), it.centerY()) } ?: pb
        fun clip(b: RectF?, c: PointF, t: PointF): PointF {
            b ?: return c
            val dx = t.x - c.x; val dy = t.y - c.y
            if (kotlin.math.abs(dx) < 1e-4f && kotlin.math.abs(dy) < 1e-4f) return c
            val hw = b.width() / 2 + 8f; val hh = b.height() / 2 + 8f
            val k = minOf(if (kotlin.math.abs(dx) > 1e-4f) hw / kotlin.math.abs(dx) else Float.MAX_VALUE,
                if (kotlin.math.abs(dy) > 1e-4f) hh / kotlin.math.abs(dy) else Float.MAX_VALUE, 1f)
            return PointF(c.x + dx * k, c.y + dy * k)
        }
        val a = clip(ba, ac, bc); val b = clip(bb, bc, ac)
        val s = d.optDouble("s", 3.0).toFloat(); val arrows = d.optInt("ar", 1)
        objPaint.color = d.optInt("c", 0xFF5F6368.toInt()); objPaint.style = Paint.Style.STROKE; objPaint.strokeWidth = s
        objPaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(a.x, a.y, b.x, b.y, objPaint)
        objPaint.style = Paint.Style.FILL
        val len = maxOf(14f, s * 5f)
        fun head(p: PointF, ang: Double) {
            arrowPath.rewind(); arrowPath.moveTo(p.x, p.y)
            arrowPath.lineTo((p.x - len * kotlin.math.cos(ang - 0.4)).toFloat(), (p.y - len * kotlin.math.sin(ang - 0.4)).toFloat())
            arrowPath.lineTo((p.x - len * kotlin.math.cos(ang + 0.4)).toFloat(), (p.y - len * kotlin.math.sin(ang + 0.4)).toFloat())
            arrowPath.close(); canvas.drawPath(arrowPath, objPaint)
        }
        val ang = kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
        if (arrows != 0) head(b, ang)
        if (arrows == 2) head(a, ang + Math.PI)
    }

    fun drawEmoji(canvas: Canvas, it: DataItem) {
        val d = it.data; val s = d.optDouble("s", 64.0).toFloat()
        objText.textSize = s; objText.typeface = Typeface.DEFAULT; objText.color = 0xFF000000.toInt()
        objText.textAlign = Paint.Align.CENTER
        canvas.drawText(d.optString("e", "👍"), d.optDouble("x").toFloat(), d.optDouble("y").toFloat() + s * 0.35f, objText)
        objText.textAlign = Paint.Align.LEFT
    }

    private val linkType = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun drawPageLink(canvas: Canvas, it: DataItem, dark: Boolean) {
        val b = it.bounds; val h = b.height()
        objPaint.style = Paint.Style.FILL; objPaint.color = if (dark) 0xFF2B3A67.toInt() else 0xFFE4EBFF.toInt()
        canvas.drawRoundRect(b, h / 2f, h / 2f, objPaint)
        objText.textSize = h * 0.46f; objText.typeface = linkType; objText.color = if (dark) 0xFFC5D3FF.toInt() else 0xFF2450C8.toInt()
        canvas.save()
        canvas.clipRect(b.left, b.top, b.right - h * 0.3f, b.bottom)
        canvas.drawText("→ " + it.data.optString("v"), b.left + h * 0.42f, b.centerY() + h * 0.17f, objText)
        canvas.restore()
    }

    fun drawComment(canvas: Canvas, it: DataItem) {
        val d = it.data; val x = d.optDouble("x").toFloat(); val y = d.optDouble("y").toFloat()
        val done = d.optBoolean("done")
        objPaint.style = Paint.Style.FILL; objPaint.color = d.optInt("c", 0xFF2F6BFF.toInt()); objPaint.alpha = if (done) 115 else 255
        canvas.drawCircle(x + 22f, y - 22f, 22f, objPaint)
        canvas.drawRect(x, y - 22f, x + 22f, y, objPaint)
        objText.textSize = 20f; objText.typeface = Typeface.DEFAULT_BOLD; objText.color = 0xFFFFFFFF.toInt(); objText.textAlign = Paint.Align.CENTER
        canvas.drawText(if (done) "✓" else d.optString("by", "?").take(1).uppercase(), x + 22f, y - 14f, objText)
        val replies = d.optJSONArray("r")?.length() ?: 0
        if (replies > 0) {
            objPaint.color = 0xFFD93025.toInt(); objPaint.alpha = 255
            canvas.drawCircle(x + 42f, y - 42f, 11f, objPaint)
            objText.textSize = 13f; canvas.drawText(replies.toString(), x + 42f, y - 37.5f, objText)
        }
        objText.textAlign = Paint.Align.LEFT; objPaint.alpha = 255
    }

    fun drawInk(canvas: Canvas, item: InkItem, pageToScreen: Matrix) {
        // The renderer needs an affine transform without perspective; ours always is.
        strokes.draw(canvas, item.stroke, pageToScreen)
    }

    private val stickyFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stickyShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1A000000 }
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
        val sig = arrayOf<Any>(item.text, item.w, item.h, item.fontSize, item.color, item.font).contentHashCode()
        stickyLayouts[item.id]?.let { (s, l) -> if (s == sig) return l }
        val width = (item.w - pad * 2).toInt().coerceAtLeast(10)
        val maxH = item.h - pad * 2
        // Each cached StaticLayout holds a live reference to its TextPaint, so give it its own instance.
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (PaperColors.isDark(item.color)) 0xFFFFFFFF.toInt() else 0xFF1D1F24.toInt()
            typeface = Fonts.typeface(item.font)
        }
        var size = item.fontSize.coerceAtLeast(8f)
        var layout: StaticLayout
        while (true) {
            paint.textSize = size
            layout = StaticLayout.Builder.obtain(item.text, 0, item.text.length, paint, width)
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
        val w = item.width.toInt().coerceAtLeast(20)
        layouts[key]?.let { c ->
            if (c.text == item.text && c.size == item.fontSize && c.width == w && c.color == item.color && c.bold == item.bold && c.font == item.font) {
                item.measuredHeight = c.layout.height.toFloat()
                return c.layout
            }
        }
        // StaticLayout draws using the TextPaint reference passed at build time; never share it across items.
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = item.fontSize
            // Black text on dark paper would vanish: flip pure black to white there.
            color = if (darkPaper && item.color == 0xFF000000.toInt()) 0xFFFFFFFF.toInt() else item.color
            typeface = Fonts.typeface(item.font, item.bold)
        }
        val l = StaticLayout.Builder.obtain(item.text, 0, item.text.length, paint, w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.15f)
            .build()
        item.measuredHeight = l.height.toFloat()
        if (layouts.size > 400) layouts.clear()
        layouts[key] = CachedLayout(item.text, item.fontSize, w, item.color, item.bold, item.font, l)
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
