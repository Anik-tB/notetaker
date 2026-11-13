package com.anik.notetaker.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Scanner "looks", the same as the web app's scanner: Magic (paper turns white, ink stays crisp,
 * colours kept), Original, Grayscale, B&W document. The camera scanner already finds the paper
 * and straightens it; this cleans it up like CamScanner.
 */
object ScanLook {
    val all = listOf("magic" to "✨ Magic", "orig" to "Original", "gray" to "Grayscale", "bw" to "B&W document")

    fun decode(context: Context, uri: Uri, maxDim: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val k = min(1f, maxDim.toFloat() / max(b.width, b.height))
        if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true).also { if (it !== b) b.recycle() } else b
    }.getOrNull()

    /** Returns a new bitmap with [kind] applied (or [src] itself for "orig"). */
    fun apply(src: Bitmap, kind: String): Bitmap {
        if (kind == "orig") return src
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val lum = FloatArray(n)
        for (i in 0 until n) {
            val c = px[i]
            lum[i] = ((c shr 16) and 255) * 0.299f + ((c shr 8) and 255) * 0.587f + (c and 255) * 0.114f
        }
        if (kind == "gray") {
            val hist = IntArray(256)
            for (v in lum) hist[v.toInt().coerceIn(0, 255)]++
            var lo = 0; var hi = 255; var acc = 0
            for (v in 0..255) { acc += hist[v]; if (acc > n * 0.01) { lo = v; break } }
            acc = 0
            for (v in 255 downTo 0) { acc += hist[v]; if (acc > n * 0.03) { hi = v; break } }
            val k = 255f / max(1, hi - lo)
            for (i in 0 until n) { val v = ((lum[i] - lo) * k).toInt().coerceIn(0, 255); px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        } else {
            // Paper brightness around each pixel: box blur through an integral image (~1/24 of the page).
            val r = max(8, max(w, h) / 24)
            val integ = DoubleArray((w + 1) * (h + 1))
            for (y in 0 until h) {
                var row = 0.0
                for (x in 0 until w) { row += lum[y * w + x]; integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + row }
            }
            for (y in 0 until h) {
                val ya = max(0, y - r); val yb = min(h, y + r + 1)
                for (x in 0 until w) {
                    val xa = max(0, x - r); val xb = min(w, x + r + 1)
                    val mean = (integ[yb * (w + 1) + xb] - integ[ya * (w + 1) + xb] - integ[yb * (w + 1) + xa] + integ[ya * (w + 1) + xa]) / ((yb - ya) * (xb - xa))
                    val bg = max(mean.toFloat(), 40f)
                    val i = y * w + x
                    if (kind == "bw") {
                        val t = lum[i] / bg
                        val v = when { t > 0.86f -> 255; t < 0.7f -> 0; else -> ((t - 0.7f) / 0.16f * 255).toInt() }
                        px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    } else {
                        val c = px[i]
                        fun ch(s: Int): Int {
                            var v = ((c shr s) and 255) / bg * 255f * 1.04f
                            v = if (v > 245f) 255f else if (v < 128f) v * v / 128f * 0.92f else v
                            return v.toInt().coerceIn(0, 255)
                        }
                        px[i] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
                    }
                }
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Applies [kind] to every page and writes JPEGs to the cache; returns their file URIs. */
    suspend fun process(context: Context, uris: List<Uri>, kind: String, progress: (Int, Int) -> Unit = { _, _ -> }): List<Uri> =
        withContext(Dispatchers.Default) {
            if (kind == "orig") return@withContext uris
            val dir = File(context.cacheDir, "scans").apply { deleteRecursively(); mkdirs() }
            uris.mapIndexedNotNull { i, u ->
                progress(i + 1, uris.size)
                val src = decode(context, u, 2600) ?: return@mapIndexedNotNull null
                val out = apply(src, kind)
                val f = File(dir, "scan_${System.currentTimeMillis()}_$i.jpg")
                f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                if (out !== src) out.recycle()
                src.recycle()
                Uri.fromFile(f)
            }
        }
}

/**
 * After the camera scanner: pick the look (with a live preview of page 1), then what to do.
 * [onDone] gets the cleaned pages and whether to also make a PDF.
 */
@Composable
fun ScanReviewDialog(uris: List<Uri>, saveLabel: String, allowPdf: Boolean, onDismiss: () -> Unit, onDone: (List<Uri>, pdf: Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var look by remember { mutableStateOf("magic") }
    var working by remember { mutableStateOf<String?>(null) }
    val source by produceState<Bitmap?>(null, uris) { value = withContext(Dispatchers.IO) { ScanLook.decode(context, uris.first(), 900) } }
    val preview by produceState<Bitmap?>(null, source, look) {
        val s = source ?: return@produceState
        value = withContext(Dispatchers.Default) { ScanLook.apply(s, look) }
    }
    fun finish(pdf: Boolean) {
        working = "Cleaning up…"
        scope.launch {
            val out = ScanLook.process(context, uris, look) { i, n -> working = "Cleaning up page $i of $n…" }
            working = null
            onDone(out, pdf)
        }
    }
    AlertDialog(
        onDismissRequest = { if (working == null) onDismiss() },
        title = { Text("Scan · ${uris.size} page" + if (uris.size == 1) "" else "s") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    val p = preview
                    if (p != null) Image(p.asImageBitmap(), "Preview", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(320.dp).padding(8.dp))
                    else CircularProgressIndicator()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScanLook.all.forEach { (k, label) -> FilterChip(selected = look == k, onClick = { look = k }, label = { Text(label) }) }
                }
                working?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    ?: Text("The look is applied to every page.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Row {
                if (allowPdf) TextButton(onClick = { finish(true) }, enabled = working == null) { Text("Save + share PDF") }
                TextButton(onClick = { finish(false) }, enabled = working == null) { Text(saveLabel) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = working == null) { Text("Cancel") } },
    )
}
