package com.anik.notetaker.collab

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import com.anik.notetaker.ink.InkItem
import com.anik.notetaker.ink.PageItem
import com.anik.notetaker.ink.PenKind
import com.anik.notetaker.ink.TextItem
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * JSON form of page items, shared with the web app (web/app.js: encodeItem/decodeItem).
 *  ink:  {"t":"ink","k":penKindOrdinal,"c":argb,"s":size,"p":[x,y,pressure,timeMs, ...]}
 *  text: {"t":"text","x","y","w","s":fontSize,"c":argb,"b":bold,"v":text}
 * Images aren't synced (their files stay on the device).
 */
object Wire {

    fun syncable(item: PageItem) = item is InkItem || item is TextItem

    fun encode(item: PageItem): JSONObject? = when (item) {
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
        }
        else -> null
    }

    fun decode(id: Long, data: JSONObject): PageItem? = runCatching {
        when (data.optString("t")) {
            "ink" -> {
                val p = data.getJSONArray("p")
                val n = p.length() / 4
                if (n == 0) return null
                val batch = MutableStrokeInputBatch()
                var lastT = 0L
                for (i in 0 until n) {
                    val t = maxOf(lastT, p.getLong(i * 4 + 3))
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
            )
            else -> null
        }
    }.getOrNull()

    private fun r1(v: Float) = (v * 10f).roundToInt() / 10.0
    private fun r2(v: Float) = (v * 100f).roundToInt() / 100.0
}
