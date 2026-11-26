package com.anik.notetaker.collab

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import com.anik.notetaker.ink.DataItem
import com.anik.notetaker.ink.Fonts
import com.anik.notetaker.ink.ImageItem
import com.anik.notetaker.ink.InkItem
import com.anik.notetaker.ink.PageItem
import com.anik.notetaker.ink.PenKind
import com.anik.notetaker.ink.StickyItem
import com.anik.notetaker.ink.TextItem
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * JSON form of page items, shared with the web app (web/app.js: encodeItem/decodeItem).
 *  ink:  {"t":"ink","k":penKindOrdinal,"c":argb,"s":size,"p":[x,y,pressure,timeMs, ...]}
 *  text: {"t":"text","x","y","w","s":fontSize,"c":argb,"b":bold,"v":text}
 *  img:  {"t":"img","u":publicUrl,"x0","y0","x1","y1"}  (file uploaded to the nt-files bucket)
 */
object Wire {

    fun syncable(item: PageItem) = item is InkItem || item is TextItem || item is ImageItem || item is StickyItem || item is DataItem

    /** [imageUrl] gives the uploaded URL of an image item (null = not uploaded yet → not encodable). */
    fun encode(item: PageItem, imageUrl: (ImageItem) -> String? = { null }): JSONObject? = when (item) {
        is ImageItem -> imageUrl(item)?.let { url ->
            JSONObject().put("t", "img").put("u", url)
                .put("x0", r1(item.rect.left)).put("y0", r1(item.rect.top))
                .put("x1", r1(item.rect.right)).put("y1", r1(item.rect.bottom))
        }
        is DataItem -> JSONObject(item.data.toString())
        is StickyItem -> JSONObject().put("t", "sticky")
            .put("x", r1(item.x)).put("y", r1(item.y)).put("w", r1(item.w)).put("h", r1(item.h))
            .put("c", item.color).put("s", r1(item.fontSize)).put("v", item.text)
            .apply { if (item.font != Fonts.SANS) put("f", item.font) }
        is InkItem -> JSONObject().apply {
            put("t", "ink")
            put("k", item.kind.ordinal)
            put("c", item.color)
            put("s", r2(item.size))
            val batch = item.stroke.inputs
            val input = StrokeInput()
            val arr = JSONArray()
            for (i in 0 until batch.size) {
                batch.populate(i, input)
                arr.put(r1(input.x)); arr.put(r1(input.y))
                arr.put(if (input.pressure < 0f) 0.5 else r2(input.pressure))
                arr.put(input.elapsedTimeMillis)
            }
            put("p", arr)
        }
        is TextItem -> JSONObject().apply {
            put("t", "text")
            put("x", r1(item.x)); put("y", r1(item.y)); put("w", r1(item.width))
            put("s", r1(item.fontSize)); put("c", item.color); put("b", item.bold)
            put("v", item.text)
            if (item.font != Fonts.SANS) put("f", item.font)
        }
        else -> null
    }

    /** [imageFile] maps an image URL to the already-downloaded local file name. */
    fun decode(id: Long, data: JSONObject, imageFile: (String) -> String? = { null }): PageItem? = runCatching {
        when (data.optString("t")) {
            "img" -> imageFile(data.optString("u"))?.let { name ->
                val x0 = data.optDouble("x0").toFloat(); val y0 = data.optDouble("y0").toFloat()
                val x1 = data.optDouble("x1").toFloat(); val y1 = data.optDouble("y1").toFloat()
                ImageItem(id, name, android.graphics.RectF(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)))
            }
            in DataItem.KINDS -> DataItem(id, JSONObject(data.toString()))
            "sticky" -> StickyItem(
                id, data.optDouble("x").toFloat(), data.optDouble("y").toFloat(),
                data.optDouble("w", 150.0).toFloat().coerceAtLeast(40f), data.optDouble("h", 150.0).toFloat().coerceAtLeast(40f),
                data.optInt("c", StickyItem.COLORS[0]), data.optDouble("s", 20.0).toFloat().coerceIn(8f, 400f), data.optString("v"),
                data.optInt("f", Fonts.SANS),
            )
            "ink" -> {
                val p = data.getJSONArray("p")
                val n = p.length() / 4
                if (n == 0) return null
                val batch = MutableStrokeInputBatch()
                var lastT = 0L
                for (i in 0 until n) {
                    val rawT = p.optDouble(i * 4 + 3, 0.0).toLong()
                    val t = if (i == 0) maxOf(0L, rawT) else maxOf(lastT + 1L, rawT)
                    lastT = t
                    batch.add(
                        InputToolType.STYLUS,
                        p.getDouble(i * 4).toFloat(), p.getDouble(i * 4 + 1).toFloat(), t,
                        pressure = p.getDouble(i * 4 + 2).toFloat().coerceIn(0f, 1f),
                    )
                }
                InkItem.create(PenKind.of(data.optInt("k")), data.optInt("c", 0xFF111111.toInt()),
                    data.optDouble("s", 4.0).toFloat().coerceIn(0.5f, 400f), batch, id)
            }
            "text" -> TextItem(
                id = id,
                x = data.optDouble("x").toFloat(), y = data.optDouble("y").toFloat(),
                width = data.optDouble("w", 400.0).toFloat().coerceAtLeast(20f),
                text = data.optString("v"),
                fontSize = data.optDouble("s", 26.0).toFloat().coerceIn(6f, 400f),
                color = data.optInt("c", 0xFF111111.toInt()),
                bold = data.optBoolean("b"),
                font = data.optInt("f", Fonts.SANS),
            )
            else -> null
        }
    }.getOrNull()

    private fun r1(v: Float) = (v * 10f).roundToInt() / 10.0
    private fun r2(v: Float) = (v * 100f).roundToInt() / 100.0
}
