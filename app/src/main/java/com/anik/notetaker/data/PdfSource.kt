package com.anik.notetaker.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Renders PDF pages to bitmaps. PdfRenderer is single-threaded, so every call runs on one
 * dedicated thread. Rendered bitmaps are cached by (file, page, width).
 */
object PdfSource {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val pdfThread = Dispatchers.IO.limitedParallelism(1)

    private val renderers = LinkedHashMap<String, Pair<ParcelFileDescriptor, PdfRenderer>>()

    // ~96 MB of page bitmaps max to keep native/bitmap heap bounded alongside active ink & ML models.
    private val cache = object : LruCache<String, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun trimCache(level: Int) {
        com.anik.notetaker.trimLruCache(cache, level, 32 * 1024 * 1024)
    }

    suspend fun trimMemory(level: Int) {
        trimCache(level)
        if (com.anik.notetaker.isSevereMemoryTrim(level)) {
            withContext(pdfThread) {
                for (entry in renderers.values) {
                    runCatching { entry.second.close(); entry.first.close() }
                }
                renderers.clear()
            }
        }
    }

    private fun renderer(file: File): PdfRenderer {
        renderers[file.path]?.let { return it.second }
        if (renderers.size >= 4) {
            val eldest = renderers.entries.first()
            runCatching { eldest.value.second.close(); eldest.value.first.close() }
            renderers.remove(eldest.key)
        }
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val r = PdfRenderer(fd)
        renderers[file.path] = fd to r
        return r
    }

    fun cached(file: File, page: Int, widthPx: Int): Bitmap? = cache.get(key(file, page, widthPx))

    /** Best cached bitmap for a page at any resolution (used while a sharper one renders). */
    fun anyCached(file: File, page: Int): Bitmap? {
        val prefix = "${file.path}#$page@"
        return cache.snapshot().entries.filter { it.key.startsWith(prefix) }
            .maxByOrNull { it.value.width }?.value
    }

    private fun key(file: File, page: Int, widthPx: Int) = "${file.path}#$page@$widthPx"

    suspend fun render(file: File, page: Int, widthPx: Int): Bitmap? = withContext(pdfThread) {
        cache.get(key(file, page, widthPx))?.let { return@withContext it }
        runCatching {
            val r = renderer(file)
            if (page !in 0 until r.pageCount) return@runCatching null
            r.openPage(page).use { p ->
                val w = widthPx.coerceIn(64, 4096)
                val h = (w.toFloat() * p.height / p.width).toInt().coerceIn(64, 6000)
                // Android PdfRenderer strictly requires ARGB_8888; RGB_565 throws IllegalArgumentException.
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(key(file, page, widthPx), bmp)
                bmp
            }
        }.onFailure {
            android.util.Log.e("PdfSource", "Error rendering pdf page $page of ${file.name}", it)
        }.getOrNull()
    }

    data class PdfInfo(val pageCount: Int, val sizes: List<Pair<Int, Int>>, val texts: List<String>)

    suspend fun inspect(file: File): PdfInfo = withContext(pdfThread) {
        val r = renderer(file)
        val sizes = ArrayList<Pair<Int, Int>>()
        val texts = ArrayList<String>()
        for (i in 0 until r.pageCount) {
            r.openPage(i).use { p ->
                sizes += p.width to p.height
                texts += runCatching {
                    p.textContents.joinToString(" ") { it.text }
                }.getOrDefault("")
            }
        }
        PdfInfo(r.pageCount, sizes, texts)
    }

    suspend fun outline(file: File, texts: List<String> = emptyList()): List<PdfBookmark> = withContext(pdfThread) {
        PdfOutlineParser.parse(file, texts)
    }

    suspend fun close(file: File) = withContext(pdfThread) {
        renderers.remove(file.path)?.let { runCatching { it.second.close(); it.first.close() } }
        val prefix = "${file.path}#"
        cache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { cache.remove(it) }
    }
}
