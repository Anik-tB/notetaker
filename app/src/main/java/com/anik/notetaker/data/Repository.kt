package com.anik.notetaker.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import com.anik.notetaker.ink.ImageItem
import com.anik.notetaker.ink.PageContent
import com.anik.notetaker.ink.PageItem
import com.anik.notetaker.ink.TextItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class Repository(private val context: Context, val db: NoteDatabase) {
    val dao = db.dao()

    val root: File = File(context.filesDir, "notebooks").apply { mkdirs() }

    /**
     * One lock per page: a load waits for any save of the same page still in flight without
     * blocking unrelated pages or thumbnail renders in the same notebook.
     */
    private val locks = HashMap<Long, kotlinx.coroutines.sync.Mutex>()
    private fun lock(pageId: Long) = synchronized(locks) { locks.getOrPut(pageId) { kotlinx.coroutines.sync.Mutex() } }

    /** Shared cache for decoded ImageItem bitmaps across pages and reloads (keyed by notebook, file, maxDim). */
    private val imageCache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun trimMemory(level: Int) {
        com.anik.notetaker.trimLruCache(imageCache, level, 16 * 1024 * 1024)
    }

    fun notebookDir(id: Long) = File(root, id.toString())
    fun pageFile(notebookId: Long, pageId: Long) = File(notebookDir(notebookId), "pages/$pageId.ink")
    fun imagesDir(notebookId: Long) = File(notebookDir(notebookId), "images").apply { mkdirs() }
    fun imageFile(notebookId: Long, name: String) = File(imagesDir(notebookId), name)
    fun thumbFile(notebookId: Long) = File(notebookDir(notebookId), "thumb.png")
    fun pdfFile(notebookId: Long, name: String) = File(notebookDir(notebookId), name)

    // ------------------------------------------------------------------ queries

    fun notebooks(): Flow<List<Notebook>> = dao.notebooks()
    fun trashed(): Flow<List<Notebook>> = dao.trashedNotebooks()
    fun folders(): Flow<List<Folder>> = dao.folders()
    fun pagesFlow(notebookId: Long) = dao.pagesFlow(notebookId)
    fun pageCounts() = dao.pageCounts()
    fun notebooksWithDocuments() = dao.notebooksWithDocuments()

    suspend fun setBookmarked(page: Page, on: Boolean) = dao.setBookmarked(page.id, on)
    suspend fun setLocked(nb: Notebook, locked: Boolean) = dao.updateNotebook(nb.copy(locked = locked))

    /** Blank infinite notebook, ready to write in (the "Quick note" action). */
    suspend fun createQuickNote(folderId: Long?): Long {
        val title = "Quick note · " + java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        return createNotebook(title, folderId, CoverColors.all[5], Template.BLANK, PaperColors.WHITE, PageSizes.all.first { it.infinite })
    }

    suspend fun search(raw: String): List<SearchHit> {
        // Prefix-match every word; strip FTS operators so user text can't break the query.
        val words = raw.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val q = words.joinToString(" ") { "$it*" }
        return runCatching { dao.search(q) }.getOrDefault(emptyList())
    }

    // ------------------------------------------------------------------ notebooks

    suspend fun createNotebook(
        title: String,
        folderId: Long?,
        cover: Int,
        template: Template,
        paper: Int,
        size: PageSizes.Size,
        pages: Int = 1,
    ): Long {
        val id = dao.insertNotebook(
            Notebook(
                title = title.ifBlank { "Notes · " + java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date()) },
                folderId = folderId, coverColor = cover,
                defaultTemplate = template.name, defaultPaper = paper,
                pageWidth = size.width, pageHeight = size.height, infinite = size.infinite,
            )
        )
        notebookDir(id).mkdirs()
        dao.insertPages((0 until pages).map {
            Page(notebookId = id, position = it, template = template.name, paperColor = paper,
                width = size.width, height = size.height, infinite = size.infinite)
        })
        return id
    }

    suspend fun renameNotebook(nb: Notebook, title: String) =
        dao.updateNotebook(nb.copy(title = title.ifBlank { nb.title }))

    suspend fun setFavorite(nb: Notebook, fav: Boolean) = dao.updateNotebook(nb.copy(favorite = fav))
    suspend fun moveToFolder(nb: Notebook, folderId: Long?) = dao.updateNotebook(nb.copy(folderId = folderId))
    suspend fun setCover(nb: Notebook, color: Int) = dao.updateNotebook(nb.copy(coverColor = color))
    suspend fun trash(nb: Notebook) = dao.updateNotebook(nb.copy(trashed = true, updatedAt = System.currentTimeMillis()))
    suspend fun restore(nb: Notebook) = dao.updateNotebook(nb.copy(trashed = false))

    suspend fun deleteForever(nb: Notebook) = withContext(Dispatchers.IO) {
        dao.pages(nb.id).mapNotNull { it.pdfFile }.distinct().forEach { PdfSource.close(pdfFile(nb.id, it)) }
        val prefix = "${nb.id}/"
        imageCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { imageCache.remove(it) }
        dao.deleteTextsOf(nb.id)
        dao.deletePagesOf(nb.id)
        dao.deleteNotebookRow(nb.id)
        notebookDir(nb.id).deleteRecursively()
    }

    suspend fun duplicateNotebook(nb: Notebook): Long = withContext(Dispatchers.IO) {
        val newId = dao.insertNotebook(nb.copy(id = 0, title = nb.title + " (copy)",
            createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()))
        val src = notebookDir(nb.id)
        val dst = notebookDir(newId)
        dst.mkdirs()
        // Copy shared assets (PDFs, images, thumbnail); pages get new ids below.
        src.listFiles()?.filter { it.isFile }?.forEach { it.copyTo(File(dst, it.name), overwrite = true) }
        File(src, "images").takeIf { it.exists() }?.copyRecursively(File(dst, "images"), overwrite = true)
        for (p in dao.pages(nb.id)) {
            val pid = dao.insertPage(p.copy(id = 0, notebookId = newId))
            val f = pageFile(nb.id, p.id)
            if (f.exists()) f.copyTo(pageFile(newId, pid), overwrite = true)
            dao.text(p.id)?.let { dao.putText(it.copy(pageId = pid, notebookId = newId)) }
        }
        newId
    }

    suspend fun createFolder(name: String, color: Int) = dao.insertFolder(Folder(name = name, color = color))
    suspend fun renameFolder(f: Folder, name: String) = dao.updateFolder(f.copy(name = name))
    suspend fun deleteFolder(f: Folder) {
        dao.clearFolder(f.id)
        dao.deleteFolder(f)
    }

    // ------------------------------------------------------------------ pages

    suspend fun pages(notebookId: Long) = dao.pages(notebookId)

    suspend fun addPage(notebookId: Long, position: Int, like: Page?): Page {
        val nb = dao.notebook(notebookId) ?: error("missing notebook")
        val count = dao.pageCount(notebookId)
        val pos = position.coerceIn(0, count)
        dao.shiftPositions(notebookId, pos, 1)
        val page = Page(
            notebookId = notebookId, position = pos,
            template = like?.template?.takeIf { like.pdfFile == null && like.imageFile == null } ?: nb.defaultTemplate,
            paperColor = like?.paperColor ?: nb.defaultPaper,
            width = like?.width ?: nb.pageWidth,
            // A new infinite page starts at normal height and grows from there.
            height = if (like?.infinite == true) nb.pageHeight else like?.height ?: nb.pageHeight,
            infinite = like?.infinite?.takeIf { like.pdfFile == null && like.imageFile == null } ?: nb.infinite,
        )
        val id = dao.insertPage(page)
        dao.touchNotebook(notebookId)
        return page.copy(id = id)
    }

    suspend fun duplicatePage(page: Page): Page = withContext(Dispatchers.IO) {
        dao.shiftPositions(page.notebookId, page.position + 1, 1)
        val copy = page.copy(id = 0, position = page.position + 1, updatedAt = System.currentTimeMillis())
        val id = dao.insertPage(copy)
        val f = pageFile(page.notebookId, page.id)
        if (f.exists()) f.copyTo(pageFile(page.notebookId, id), overwrite = true)
        dao.text(page.id)?.let { dao.putText(it.copy(pageId = id)) }
        copy.copy(id = id)
    }

    suspend fun deletePage(page: Page) = withContext(Dispatchers.IO) {
        dao.deletePageRow(page.id)
        dao.deleteText(page.id)
        dao.shiftPositions(page.notebookId, page.position + 1, -1)
        pageFile(page.notebookId, page.id).delete()
        if (dao.pageCount(page.notebookId) == 0) addPage(page.notebookId, 0, page)
        dao.touchNotebook(page.notebookId)
    }

    suspend fun movePage(notebookId: Long, from: Int, to: Int) = dao.movePage(notebookId, from, to)

    suspend fun updatePageStyle(page: Page, template: Template, paper: Int, infinite: Boolean = page.infinite) =
        dao.updatePage(page.copy(template = template.name, paperColor = paper,
            infinite = infinite && page.pdfFile == null && page.imageFile == null))

    suspend fun setPageHeight(pageId: Long, height: Float) {
        dao.page(pageId)?.let { dao.updatePage(it.copy(height = height)) }
    }

    suspend fun setPageSize(pageId: Long, width: Float, height: Float) {
        dao.page(pageId)?.let { dao.updatePage(it.copy(width = maxOf(it.width, width), height = maxOf(it.height, height))) }
    }

    suspend fun applyStyleToAll(notebookId: Long, template: Template, paper: Int, infinite: Boolean) {
        val pages = dao.pages(notebookId)
        dao.updatePages(pages.map {
            if (it.pdfFile != null || it.imageFile != null) it.copy(paperColor = paper)
            else it.copy(template = template.name, paperColor = paper, infinite = infinite)
        })
        dao.notebook(notebookId)?.let { dao.updateNotebook(it.copy(defaultTemplate = template.name, defaultPaper = paper, infinite = infinite)) }
    }

    // ------------------------------------------------------------------ content

    suspend fun loadContent(notebookId: Long, pageId: Long, imageMaxDim: Int = 2600): PageContent =
        lock(pageId).withLock { withContext(Dispatchers.IO) {
            val content = runCatching { PageContent.read(pageFile(notebookId, pageId)) }.getOrElse {
                android.util.Log.e("NoteTaker", "could not read page $pageId", it)
                PageContent()
            }
            content.items.filterIsInstance<ImageItem>().forEach { loadImageBitmap(notebookId, it, imageMaxDim) }
            content
        } }

    fun loadImageBitmap(notebookId: Long, item: ImageItem, maxDim: Int = 2600) {
        item.bitmap?.let { if (!it.isRecycled) return }
        val key = "$notebookId/${item.file}@$maxDim"
        imageCache.get(key)?.takeIf { !it.isRecycled }?.let {
            item.bitmap = it
            return
        }
        val f = imageFile(notebookId, item.file)
        if (!f.exists()) return
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, opts)
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
        val decoded = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
        imageCache.put(key, decoded)
        item.bitmap = decoded
    }

    suspend fun saveContent(notebookId: Long, pageId: Long, items: List<PageItem>, syncToDisk: Boolean = false) =
        lock(pageId).withLock { withContext(Dispatchers.IO) {
            PageContent.write(pageFile(notebookId, pageId), items, syncToDisk = syncToDisk)
            val typed = (items.filterIsInstance<TextItem>().map { it.text } + items.filterIsInstance<com.anik.notetaker.ink.StickyItem>().map { it.text }).joinToString(" ")
            val old = dao.text(pageId)
            dao.putText(PageText(pageId, notebookId, old?.ink ?: "", old?.pdf ?: "", typed))
            dao.touchNotebook(notebookId)
        } }

    suspend fun saveInkText(notebookId: Long, pageId: Long, ink: String) {
        val old = dao.text(pageId)
        dao.putText(PageText(pageId, notebookId, ink, old?.pdf ?: "", old?.typed ?: ""))
    }

    // ------------------------------------------------------------------ imports

    fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** Copies an image from a content uri into the notebook, normalising EXIF rotation. */
    suspend fun importImageFile(notebookId: Long, uri: Uri): Pair<String, Pair<Int, Int>>? =
        withContext(Dispatchers.IO) {
            runCatching {
                val name = UUID.randomUUID().toString() + ".jpg"
                val dst = imageFile(notebookId, name)
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    dst.outputStream().use { input.copyTo(it) }
                }
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(dst.path, opts)
                val rotation = runCatching { ExifInterface(dst.path).rotationDegrees }.getOrDefault(0)
                if (rotation != 0) {
                    val bmp = BitmapFactory.decodeFile(dst.path)
                    val m = android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }
                    val rotated = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                    dst.outputStream().use { rotated.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
                    name to (rotated.width to rotated.height)
                } else name to (opts.outWidth to opts.outHeight)
            }.getOrNull()
        }

    /** Creates a notebook from a PDF, or appends the PDF's pages to [intoNotebook] at [atPosition]. */
    suspend fun importPdf(
        uri: Uri,
        folderId: Long?,
        intoNotebook: Long? = null,
        atPosition: Int = Int.MAX_VALUE,
        progress: (String) -> Unit = {},
    ): Long = withContext(Dispatchers.IO) {
        val title = displayName(uri)?.removeSuffix(".pdf")?.removeSuffix(".PDF") ?: "Imported PDF"
        val nbId = intoNotebook ?: dao.insertNotebook(
            Notebook(title = title, folderId = folderId, coverColor = CoverColors.all.random(),
                defaultTemplate = Template.BLANK.name)
        )
        val dir = notebookDir(nbId).apply { mkdirs() }
        val name = "pdf-" + UUID.randomUUID().toString().take(8) + ".pdf"
        val file = File(dir, name)
        progress("Copying PDF…")
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        progress("Reading pages…")
        val info = PdfSource.inspect(file)
        val existing = dao.pageCount(nbId)
        val start = atPosition.coerceIn(0, existing)
        dao.shiftPositions(nbId, start, info.pageCount)
        val pages = (0 until info.pageCount).map { i ->
            val (w, h) = info.sizes[i]
            val pw = PageSizes.A4_W
            Page(notebookId = nbId, position = start + i, template = Template.BLANK.name,
                paperColor = PaperColors.WHITE, width = pw, height = pw * h / w.coerceAtLeast(1),
                pdfFile = name, pdfPage = i)
        }
        val ids = dao.insertPages(pages)
        progress("Indexing text…")
        ids.forEachIndexed { i, id ->
            val t = info.texts.getOrNull(i).orEmpty()
            if (t.isNotBlank()) dao.putText(PageText(id, nbId, "", t, ""))
        }
        if (intoNotebook == null) {
            dao.notebook(nbId)?.let { dao.updateNotebook(it.copy(pageWidth = pages.first().width, pageHeight = pages.first().height)) }
        }
        dao.touchNotebook(nbId)
        nbId
    }

    /** Each image becomes one page with the image as its background (for scans and photos). */
    suspend fun importImagesAsPages(
        uris: List<Uri>,
        folderId: Long?,
        intoNotebook: Long? = null,
        atPosition: Int = Int.MAX_VALUE,
        title: String = "Scanned document",
    ): Long = withContext(Dispatchers.IO) {
        val nbId = intoNotebook ?: dao.insertNotebook(
            Notebook(title = title, folderId = folderId, coverColor = CoverColors.all.random(),
                defaultTemplate = Template.BLANK.name)
        )
        notebookDir(nbId).mkdirs()
        val start = atPosition.coerceIn(0, dao.pageCount(nbId))
        val imported = uris.mapNotNull { importImageFile(nbId, it) }
        dao.shiftPositions(nbId, start, imported.size)
        dao.insertPages(imported.mapIndexed { i, (name, size) ->
            val (w, h) = size
            Page(notebookId = nbId, position = start + i, template = Template.BLANK.name,
                paperColor = PaperColors.WHITE, width = PageSizes.A4_W,
                height = PageSizes.A4_W * h / w.coerceAtLeast(1), imageFile = name)
        })
        dao.touchNotebook(nbId)
        nbId
    }
}
