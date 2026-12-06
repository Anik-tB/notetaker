package com.anik.notetaker.ink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.util.LruCache
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.PdfSource
import com.anik.notetaker.data.Repository
import com.anik.notetaker.recognition.HandwritingRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One undoable change on one page: [removed] items were taken out, [added] were put in. */
class EditAction(val pageId: Long, val removed: List<PageItem>, val added: List<PageItem>)

/**
 * Owns the open notebook's page list, loaded page contents, undo/redo and autosave.
 * All public functions are main-thread only.
 */
class EditorSession(
    val repo: Repository,
    val notebookId: Long,
    private val scope: CoroutineScope,
) {
    var pages: List<Page> = emptyList()
        private set

    private val contents = HashMap<Long, PageContent>()
    private val loading = HashSet<Long>()
    private val undoStack = ArrayDeque<EditAction>()
    private val redoStack = ArrayDeque<EditAction>()
    private val dirty = HashSet<Long>()
    private var saveJob: Job? = null
    private val recognizeJobs = HashMap<Long, Job>()
    private val recognizedInkSignatures = HashMap<Long, String>()

    init {
        activeSessions[this] = true
    }

    /** Called (main thread) when a page's content changed or finished loading. */
    /** [dirty] = page area that changed (null = whole page). */
    var onPageChanged: (pageId: Long, dirty: RectF?, added: List<PageItem>?) -> Unit = { _, _, _ -> }
    var onUndoState: (canUndo: Boolean, canRedo: Boolean) -> Unit = { _, _ -> }
    var onPagesChanged: () -> Unit = {}
    /** Every local change (edits, erasing, undo/redo), for live collaboration. */
    var onLocalEdit: ((EditAction) -> Unit)? = null
    var recognitionLanguage: String = "en-US"
    var recognitionEnabled: Boolean = true

    private val imageBgCache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val imageBgLoading = HashSet<String>()
    private val thumbCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun trimMemory(level: Int) {
        com.anik.notetaker.trimLruCache(imageBgCache, level, 16 * 1024 * 1024)
        com.anik.notetaker.trimLruCache(thumbCache, level, 4 * 1024 * 1024)
    }
    private val thumbVersions = HashMap<Long, Int>()
    private val thumbRenderer = ThreadLocal.withInitial { ItemRenderer() }

    private fun bumpThumb(pageId: Long) {
        thumbVersions[pageId] = (thumbVersions[pageId] ?: 0) + 1
    }

    fun thumbKey(page: Page, widthPx: Int): String =
        "${page.id}|${page.template}|${page.paperColor}|${page.width}|${page.height}|${page.pdfFile}|${page.pdfPage}|${page.imageFile}|${thumbVersions[page.id] ?: 0}|$widthPx"

    fun cachedThumbnail(page: Page, widthPx: Int): Bitmap? =
        thumbCache.get(thumbKey(page, widthPx))?.takeIf { !it.isRecycled }

    fun setPages(list: List<Page>) {
        pages = list
        val ids = list.mapTo(HashSet()) { it.id }
        contents.keys.retainAll(ids + dirty)
        onPagesChanged()
    }

    /** In-place paper color update without triggering full relayout */
    fun updatePagePaperColor(pageId: Long, color: Int) {
        pages = pages.map { if (it.id == pageId) it.copy(paperColor = color) else it }
        bumpThumb(pageId)
    }

    fun page(id: Long) = pages.firstOrNull { it.id == id }
    fun indexOf(id: Long) = pages.indexOfFirst { it.id == id }

    fun content(pageId: Long): PageContent? = contents[pageId]

    /** Returns loaded content or starts loading it (then [onPageChanged] fires). */
    fun ensureLoaded(pageId: Long): PageContent? {
        contents[pageId]?.let { return it }
        if (loading.add(pageId)) {
            scope.launch {
                val c = repo.loadContent(notebookId, pageId)
                loading.remove(pageId)
                if (!contents.containsKey(pageId)) contents[pageId] = c
                onPageChanged(pageId, null, null)
            }
        }
        return null
    }

    /** Frees memory for pages far from the viewport (never unsaved ones). */
    fun trim(keep: Set<Long>) {
        if (contents.size <= 12) return
        contents.keys.filter { it !in keep && it !in dirty }.forEach { contents.remove(it) }
    }

    // ------------------------------------------------------------------ edits

    fun apply(action: EditAction, record: Boolean = true) {
        val c = contents[action.pageId] ?: return
        c.removeAll(action.removed)
        c.addAll(action.added)
        if (record) {
            undoStack.addLast(action)
            if (undoStack.size > 300) undoStack.removeFirst()
            redoStack.clear()
        }
        changed(action.pageId, dirtyOf(action), pureAdd(action))
        onLocalEdit?.invoke(action)
    }

    /** Only new ink was added (the common case while writing): the view can draw it incrementally. */
    private fun pureAdd(a: EditAction): List<PageItem>? =
        if (a.removed.isEmpty() && a.added.isNotEmpty() && a.added.all { it is InkItem }) a.added else null

    /** Records an action whose effect was already applied to the content (e.g. live erasing). */
    fun recordApplied(action: EditAction) {
        if (action.removed.isEmpty() && action.added.isEmpty()) return
        undoStack.addLast(action)
        if (undoStack.size > 300) undoStack.removeFirst()
        redoStack.clear()
        changed(action.pageId, dirtyOf(action))
        onLocalEdit?.invoke(action)
    }

    fun undo(): Long? {
        val a = undoStack.removeLastOrNull() ?: return null
        val c = contents[a.pageId] ?: return null
        c.removeAll(a.added)
        c.addAll(a.removed)
        redoStack.addLast(a)
        changed(a.pageId, dirtyOf(a), null)
        onLocalEdit?.invoke(EditAction(a.pageId, a.added, a.removed))
        return a.pageId
    }

    fun redo(): Long? {
        val a = redoStack.removeLastOrNull() ?: return null
        val c = contents[a.pageId] ?: return null
        c.removeAll(a.removed)
        c.addAll(a.added)
        undoStack.addLast(a)
        changed(a.pageId, dirtyOf(a), pureAdd(a))
        onLocalEdit?.invoke(a)
        return a.pageId
    }

    /**
     * Applies a collaborator's change: items with [removeIds] go, [put] items are added or replace
     * the item with the same id. Not undoable, not reported back through [onLocalEdit].
     */
    suspend fun applyRemote(pageId: Long, removeIds: Set<Long>, put: List<PageItem>) {
        if (removeIds.isEmpty() && put.isEmpty()) return
        val c = contents[pageId] ?: repo.loadContent(notebookId, pageId).also { loaded ->
            if (!contents.containsKey(pageId)) contents[pageId] = loaded
        }.let { contents[pageId]!! }
        val putIds = put.mapTo(HashSet()) { it.id }
        val gone = c.items.filter { it.id in removeIds || it.id in putIds }
        if (gone.isEmpty() && put.isEmpty()) return
        c.removeAll(gone)
        c.addAll(put)
        val action = EditAction(pageId, gone, put)
        bumpThumb(pageId)
        changed(pageId, dirtyOf(action), pureAdd(action))
    }

    fun clearPage(pageId: Long) {
        val c = contents[pageId] ?: return
        if (c.isEmpty) return
        apply(EditAction(pageId, c.snapshot(), emptyList()))
    }

    /** Drop undo history for a page (e.g. when the page is deleted). */
    fun forgetPage(pageId: Long) {
        undoStack.removeAll { it.pageId == pageId }
        redoStack.removeAll { it.pageId == pageId }
        contents.remove(pageId)
        dirty.remove(pageId)
        thumbVersions.remove(pageId)
        notifyUndo()
    }

    /** True once anything was edited in this session (to refresh the library thumbnail). */
    var everChanged = false
        private set

    /** Area touched by an edit; text boxes, images, and data items reflow/span, so they repaint the whole page. */
    private fun dirtyOf(a: EditAction): RectF? {
        val all = a.removed + a.added
        if (all.isEmpty() || all.any { it is TextItem || it is DataItem || it is ImageItem }) return null
        return RectF(all.first().bounds).apply { all.forEach { union(it.bounds) } }
    }

    private fun changed(pageId: Long, areaIn: RectF?, addedIn: List<PageItem>? = null) {
        val hasConn = contents[pageId]?.items?.any { it is DataItem && it.kind == "conn" } == true
        // Connectors follow the items they join: repaint the whole page when such items change.
        // New ink can't be attached yet, so writing keeps the fast incremental path.
        val area = if (hasConn && addedIn == null) null else areaIn
        val added = addedIn
        everChanged = true
        bumpThumb(pageId)
        maybeGrow(pageId, added)
        dirty += pageId
        notifyUndo()
        onPageChanged(pageId, area, added)
        scheduleSave()
    }

    /**
     * Infinite pages: keep [GROW_MARGIN] units of empty paper below the lowest item, growing in
     * steps so the layout doesn't shift on every stroke. Pages never shrink by themselves.
     */
    private fun maybeGrow(pageId: Long, added: List<PageItem>? = null) {
        val page = page(pageId) ?: return
        if (!page.infinite) return
        val c = contents[pageId] ?: return
        var bottom = 0f
        var right = 0f
        // New strokes only: check just them instead of scanning the whole page.
        for (item in added ?: c.items) { bottom = maxOf(bottom, item.bounds.bottom); right = maxOf(right, item.bounds.right) }
        // Infinite canvas grows down and sideways.
        val newHeight = if (bottom + GROW_MARGIN > page.height) kotlin.math.ceil((bottom + GROW_MARGIN) / GROW_STEP) * GROW_STEP else page.height
        val newWidth = if (right + GROW_MARGIN > page.width) kotlin.math.ceil((right + GROW_MARGIN) / GROW_STEP) * GROW_STEP else page.width
        if (newHeight == page.height && newWidth == page.width) return
        pages = pages.map { if (it.id == pageId) it.copy(height = newHeight, width = newWidth) else it }
        onPagesChanged()
        scope.launch { repo.setPageSize(pageId, newWidth, newHeight) }
    }

    private fun notifyUndo() = onUndoState(undoStack.isNotEmpty(), redoStack.isNotEmpty())

    // ------------------------------------------------------------------ saving

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1200)
            saveNow()
        }
    }

    /** Saves every dirty page. Safe to call often; used on pause and when leaving the editor. */
    suspend fun saveNow(syncToDisk: Boolean = false) = withContext(NonCancellable) {
        // Never cancelled half-way, and a page leaves the dirty set only once it's actually written.
        for (id in dirty.toList()) {
            val items = contents[id]?.snapshot() ?: run { dirty.remove(id); null } ?: continue
            dirty.remove(id)
            try {
                repo.saveContent(notebookId, id, items, syncToDisk = syncToDisk)
            } catch (e: Exception) {
                dirty += id // retry on the next save
                android.util.Log.e("NoteTaker", "save failed for page $id", e)
                continue
            }
            scheduleRecognition(id, items)
        }
    }

    private fun scheduleRecognition(pageId: Long, items: List<PageItem>) {
        if (!recognitionEnabled) return
        recognizeJobs.remove(pageId)?.cancel()

        val lang = recognitionLanguage
        val ink = items.filterIsInstance<InkItem>().filter { !it.kind.isHighlighter }
        val sig = inkSignature(lang, ink)
        if (recognizedInkSignatures[pageId] == sig) return

        recognizeJobs[pageId] = scope.launch {
            val self = coroutineContext[Job]
            try {
                delay(2500)
                val text = if (ink.isEmpty()) "" else HandwritingRecognizer.recognizePage(ink, lang) ?: return@launch
                repo.saveInkText(notebookId, pageId, text)
                recognizedInkSignatures[pageId] = sig
            } finally {
                if (recognizeJobs[pageId] === self) recognizeJobs.remove(pageId)
            }
        }
    }

    private fun inkSignature(lang: String, ink: List<InkItem>): String {
        var h = -3750763034362895579L
        fun mix(v: Long) {
            h = (h xor v) * 1099511628211L
        }
        mix(lang.hashCode().toLong())
        mix(ink.size.toLong())
        for (item in ink) {
            mix(item.id)
            mix(item.stroke.inputs.size.toLong())
            mix(item.bounds.left.toRawBits().toLong())
            mix(item.bounds.top.toRawBits().toLong())
            mix(item.bounds.right.toRawBits().toLong())
            mix(item.bounds.bottom.toRawBits().toLong())
        }
        return java.lang.Long.toHexString(h)
    }

    // ------------------------------------------------------------------ backgrounds

    fun pdfFile(page: Page): File? = page.pdfFile?.let { repo.pdfFile(notebookId, it) }

    fun imageBackground(page: Page, onReady: () -> Unit): Bitmap? {
        val name = page.imageFile ?: return null
        imageBgCache.get(name)?.let { return it }
        if (imageBgLoading.add(name)) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeSampled(repo.imageFile(notebookId, name), 2800) }
                imageBgLoading.remove(name)
                if (bmp != null) { imageBgCache.put(name, bmp); onReady() }
            }
        }
        return null
    }

    /** Full-quality background for export (PDF page or image), rendered off the main thread. */
    suspend fun backgroundForExport(page: Page, widthPx: Int): Bitmap? {
        pdfFile(page)?.let { return PdfSource.render(it, page.pdfPage, widthPx) }
        page.imageFile?.let { return withContext(Dispatchers.IO) { decodeSampled(repo.imageFile(notebookId, it), widthPx) } }
        return null
    }

    /** Renders a small preview of a page (for the pages panel), cached in memory by content version. */
    suspend fun thumbnail(page: Page, widthPx: Int): Bitmap {
        val (key, memItems) = withContext(Dispatchers.Main) {
            thumbKey(page, widthPx) to contents[page.id]?.snapshot()
        }
        thumbCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        return withContext(Dispatchers.Default) {
            val items = memItems
                ?: repo.loadContent(notebookId, page.id, imageMaxDim = (widthPx * 2).coerceAtLeast(520)).snapshot()
            val bg = backgroundForExport(page, widthPx)
            val scale = widthPx / page.width
            // Tall (infinite) pages: preview just the top part.
            val h = minOf(page.height, page.width * THUMB_MAX_RATIO)
            val bmp = Bitmap.createBitmap(widthPx, (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            ItemRenderer.renderPage(Canvas(bmp), page, items, bg, scale, thumbRenderer.get()!!)
            thumbCache.put(key, bmp)
            bmp
        }
    }

    companion object {
        const val GROW_MARGIN = 900f
        const val GROW_STEP = 600f
        const val THUMB_MAX_RATIO = 1.5f

        private val activeSessions = java.util.Collections.synchronizedMap(
            java.util.WeakHashMap<EditorSession, Boolean>(),
        )

        fun trimAll(level: Int) {
            val snapshot = synchronized(activeSessions) { activeSessions.keys.toList() }
            for (s in snapshot) s.trimMemory(level)
        }

        fun decodeSampled(file: File, maxDim: Int): Bitmap? {
            if (!file.exists()) return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            var s = 1
            while (o.outWidth / s > maxDim * 1.5 || o.outHeight / s > maxDim * 2) s *= 2
            return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = s })
        }
    }
}
