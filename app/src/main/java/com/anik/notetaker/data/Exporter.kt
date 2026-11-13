package com.anik.notetaker.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import com.anik.notetaker.ink.EditorSession
import com.anik.notetaker.ink.ItemRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object Exporter {
    private const val PT_PER_UNIT = 72f / 150f // page units are 150 dpi; PDF uses 72 pt/inch

    private fun exportDir(context: Context) = File(context.cacheDir, "exports").apply { mkdirs() }

    private fun safeName(s: String) = s.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().ifBlank { "notes" }.take(80)

    /**
     * Writes the notebook as a PDF. Ink and text stay vector (sharp at any zoom); PDF/image
     * page backgrounds are embedded at 150 dpi (print quality, and much faster than 200).
     */
    suspend fun notebookToPdf(
        context: Context,
        repo: Repository,
        notebook: Notebook,
        pageFilter: Set<Long>? = null,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.Default) {
        val pages = repo.pages(notebook.id).filter { pageFilter == null || it.id in pageFilter }
        val out = File(exportDir(context), safeName(notebook.title) + ".pdf")
        val doc = PdfDocument()
        val session = EditorSession(repo, notebook.id, kotlinx.coroutines.CoroutineScope(Dispatchers.Default))
        val renderer = ItemRenderer()
        try {
            var pdfPageNo = 1
            pages.forEachIndexed { i, page ->
                progress(i + 1, pages.size)
                val items = repo.loadContent(notebook.id, page.id).snapshot()
                val bg = session.backgroundForExport(page, page.width.toInt())
                // Infinite pages: trim the empty paper below the last item, then cut into A4-shaped sheets.
                val usedHeight = if (page.infinite) {
                    val bottom = items.maxOfOrNull { it.bounds.bottom } ?: 0f
                    (bottom + 80f).coerceIn(minOf(page.height, page.width * 1.4142f), page.height)
                } else page.height
                val sliceH = if (page.infinite) page.width * 1.4142f else usedHeight
                val slices = kotlin.math.ceil(usedHeight / sliceH - 0.01f).toInt().coerceAtLeast(1)
                val w = (page.width * PT_PER_UNIT).toInt()
                for (s in 0 until slices) {
                    val hUnits = minOf(sliceH, usedHeight - s * sliceH)
                    val p = doc.startPage(PdfDocument.PageInfo.Builder(w, (hUnits * PT_PER_UNIT).toInt().coerceAtLeast(1), pdfPageNo++).create())
                    p.canvas.translate(0f, -s * sliceH * PT_PER_UNIT)
                    ItemRenderer.renderPage(p.canvas, page, items, bg, PT_PER_UNIT, renderer)
                    doc.finishPage(p)
                }
                kotlinx.coroutines.yield()
            }
            out.outputStream().use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
        out
    }

    /** Renders one page to a PNG at [dpi]. */
    suspend fun pageToPng(context: Context, repo: Repository, notebook: Notebook, page: Page, index: Int, dpi: Int = 200): File =
        withContext(Dispatchers.Default) {
            val items = repo.loadContent(notebook.id, page.id).snapshot()
            val usedHeight = if (page.infinite) {
                ((items.maxOfOrNull { it.bounds.bottom } ?: 0f) + 80f).coerceIn(minOf(page.height, page.width * 1.4142f), page.height)
            } else page.height
            // Keep very long pages under ~16k px tall so the bitmap fits in memory.
            val scale = minOf(dpi / 150f, 16000f / usedHeight)
            val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (usedHeight * scale).toInt(), Bitmap.Config.ARGB_8888)
            val session = EditorSession(repo, notebook.id, kotlinx.coroutines.CoroutineScope(Dispatchers.Default))
            val bg = session.backgroundForExport(page, bmp.width)
            ItemRenderer.renderPage(Canvas(bmp), page, items, bg, scale)
            val out = File(exportDir(context), "${safeName(notebook.title)}-p${index + 1}.png")
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            out
        }

    fun share(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    suspend fun copyTo(context: Context, file: File, target: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(target)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
    }

    // ------------------------------------------------------------------ backup / restore

    /**
     * Zips the database and every notebook folder. Pick Google Drive in the save dialog to keep
     * an off-device copy.
     */
    suspend fun backup(context: Context, repo: Repository, target: Uri) = withContext(Dispatchers.IO) {
        repo.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
        context.contentResolver.openOutputStream(target)!!.use { os -> zipAll(context, os) }
    }

    private fun zipAll(context: Context, os: OutputStream) {
        ZipOutputStream(os.buffered()).use { zip ->
            val dbFile = context.getDatabasePath(NoteDatabase.NAME)
            zip.putNextEntry(ZipEntry("db/${NoteDatabase.NAME}"))
            FileInputStream(dbFile).use { it.copyTo(zip) }
            zip.closeEntry()
            val root = File(context.filesDir, "notebooks")
            root.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { f ->
                zip.putNextEntry(ZipEntry("notebooks/" + f.relativeTo(root).path))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Restores a backup made by [backup]. The current library is kept in a safety zip first.
     * The app must restart afterwards (the caller does that).
     */
    suspend fun restore(context: Context, repo: Repository, source: Uri) = withContext(Dispatchers.IO) {
        // Validate before touching anything.
        val staging = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        var hasDb = false
        context.contentResolver.openInputStream(source)!!.use { input ->
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val f = File(staging, e.name).canonicalFile
                    require(f.path.startsWith(staging.canonicalPath)) { "Bad backup entry" }
                    if (e.isDirectory) { f.mkdirs(); continue }
                    f.parentFile?.mkdirs()
                    f.outputStream().use { zip.copyTo(it) }
                    if (e.name == "db/${NoteDatabase.NAME}") hasDb = true
                }
            }
        }
        require(hasDb) { "This file is not a NoteTaker backup" }

        // Safety copy of the current state.
        File(context.filesDir, "before-restore.zip").outputStream().use { zipAll(context, it) }

        repo.db.close()
        val dbFile = context.getDatabasePath(NoteDatabase.NAME)
        File(dbFile.path + "-wal").delete()
        File(dbFile.path + "-shm").delete()
        File(staging, "db/${NoteDatabase.NAME}").copyTo(dbFile, overwrite = true)
        val root = File(context.filesDir, "notebooks")
        root.deleteRecursively()
        File(staging, "notebooks").takeIf { it.exists() }?.copyRecursively(root, overwrite = true)
        root.mkdirs()
        staging.deleteRecursively()
    }
}
