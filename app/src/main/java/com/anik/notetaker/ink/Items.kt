package com.anik.notetaker.ink

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import androidx.ink.brush.Brush
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.SelfOverlap
import androidx.ink.brush.StockBrushes
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import androidx.ink.strokes.Stroke
import java.util.concurrent.atomic.AtomicLong

/** The pen types offered in the toolbar. The ordinal is persisted, so only append. */
enum class PenKind(val label: String, val defaultSize: Float, val minSize: Float, val maxSize: Float) {
    FOUNTAIN("Fountain pen", 5f, 1f, 30f),
    BALLPOINT("Ballpoint", 4f, 1f, 30f),
    PENCIL("Pencil", 4f, 1f, 24f),
    MARKER("Marker", 14f, 4f, 60f),
    HIGHLIGHTER("Highlighter", 28f, 8f, 80f),
    DASHED("Dashed", 4f, 1f, 20f);

    val isHighlighter get() = this == HIGHLIGHTER

    fun family(): BrushFamily = when (this) {
        FOUNTAIN -> StockBrushes.pressurePen()
        BALLPOINT -> StockBrushes.marker()
        PENCIL -> StockBrushes.pressurePen()
        MARKER -> StockBrushes.marker()
        HIGHLIGHTER -> StockBrushes.highlighter(SelfOverlap.DISCARD)
        DASHED -> StockBrushes.dashedLine()
    }

    /** Colour actually painted: highlighter is translucent, pencil a little soft. */
    fun paintColor(color: Int): Int = when (this) {
        HIGHLIGHTER -> (color and 0x00FFFFFF) or (0x66 shl 24)
        PENCIL -> (color and 0x00FFFFFF) or (0xC8 shl 24)
        else -> color or (0xFF shl 24)
    }

    fun brush(color: Int, size: Float): Brush =
        Brush.createWithColorIntArgb(family(), paintColor(color), size, BRUSH_EPSILON)

    companion object {
        const val BRUSH_EPSILON = 0.08f
        fun of(ordinal: Int) = entries.getOrElse(ordinal) { FOUNTAIN }
    }
}

// Random low digits: a collaborator creating something in the same millisecond won't get the same id.
private val idSource = AtomicLong(System.currentTimeMillis() * 1000 + (0 until 1000).random())

/** Monotonic ids: list order by id == z-order, so undo can re-insert items where they were. */
fun newItemId(): Long = idSource.incrementAndGet()

sealed class PageItem {
    abstract val id: Long
    abstract val bounds: RectF

    /** Returns a copy moved/scaled by [m] (page coordinates), with a fresh id unless [keepId]. */
    abstract fun transformed(m: Matrix, keepId: Boolean = false): PageItem
}

class InkItem(
    override val id: Long,
    val kind: PenKind,
    /** Original (un-translucent) colour, so recolouring keeps highlighter alpha. */
    val color: Int,
    val stroke: Stroke,
) : PageItem() {
    override val bounds: RectF by lazy {
        val box = stroke.shape.computeBoundingBox()
        if (box == null) RectF() else RectF(box.xMin, box.yMin, box.xMax, box.yMax)
    }

    val size: Float get() = stroke.brush.size

    override fun transformed(m: Matrix, keepId: Boolean): PageItem {
        val scale = matrixScale(m)
        val pts = FloatArray(2)
        val input = StrokeInput()
        val out = MutableStrokeInputBatch()
        val batch = stroke.inputs
        for (i in 0 until batch.size) {
            batch.populate(i, input)
            pts[0] = input.x; pts[1] = input.y
            m.mapPoints(pts)
            out.add(
                input.toolType, pts[0], pts[1], input.elapsedTimeMillis,
                input.strokeUnitLengthCm, input.pressure, input.tiltRadians, input.orientationRadians,
            )
        }
        val brush = kind.brush(color, (size * scale).coerceIn(0.5f, 400f))
        return InkItem(if (keepId) id else newItemId(), kind, color, Stroke(brush, out))
    }

    fun recolored(newColor: Int): InkItem =
        InkItem(newItemId(), kind, newColor, stroke.copy(kind.brush(newColor, size)))

    companion object {
        fun create(kind: PenKind, color: Int, size: Float, inputs: StrokeInputBatch, id: Long = newItemId()) =
            InkItem(id, kind, color, Stroke(kind.brush(color, size), inputs))
    }
}

class TextItem(
    override val id: Long,
    val x: Float,
    val y: Float,
    val width: Float,
    val text: String,
    val fontSize: Float,
    val color: Int,
    val bold: Boolean = false,
    /** [Fonts.HAND] = Excalifont (Excalidraw's hand-drawn font), [Fonts.SANS] = clean. Web key "f". */
    val font: Int = Fonts.SANS,
) : PageItem() {
    /** Height is measured when laid out; cached here by the renderer. */
    @Volatile var measuredHeight: Float = fontSize * 1.4f

    override val bounds: RectF get() = RectF(x, y, x + width, y + measuredHeight)

    override fun transformed(m: Matrix, keepId: Boolean): PageItem {
        val pts = floatArrayOf(x, y)
        m.mapPoints(pts)
        val s = matrixScale(m)
        return TextItem(
            if (keepId) id else newItemId(), pts[0], pts[1], width * s, text,
            (fontSize * s).coerceIn(6f, 400f), color, bold, font,
        )
    }

    fun copy(
        text: String = this.text, fontSize: Float = this.fontSize, color: Int = this.color,
        bold: Boolean = this.bold, width: Float = this.width, font: Int = this.font,
        id: Long = this.id,
    ) = TextItem(id, x, y, width, text, fontSize, color, bold, font)
}

class ImageItem(
    override val id: Long,
    /** File name inside the notebook's images folder. */
    val file: String,
    val rect: RectF,
) : PageItem() {
    @Volatile var bitmap: Bitmap? = null

    override val bounds: RectF get() = RectF(rect)

    override fun transformed(m: Matrix, keepId: Boolean): PageItem {
        val r = RectF(rect)
        m.mapRect(r)
        return ImageItem(if (keepId) id else newItemId(), file, r).also { it.bitmap = bitmap }
    }
}

/** A sticky note: a coloured square with centred text that shrinks to fit (same as the web app). */
class StickyItem(
    override val id: Long,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val color: Int,
    /** Largest font size; the text shrinks below this when it doesn't fit. */
    val fontSize: Float,
    val text: String,
    val font: Int = Fonts.SANS,
) : PageItem() {
    override val bounds: RectF get() = RectF(x, y, x + w, y + h + 6f)

    override fun transformed(m: Matrix, keepId: Boolean): PageItem {
        val pts = floatArrayOf(x, y)
        m.mapPoints(pts)
        val s = matrixScale(m)
        return StickyItem(if (keepId) id else newItemId(), pts[0], pts[1], (w * s).coerceAtLeast(40f), (h * s).coerceAtLeast(40f),
            color, (fontSize * s).coerceIn(8f, 400f), text, font)
    }

    fun copy(text: String = this.text, color: Int = this.color, font: Int = this.font) = StickyItem(id, x, y, w, h, color, fontSize, text, font)

    companion object {
        val COLORS = intArrayOf(
            0xFFFFF176.toInt(), 0xFFFFCC80.toInt(), 0xFFF8BBD0.toInt(), 0xFFC5E1A5.toInt(),
            0xFFB3E5FC.toInt(), 0xFFD1C4E9.toInt(), 0xFFFFFFFF.toInt(), 0xFF424242.toInt(),
        )
    }
}

/**
 * Board objects made on the web (connector, frame, comment, emoji, page link), kept as their JSON
 * (collab/Wire.kt format) so the pad shows, moves, saves and syncs them unchanged.
 */
class DataItem(override val id: Long, val data: org.json.JSONObject) : PageItem() {
    val kind: String = data.optString("t")
    private fun f(k: String, d: Double = 0.0) = data.optDouble(k, d).toFloat()

    override val bounds: RectF
        get() = when (kind) {
            "frame" -> RectF(f("x"), f("y") - 44f, f("x") + f("w"), f("y") + f("h"))
            "plink" -> RectF(f("x"), f("y"), f("x") + f("w"), f("y") + f("h"))
            "cmt" -> RectF(f("x"), f("y") - 44f, f("x") + 44f, f("y"))
            "emo" -> f("s", 64.0).let { s -> RectF(f("x") - s / 2, f("y") - s / 2, f("x") + s / 2, f("y") + s / 2) }
            else -> RectF() // connectors are drawn from the items they join (see ItemRenderer)
        }

    override fun transformed(m: Matrix, keepId: Boolean): PageItem {
        val d = org.json.JSONObject(data.toString())
        val s = matrixScale(m)
        fun move(o: org.json.JSONObject) {
            val p = floatArrayOf(o.optDouble("x").toFloat(), o.optDouble("y").toFloat())
            m.mapPoints(p); o.put("x", p[0].toDouble()); o.put("y", p[1].toDouble())
        }
        when (kind) {
            "conn" -> { d.optJSONObject("a")?.let(::move); d.optJSONObject("b")?.let(::move) }
            else -> {
                move(d)
                if (kind == "frame" || kind == "plink") { d.put("w", (f("w") * s).toDouble()); d.put("h", (f("h") * s).toDouble()) }
                if (kind == "emo") d.put("s", (f("s", 64.0) * s).toDouble())
            }
        }
        return DataItem(if (keepId) id else newItemId(), d)
    }

    companion object {
        val KINDS = setOf("conn", "frame", "cmt", "emo", "plink")
    }
}

fun matrixScale(m: Matrix): Float {
    val v = FloatArray(9)
    m.getValues(v)
    return kotlin.math.sqrt(v[Matrix.MSCALE_X] * v[Matrix.MSCALE_X] + v[Matrix.MSKEW_Y] * v[Matrix.MSKEW_Y])
}
