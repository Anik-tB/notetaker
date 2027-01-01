package com.anik.notetaker.collab

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.ink.strokes.StrokeInput
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.Repository
import com.anik.notetaker.ink.DataItem
import com.anik.notetaker.ink.EditAction
import com.anik.notetaker.ink.EditorSession
import com.anik.notetaker.ink.ImageItem
import com.anik.notetaker.ink.InkItem
import com.anik.notetaker.ink.NoteCanvasView
import com.anik.notetaker.ink.PageItem
import com.anik.notetaker.ink.PenKind
import com.anik.notetaker.ink.StickyItem
import com.anik.notetaker.ink.TextItem
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot
import kotlin.math.max

/**
 * Live collaboration for the open notebook (while the editor is open).
 *
 * - Every local edit is broadcast at once (others see it in ~100 ms) and saved to Supabase
 *   through an outbox that survives going offline and app restarts.
 * - The pen is streamed while writing ("wet ink") together with the cursor and the viewport
 *   (for follow mode), up to 50 times a second and only while something changes.
 * - On connect / reconnect everything changed since the last sync is fetched, so nothing is lost
 *   if a broadcast was missed.
 */
class CollabSession(
    private val repo: Repository,
    private val notebookId: Long,
    private val session: EditorSession,
    private val view: NoteCanvasView,
    val store: CollabStore,
    private val me: Me,
) {
    data class Me(val id: String, val name: String, val color: Int, val avatar: String = "")
    data class PeerInfo(val id: String, val name: String, val color: Int, val pageId: Long?)
    enum class Status { CONNECTING, LIVE, OFFLINE, MISSING }

    /** Name shown on this user's cursor; can change while connected. */
    var displayName: String = me.name

    val code get() = store.code
    val link get() = shareLink(store.code)
    fun pageKeyOf(pageId: Long) = store.keyOf(pageId)
    fun pageIdOf(pageKey: String) = store.pageOf(pageKey)

    private val _status = MutableStateFlow(Status.CONNECTING)
    val status: StateFlow<Status> = _status
    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers: StateFlow<List<PeerInfo>> = _peers
    private val _following = MutableStateFlow<String?>(null)
    val following: StateFlow<String?> = _following
    private val _progress = MutableStateFlow<String?>(null)
    val progress: StateFlow<String?> = _progress

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val channel = RealtimeChannel("nt-${store.code}", ::onBroadcast, ::onStatus)
    private val syncLock = Mutex()
    private val flushLock = Mutex()
    private val pagesLock = Mutex()
    private val backgroundsLock = Mutex()
    /** Live edits are applied one at a time, in the order they arrived (an undo must not overtake its stroke). */
    private val applyLock = Mutex()
    /** Same on the way out: encoding runs in the background, but in order. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val encoder = Dispatchers.Default.limitedParallelism(1)
    private var syncQueued = false
    private var fullSyncQueued = false
    private var flushQueued = false
    private var applyingPages = false
    @Volatile private var closed = false
    @Volatile private var boardTitle = "Shared notebook"

    /** Items this device sent recently: skip them when they come back in a sync. */
    private val pushedIds = object : LinkedHashMap<Long, Boolean>(512, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 5000
    }
    /**
     * Items a collaborator changed live, and when. Database rows read in the next moments may still be
     * older than that edit, so they don't overwrite it. Main thread only.
     */
    private val liveEdits = object : LinkedHashMap<Long, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?) = size > 4000
    }
    private fun isLiveEdit(id: Long) = System.currentTimeMillis() - (liveEdits[id] ?: 0L) < OPS_GUARD_MS
    private val recheckSync = Runnable { requestSync() }
    /** Newest live change of images that are still downloading. */
    private val loadingImages = HashMap<Long, JSONObject>()
    /** Remote changes for pages we don't have yet (the page row arrives later). */
    private val waiting = HashMap<String, MutableList<JSONObject>>()
    private val remotePos = HashMap<String, Double>()

    fun start() {
        activeSessions[notebookId] = this
        session.onLocalEdit = ::onLocalEdit
        view.liveSink = sink
        view.peerOverlay = ::drawPeers
        if (!Supabase.configured) { _status.value = Status.OFFLINE; return }
        LiveSessionService.start(view.context.applicationContext)
        channel.connect()
        main.post(ticker)
        requestSync(forceFull = true)
        // Network back (Wi-Fi ↔ mobile, airplane mode off): reconnect right away.
        runCatching {
            val cm = view.context.getSystemService(android.net.ConnectivityManager::class.java)
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    main.postDelayed({
                        if (!closed) {
                            channel.check()
                            requestSync()
                            if (store.outbox.isNotEmpty()) scheduleFlush(hint = true, delayMs = 0L)
                        }
                    }, 400)
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        }
    }

    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    /** The app came back to the foreground: make sure we're really connected and catch up. */
    fun onResume() {
        if (closed || !Supabase.configured) return
        main.removeCallbacks(backgroundTimeout)
        LiveSessionService.start(view.context.applicationContext)
        channel.check()
        requestSync(forceFull = true)
        if (store.outbox.isNotEmpty()) scheduleFlush(hint = true, delayMs = 0L)
    }

    private val backgroundTimeout = Runnable { LiveSessionService.stop(view.context.applicationContext) }

    /** The app left the screen: stay connected, but not forever if it's forgotten there. */
    fun onBackground() {
        if (closed) return
        main.removeCallbacks(backgroundTimeout)
        main.postDelayed(backgroundTimeout, BACKGROUND_KEEP_MS)
    }

    fun close() {
        if (closed) return
        closed = true
        LiveSessionService.stop(view.context.applicationContext)
        activeSessions.remove(notebookId)
        if (channel.isConnected) channel.send("bye", JSONObject().put("u", me.id))
        channel.close()
        main.removeCallbacksAndMessages(null)
        netCallback?.let { cb -> runCatching { view.context.getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        netCallback = null
        session.onLocalEdit = null
        view.liveSink = null
        view.peerOverlay = null
        store.save()
        // Push what's still in the outbox, on the app scope so leaving the editor doesn't cut it off.
        val pending = store.outbox.isNotEmpty()
        scope.cancel()
        if (pending) com.anik.notetaker.NoteApp.instance.appScope.launch { runCatching { flush() } }
    }

    fun follow(peerId: String?) {
        _following.value = peerId
        if (peerId != null) peerMap[peerId]?.let { followTo(it) }
    }

    // ================================================================ sync

    private var firstSyncDone = false

    fun nudgeAndSync() {
        if (closed || !Supabase.configured) return
        channel.check()
        requestSync(forceFull = false)
    }

    fun requestSync(forceFull: Boolean = false) {
        if (closed) return
        if (forceFull) fullSyncQueued = true
        if (syncQueued) return
        syncQueued = true
        scope.launch {
            syncLock.withLock {
                syncQueued = false
                val full = fullSyncQueued
                fullSyncQueued = false
                try {
                    sync(full)
                } catch (e: Exception) {
                    Log.w("NoteTaker", "collab sync failed", e)
                    if (!closed) main.postDelayed({ requestSync(full) }, 3000)
                }
            }
        }
    }

    private var joinedAccount = false

    private var boardChecked = false

    private suspend fun sync(forceFull: Boolean = false) {
        // Shared earlier on another backend: put the notebook on this one before anything else.
        if (!boardChecked) {
            ensureBoard(store, repo.dao.notebook(notebookId)?.title ?: boardTitle)
            boardChecked = true
        }
        // Signed in: remember this notebook under the Google account ("My notebooks" on web and pad).
        if (!joinedAccount && Account.user.value != null) {
            joinedAccount = true
            scope.launch { // nothing below waits for it
                runCatching { Supabase.rpc("nt_join", JSONObject().put("p_code", store.code)) }.onFailure { joinedAccount = false }
            }
        }
        if (!store.uploaded) uploadEverything()
        val isFull = forceFull || !firstSyncDone
        val hasAnyLocalItems = session.pages.any { p ->
            val c = session.content(p.id)
            if (c != null && !c.isEmpty) true
            else {
                val f = repo.pageFile(notebookId, p.id)
                f.exists() && f.length() > 28L
            }
        }
        val since = if (isFull || !hasAnyLocalItems) null else store.since?.let {
            runCatching { OffsetDateTime.parse(it).minusSeconds(10).toString() }.getOrNull()
        }
        val raw = Supabase.rpc("nt_state", JSONObject().put("p_code", store.code).put("p_since", since ?: JSONObject.NULL))
        if (raw == "null") { _status.value = Status.MISSING; return }
        val state = withContext(Dispatchers.Default) { JSONObject(raw) }
        state.optString("title").takeIf { it.isNotBlank() }?.let { boardTitle = it }
        applyPages(state.optJSONArray("pages") ?: JSONArray())
        applyItems(state.optJSONArray("items") ?: JSONArray())
        store.since = state.optString("now").takeIf { it.isNotBlank() } ?: store.since
        store.save()
        firstSyncDone = true
        flush()
        pushPages()
        session.saveNow()
    }

    /**
     * First share from this device: upload all pages and everything on them. Someone who opens the link
     * right away sees the notebook fill in: empty pages first, then the writing (the page on screen
     * first), then images; PDF and scan backgrounds follow on their own (see [uploadBackgrounds]).
     */
    private suspend fun uploadEverything() {
        pushPageRows(force = true)
        val current = view.viewport()?.first
        val pages = session.pages.sortedByDescending { it.id == current }
        val sending = Semaphore(3)
        try {
            pages.forEachIndexed { i, p ->
                _progress.value = "Uploading page ${i + 1} of ${pages.size}…"
                val key = store.keyOf(p.id) ?: return@forEachIndexed
                val items = (session.content(p.id)?.snapshot() ?: repo.loadContent(notebookId, p.id).snapshot()).filter(Wire::syncable)
                val (images, others) = items.partition { it is ImageItem }
                coroutineScope {
                    for (chunk in others.chunked(120)) launch { sending.withPermit { uploadItems(key, chunk) } }
                }
                // A failed upload retries the whole sync, so no image is left out.
                images.forEach { ensureImageUrl(it as ImageItem) }
                images.chunked(120).forEach { uploadItems(key, it) }
            }
        } finally {
            _progress.value = null
        }
        store.uploaded = true
        store.save()
        scheduleBoardSync()
    }

    private suspend fun uploadItems(key: String, items: List<PageItem>) {
        val put = withContext(Dispatchers.Default) {
            JSONArray().also { arr ->
                items.forEach { item -> Wire.encode(item, imgUrl)?.let { arr.put(JSONObject().put("id", item.id.toString()).put("page", key).put("data", it)) } }
            }
        }
        if (put.length() > 0) send(put, JSONArray())
        items.forEach { pushedIds[it.id] = true }
        notifyPeersSync()
    }

    // ---------------------------------------------------------------- pages

    private fun rowOf(p: Page, pos: Int): JSONObject = JSONObject()
        .put("key", store.keyOf(p.id)).put("pos", pos).put("w", p.width.toDouble()).put("h", p.height.toDouble())
        .put("tpl", p.template).put("paper", p.paperColor).put("inf", p.infinite)
        .put("bg", bgCached(p) ?: JSONObject.NULL)

    // ---------------------------------------------------------------- files (images, page backgrounds)

    private val imgUrl: (ImageItem) -> String? = { store.urlOf("img:${it.file}") }

    private fun bgCached(p: Page): String? = when {
        p.pdfFile != null -> store.urlOf("pdf:${p.pdfFile}:${p.pdfPage}")
        p.imageFile != null -> store.urlOf("bg:${p.imageFile}")
        else -> null
    }

    private suspend fun jpeg(bmp: Bitmap?): ByteArray? = withContext(Dispatchers.Default) {
        bmp ?: return@withContext null
        val out = java.io.ByteArrayOutputStream()
        // PDF pages render with transparency: put them on white first.
        val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(flat).apply { drawColor(0xFFFFFFFF.toInt()); drawBitmap(bmp, 0f, 0f, null) }
        flat.compress(Bitmap.CompressFormat.JPEG, 86, out)
        out.toByteArray()
    }

    private suspend fun uploadJpeg(source: String, bytes: ByteArray?): String? {
        bytes ?: return null
        val url = Supabase.upload("${store.code}/${CollabStore.randomKey(16)}.jpg", bytes, "image/jpeg")
        store.files[source] = url
        store.save()
        return url
    }

    /** Uploads an image item's file once; returns its public URL. */
    private suspend fun ensureImageUrl(item: ImageItem): String? {
        val src = "img:${item.file}"
        store.urlOf(src)?.let { return it }
        val f = repo.imageFile(notebookId, item.file)
        if (!f.exists()) return null
        val shown = _progress.value == null
        if (shown) _progress.value = "Sending image to collaborators…"
        try {
            val bmp = withContext(Dispatchers.IO) { EditorSession.decodeSampled(f, 2000) }
            return uploadJpeg(src, jpeg(bmp))
        } finally {
            if (shown) _progress.value = null
        }
    }

    /** Uploads a page's PDF/scan background once (as an image the web app can show). */
    private suspend fun ensureBgUrl(p: Page): String? {
        bgCached(p)?.let { return it }
        return when {
            p.pdfFile != null -> uploadJpeg("pdf:${p.pdfFile}:${p.pdfPage}",
                jpeg(com.anik.notetaker.data.PdfSource.render(repo.pdfFile(notebookId, p.pdfFile), p.pdfPage, 1700)))
            p.imageFile != null -> uploadJpeg("bg:${p.imageFile}",
                jpeg(withContext(Dispatchers.IO) { EditorSession.decodeSampled(repo.imageFile(notebookId, p.imageFile), 2000) }))
            else -> null
        }
    }

    /** Downloads a shared image into this notebook's images folder (once); returns the local file name. */
    private suspend fun localFileFor(url: String, prefix: String): String? =
        downloadSharedFile(repo, notebookId, store, url, prefix)

    /** Room's page list changed (local edit or our own remote apply). */
    fun onLocalPages() {
        if (applyingPages || closed) return
        scope.launch { runCatching { pushPages() }.onFailure { Log.w("NoteTaker", "push pages", it) } }
    }

    private fun ensurePageKey(pageId: Long): String? {
        store.keyOf(pageId)?.let { return it }
        if (session.pages.none { it.id == pageId }) return null
        val fresh = CollabStore.randomKey(10)
        val existing = store.pageKeys.putIfAbsent(pageId, fresh)
        if (existing != null) return existing
        onLocalPages()
        return fresh
    }

    private suspend fun pushPages() {
        pushPageRows()
        // Can take long: nothing waits for it.
        scope.launch { runCatching { uploadBackgrounds() }.onFailure { Log.w("NoteTaker", "backgrounds", it) } }
    }

    /** Uploads missing PDF/scan backgrounds, a few at a time; each batch shows up for the others when it's ready. */
    private suspend fun uploadBackgrounds() {
        if (applyingPages || backgroundsLock.isLocked) return
        backgroundsLock.withLock {
            val tried = HashSet<Long>()
            while (true) { // looks again each time: pages can be added, and the page on screen can change
                val current = view.viewport()?.first
                val batch = repo.pages(notebookId)
                    .filter { (it.pdfFile != null || it.imageFile != null) && bgCached(it) == null && it.id !in tried }
                    .sortedByDescending { it.id == current }.take(3)
                if (batch.isEmpty()) break
                batch.forEach { tried += it.id }
                coroutineScope {
                    batch.map { p -> async { runCatching { ensureBgUrl(p) }.onFailure { Log.w("NoteTaker", "background upload", it) } } }.awaitAll()
                }
                runCatching { pushPageRows() }.onFailure { Log.w("NoteTaker", "push pages", it) }
            }
        }
    }

    private suspend fun pushPageRows(force: Boolean = false) = pagesLock.withLock {
        if (applyingPages) return@withLock
        val pages = repo.pages(notebookId)
        for (p in pages) if (store.keyOf(p.id) == null) store.pageKeys.putIfAbsent(p.id, CollabStore.randomKey(10))
        val live = pages.mapTo(HashSet()) { it.id }
        store.pageKeys.keys.retainAll(live)
        val rows = pages.mapIndexed { i, p -> rowOf(p, i) }
        val changed = rows.filter { force || store.pageRows[it.getString("key")] != it.toString() }
        val keys = rows.mapTo(HashSet()) { it.getString("key") }
        val removed = store.pageRows.keys.filter { it !in keys }
        if (changed.isEmpty() && removed.isEmpty()) return@withLock
        Supabase.rpc("nt_pages", JSONObject().put("p_code", store.code)
            .put("p_put", JSONArray(changed)).put("p_del", JSONArray(removed)), me.id)
        changed.forEach { store.pageRows[it.getString("key")] = it.toString() }
        removed.forEach { store.pageRows.remove(it) }
        store.save()
        notifyPeersSync()
        scheduleBoardSync()
    }

    private suspend fun applyPages(rows: JSONArray) {
        if (rows.length() == 0) return
        applyingPages = true
        try {
            val dao = repo.dao
            var structural = false
            for (i in 0 until rows.length()) {
                val r = rows.getJSONObject(i)
                val key = r.getString("key")
                var local = store.pageOf(key)
                if (r.optBoolean("del")) {
                    if (local != null) {
                        store.pageKeys.remove(local)
                        store.pageRows.remove(key)
                        session.forgetPage(local)
                        dao.page(local)?.let { repo.deletePage(it) }
                        structural = true
                    }
                    continue
                }
                remotePos[key] = r.optDouble("pos", 0.0)
                val w = r.optDouble("w", 1240.0).toFloat()
                val h = r.optDouble("h", 1754.0).toFloat()
                val tpl = r.optString("tpl", "BLANK")
                val paper = r.optInt("paper", -1)
                val inf = r.optBoolean("inf")
                val bg = r.optString("bg").takeIf { it.startsWith("http") }
                if (local == null) {
                    val unmapped = dao.pages(notebookId).firstOrNull { store.keyOf(it.id) == null }
                    if (unmapped != null) {
                        local = unmapped.id
                        store.pageKeys[local] = key
                        val img = if (bg != null && unmapped.pdfFile == null && bgCached(unmapped) != bg) localFileFor(bg, "bg") ?: unmapped.imageFile else unmapped.imageFile
                        val rw = if (inf && unmapped.infinite) max(unmapped.width, w) else w
                        val nh = if (inf && unmapped.infinite) max(unmapped.height, h) else h
                        dao.updatePage(unmapped.copy(template = tpl, paperColor = paper, width = rw, height = nh, infinite = inf && img == null, imageFile = img))
                        structural = true
                    } else {
                        val img = bg?.let { localFileFor(it, "bg") }
                        val id = dao.insertPage(Page(notebookId = notebookId, position = dao.pageCount(notebookId),
                            template = tpl, paperColor = paper, width = w, height = h, infinite = inf && img == null, imageFile = img))
                        store.pageKeys[id] = key
                        structural = true
                    }
                } else {
                    val p = dao.page(local) ?: continue
                    val nh = max(p.height, h)
                    val rw = if (inf && p.infinite) max(p.width, w) else w // infinite canvas never shrinks
                    // A background added elsewhere (e.g. PDF imported in the browser); our own PDF pages stay as they are.
                    val img = if (bg != null && p.pdfFile == null && bgCached(p) != bg) localFileFor(bg, "bg") ?: p.imageFile else p.imageFile
                    if (p.template != tpl || p.paperColor != paper || p.width != rw || p.height != nh || p.infinite != inf || p.imageFile != img) {
                        dao.updatePage(p.copy(template = tpl, paperColor = paper, width = rw, height = nh, infinite = inf && img == null, imageFile = img))
                        structural = true
                    }
                }
            }
            // Same order as the shared notebook.
            val pages = dao.pages(notebookId)
            val ordered = pages.sortedBy { p -> store.keyOf(p.id)?.let { remotePos[it] } ?: p.position.toDouble() }
            if (structural || ordered.map { it.id } != pages.map { it.id }) {
                dao.updatePages(ordered.mapIndexed { i, p -> p.copy(position = i) })
            }
            val fresh = dao.pages(notebookId)
            val received = HashMap<String, JSONObject>()
            for (i in 0 until rows.length()) rows.getJSONObject(i).let { received[it.getString("key")] = it }
            fresh.forEachIndexed { i, p ->
                val k = store.keyOf(p.id) ?: return@forEachIndexed
                val sharedHasBg = received[k]?.optString("bg")?.startsWith("http")
                    ?: (store.pageRows[k]?.contains("\"bg\":\"http") == true)
                // A background uploaded a moment ago still has to be pushed.
                if (bgCached(p) != null && !sharedHasBg) store.pageRows.remove(k)
                else store.pageRows[k] = rowOf(p, i).toString()
            }
            store.save()
            if (structural) {
                withContext(Dispatchers.Main) {
                    session.setPages(fresh)
                    view.relayout()
                }
            }
        } finally {
            applyingPages = false
        }
        // Changes that arrived before their page did.
        val ready = waiting.keys.filter { store.pageOf(it) != null }
        for (k in ready) waiting.remove(k)?.let { rows -> applyItems(JSONArray(rows)) }
        pushPages()
    }

    // ---------------------------------------------------------------- items

    private fun isEcho(ex: PageItem, data: JSONObject): Boolean {
        return when (ex) {
            is InkItem -> {
                if (data.optString("t") != "ink") return false
                val p = data.optJSONArray("p") ?: return false
                val batch = ex.stroke.inputs
                if (batch.size * 4 != p.length()) return false
                if (ex.color != data.optInt("c", ex.color)) return false
                if (kotlin.math.abs(ex.size - data.optDouble("s", ex.size.toDouble()).toFloat()) > 0.1f) return false
                if (batch.size > 0) {
                    val input = StrokeInput()
                    batch.populate(0, input)
                    if (kotlin.math.abs(input.x - p.optDouble(0).toFloat()) > 0.5f ||
                        kotlin.math.abs(input.y - p.optDouble(1).toFloat()) > 0.5f) return false
                    if (batch.size > 1) {
                        val lastIdx = batch.size - 1
                        batch.populate(lastIdx, input)
                        if (kotlin.math.abs(input.x - p.optDouble(lastIdx * 4).toFloat()) > 0.5f ||
                            kotlin.math.abs(input.y - p.optDouble(lastIdx * 4 + 1).toFloat()) > 0.5f) return false
                    }
                }
                true
            }
            is TextItem -> {
                if (data.optString("t") != "text") return false
                if (kotlin.math.abs(ex.x - data.optDouble("x").toFloat()) > 0.5f ||
                    kotlin.math.abs(ex.y - data.optDouble("y").toFloat()) > 0.5f ||
                    ex.text != data.optString("v") ||
                    ex.color != data.optInt("c", ex.color) ||
                    kotlin.math.abs(ex.fontSize - data.optDouble("s", ex.fontSize.toDouble()).toFloat()) > 0.5f) return false
                true
            }
            is StickyItem -> {
                if (data.optString("t") != "sticky") return false
                if (kotlin.math.abs(ex.x - data.optDouble("x").toFloat()) > 0.5f ||
                    kotlin.math.abs(ex.y - data.optDouble("y").toFloat()) > 0.5f ||
                    ex.text != data.optString("v") ||
                    ex.color != data.optInt("c", ex.color)) return false
                true
            }
            is ImageItem -> {
                if (data.optString("t") != "img") return false
                val x0 = data.optDouble("x0").toFloat()
                val y0 = data.optDouble("y0").toFloat()
                if (kotlin.math.abs(ex.rect.left - x0) > 0.5f ||
                    kotlin.math.abs(ex.rect.top - y0) > 0.5f) return false
                true
            }
            is DataItem -> {
                ex.data.toString() == data.toString()
            }
            else -> false
        }
    }

    /** rows: [{id, page, data, del}] */
    private suspend fun applyItems(rows: JSONArray, isBroadcast: Boolean = false) {
        val byPage = LinkedHashMap<String, MutableList<JSONObject>>()
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            byPage.getOrPut(r.getString("page")) { ArrayList() } += r
        }
        for ((key, list) in byPage) {
            val pageId = store.pageOf(key)
            if (pageId == null) { waiting.getOrPut(key) { ArrayList() } += list; continue }
            val remove = HashSet<Long>()
            val files = HashMap<String, String>()
            val rowsNow = ArrayList<JSONObject>(list.size)
            for (r in list) {
                val d = r.optJSONObject("data")
                val isImage = d != null && d.optString("t") == "img" && !r.optBoolean("del")
                if (isBroadcast) {
                    val id = r.optString("id").toLongOrNull() ?: continue
                    loadingImages.remove(id) // this change is newer than the one being downloaded
                    if (isImage && store.sourceOf(d!!.optString("u")) == null) {
                        // Don't hold up the strokes behind it while the picture downloads.
                        loadingImages[id] = r
                        scope.launch {
                            val file = localFileFor(d.optString("u"), "img")
                            applyLock.withLock {
                                if (loadingImages[id] !== r) return@withLock
                                loadingImages.remove(id)
                                if (file != null) applyItems(JSONArray().put(r), isBroadcast = true)
                                else main.postDelayed({ requestSync() }, 3000) // try again from the database
                            }
                        }
                        continue
                    }
                }
                if (isImage) {
                    val url = d!!.optString("u")
                    if (url.startsWith("http") && url !in files) localFileFor(url, "img")?.let { files[url] = it }
                }
                rowsNow += r
            }
            // Decode items off the UI thread so complex stroke tessellation doesn't stall pen input
            val ours = if (isBroadcast) emptySet() else HashSet(pushedIds.keys)
            val live = if (isBroadcast) emptySet() else HashSet(liveEdits.keys)
            val existingItems = if (!isBroadcast) session.content(pageId)?.snapshot()?.associateBy { it.id } ?: emptyMap() else emptyMap()
            val decoded = withContext(Dispatchers.Default) {
                val putList = ArrayList<PageItem>()
                for (r in rowsNow) {
                    val id = r.optString("id").toLongOrNull() ?: continue
                    if (r.optBoolean("del")) { remove += id; continue }
                    val data = r.optJSONObject("data") ?: continue
                    val ex = existingItems[id]
                    if (ex != null && (id in ours || (id in live && ex is InkItem)) && isEcho(ex, data)) continue // we already have it
                    Wire.decode(id, data) { files[it] }?.let { putList += it }
                }
                putList
            }
            withContext(Dispatchers.IO) { decoded.filterIsInstance<ImageItem>().forEach { repo.loadImageBitmap(notebookId, it) } }
            withContext(Dispatchers.Main) {
                // Checked last, because either side may have gone on editing while this was decoding.
                val now = System.currentTimeMillis()
                fun accept(id: Long): Boolean {
                    if (store.outbox.containsKey(id)) { recheck = true; return false } // ours is newer here; confirm after saving
                    if (isBroadcast) { liveEdits.remove(id); liveEdits[id] = now; return true }
                    if (!isLiveEdit(id)) return true
                    // Not saved yet when this was read: look again once it must be.
                    if (!main.hasCallbacks(recheckSync)) main.postDelayed(recheckSync, OPS_GUARD_MS + 500)
                    return false
                }
                val put = decoded.filter { accept(it.id) }
                remove.retainAll { accept(it) }
                for (item in put) pushedIds.remove(item.id)
                for (peer in peerMap.values) {
                    if (peer.mvPage == pageId && (peer.mvIds.isEmpty() || put.any { it.id in peer.mvIds } || remove.any { it in peer.mvIds })) {
                        onActivity(peer, null)
                    }
                }
                session.applyRemote(pageId, remove, put)
                for (item in put) liveDone(item.id)
                for (id in remove) liveDone(id)
            }
        }
    }

    private fun onLocalEdit(action: EditAction) {
        val key = ensurePageKey(action.pageId) ?: CollabStore.randomKey(10).let { fresh ->
            store.pageKeys.putIfAbsent(action.pageId, fresh) ?: fresh.also { onLocalPages() }
        }
        val addedIds = action.added.mapTo(HashSet()) { it.id }
        val put = action.added.filter(Wire::syncable)
        val del = action.removed.filter { Wire.syncable(it) && it.id !in addedIds }
        if (put.isEmpty() && del.isEmpty()) return
        synchronized(store.outbox) {
            put.forEach { store.outbox[it.id] = key to false }
            del.forEach { store.outbox[it.id] = key to true }
        }

        // Encode and broadcast in background so local stroke handoff has 0ms UI delay
        scope.launch(encoder) {
            val putArr = JSONArray()
            var unsent = false
            put.forEach { item ->
                val data = Wire.encode(item, imgUrl)
                if (data == null) unsent = true // new image: goes out after its upload
                else putArr.put(JSONObject().put("id", item.id.toString()).put("data", data))
            }
            val msg = JSONObject().put("u", me.id).put("pg", key).put("put", putArr)
                .put("del", JSONArray(del.map { it.id.toString() }))
            val text = msg.toString()
            val tooBig = text.length > MAX_BROADCAST || unsent
            val sentOps = if (!tooBig) channel.send("ops", msg) else false
            val hint = tooBig || !sentOps
            withContext(Dispatchers.Main) {
                if (!tooBig && !sentOps) channel.check()
                scheduleFlush(hint)
            }
        }
    }

    @Volatile private var hintAfterFlush = false
    @Volatile private var pendingPeerSync = false
    /** A collaborator changed an item while ours was unsaved: re-read the server's version after saving. */
    private var recheck = false

    private val boardSyncRunnable = Runnable {
        if (!closed && Account.user.value != null) {
            RealtimeSync.broadcastBoardSync(store.code, boardTitle)
        }
    }

    private fun scheduleBoardSync() {
        if (closed || Account.user.value == null) return
        main.removeCallbacks(boardSyncRunnable)
        main.postDelayed(boardSyncRunnable, if (channel.isConnected) 1500L else 0L)
    }

    private fun notifyPeersSync(): Boolean {
        val sent = channel.send("sync", JSONObject().put("u", me.id))
        if (!sent) {
            pendingPeerSync = true
            main.post { if (!closed) channel.check() }
        } else {
            pendingPeerSync = false
        }
        return sent
    }

    private var flushWaits = 0

    private fun scheduleFlush(hint: Boolean = false, delayMs: Long = 650) {
        if (hint) hintAfterFlush = true
        if (flushQueued || closed) return
        flushQueued = true
        main.postDelayed({
            flushQueued = false
            // Wait for the pen to lift, but not for long: the save is the others' safety net.
            if (out != null && !closed && ++flushWaits <= 4) {
                scheduleFlush(delayMs = 350)
                return@postDelayed
            }
            flushWaits = 0
            scope.launch {
                try {
                    flush()
                } catch (e: Exception) {
                    Log.w("NoteTaker", "collab flush failed", e)
                    store.save()
                    scheduleFlush(delayMs = 4000)
                }
            }
        }, delayMs)
    }

    /** Sends the outbox to the database. */
    private suspend fun flush() = flushLock.withLock {
        if (!Supabase.configured) return@withLock
        val snapshot = synchronized(store.outbox) {
            if (store.outbox.isEmpty()) return@withLock
            LinkedHashMap(store.outbox)
        }
        val byPage = snapshot.entries.groupBy { it.value.first }
        for ((key, entries) in byPage) {
            val pageId = store.pageOf(key)
            val items: Map<Long, PageItem> = if (pageId == null) emptyMap() else
                (session.content(pageId)?.items ?: repo.loadContent(notebookId, pageId).items).associateBy { it.id }
            for ((id, v) in entries) if (!v.second) (items[id] as? ImageItem)?.let { ensureImageUrl(it) }
            // Off the main thread: this runs while the pen may be writing.
            val encoded = withContext(Dispatchers.Default) {
                entries.associate { (id, v) -> id to if (v.second) null else items[id]?.let { Wire.encode(it, imgUrl) } }
            }
            var put = JSONArray()
            var del = JSONArray()
            for ((id, v) in entries) {
                val data = encoded[id]
                if (data == null && !v.second && items[id] != null) continue
                if (data != null) {
                    put.put(JSONObject().put("id", id.toString()).put("page", key).put("data", data))
                    pushedIds[id] = true
                } else del.put(id.toString())
                if (put.length() + del.length() >= 150) {
                    send(put, del)
                    put = JSONArray()
                    del = JSONArray()
                }
            }
            send(put, del)
        }
        // Drop what was sent, unless it changed again meanwhile (a new entry then, even if it looks the same).
        synchronized(store.outbox) {
            for ((id, v) in snapshot) if (store.outbox[id] === v) store.outbox.remove(id)
        }
        store.save()
        if (hintAfterFlush) {
            hintAfterFlush = false
            notifyPeersSync()
        }
        scheduleBoardSync()
        if (recheck && store.outbox.isEmpty()) {
            recheck = false
            pushedIds.clear() // re-read even our own items: the server's copy may be the collaborator's
            main.postDelayed({ requestSync() }, 300)
        }
    }

    private suspend fun send(put: JSONArray, del: JSONArray) {
        if (put.length() == 0 && del.length() == 0) return
        Supabase.rpc("nt_apply", JSONObject().put("p_code", store.code).put("p_put", put).put("p_del", del), me.id)
    }

    // ================================================================ realtime

    private fun onStatus(connected: Boolean) {
        _status.value = if (connected) Status.LIVE else Status.OFFLINE
        if (connected) {
            sendLive(force = true)
            requestSync()
            if (store.outbox.isNotEmpty()) scheduleFlush(hint = true, delayMs = 0L)
            else if (pendingPeerSync) notifyPeersSync()
        }
    }

    private fun onBroadcast(event: String, p: JSONObject) {
        val u = p.optString("u")
        if (u == me.id || closed) return
        when (event) {
            "ops" -> {
                val key = p.optString("pg")
                val rows = JSONArray()
                p.optJSONArray("put")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.getJSONObject(i)
                        rows.put(JSONObject().put("id", o.optString("id")).put("page", key).put("data", o.optJSONObject("data")))
                    }
                }
                p.optJSONArray("del")?.let { a ->
                    for (i in 0 until a.length()) rows.put(JSONObject().put("id", a.optString(i)).put("page", key).put("del", true))
                }
                scope.launch { applyLock.withLock { applyItems(rows, isBroadcast = true) } }
            }
            "sync" -> requestSync()
            // An older version was brought back: it also replaces what was written live just before.
            "restored" -> { liveEdits.clear(); requestSync() }
            "live" -> onLive(u, p)
            "bye" -> { peerMap.remove(u)?.let { onActivity(it, null) }; publishPeers(); view.redrawOverlay() }
            "react" -> {
                floats += Float2(p.optString("e", "👍"), p.optString("pg"), p.optDouble("x").toFloat(), p.optDouble("y").toFloat(), System.currentTimeMillis())
                view.redrawOverlay()
            }
        }
    }

    // ---------------------------------------------------------------- peers (incoming live)

    private class LiveStroke(val pageKey: String, val kind: PenKind, val color: Int, val size: Float) {
        val pts = ArrayList<Float>() // x, y pairs
        var shown = 0f
        var ended = 0L
    }

    private class Peer(val id: String) {
        var name = ""
        var color = CollabConfig.PEER_COLORS[0]
        var seen = 0L
        var vpKey: String? = null
        var vpY = 0f
        var vpX: Float? = null
        var curKey: String? = null
        var curX = 0f
        var curY = 0f
        var curAt = 0L
        var sx = Float.NaN
        var sy = Float.NaN
        val strokes = LinkedHashMap<String, LiveStroke>()
        /** What they're doing right now (web "act"): moving items, drawing a shape/connector/frame, typing. */
        var act: JSONObject? = null
        var actAt = 0L
        var mvPage: Long? = null
        var mvIds: Set<Long> = emptySet()
        val mvShown = FloatArray(5) // s, ox, oy, dx, dy (eased)
    }

    private class Float2(val e: String, val pageKey: String, val x: Float, val y: Float, val t0: Long)
    private val floats = ArrayList<Float2>()
    private val peerRenderer = com.anik.notetaker.ink.ItemRenderer()

    private fun onActivity(peer: Peer, a: JSONObject?) {
        peer.actAt = System.currentTimeMillis()
        val isMove = a != null && a.optString("k") == "mv"
        if (!isMove && peer.mvPage != null) { view.setRemoteHidden(peer.mvPage!!, null); peer.mvPage = null; peer.mvIds = emptySet() }
        if (isMove) {
            val pid = store.pageOf(a!!.optString("pg")) ?: return
            val m = a.optJSONObject("m") ?: return
            val ids = a.optJSONArray("ids")
            if (ids != null) {
                val set = (0 until ids.length()).mapNotNull { ids.optString(it).toLongOrNull() }.toSet()
                if (peer.mvPage == null || set != peer.mvIds) {
                    peer.mvPage?.let { if (it != pid) view.setRemoteHidden(it, null) }
                    peer.mvPage = pid; peer.mvIds = set
                    // connectors joined to the moving items are repainted with the page when the move lands
                    view.setRemoteHidden(pid, set)
                    peer.mvShown[0] = m.optDouble("s", 1.0).toFloat(); peer.mvShown[1] = m.optDouble("ox").toFloat()
                    peer.mvShown[2] = m.optDouble("oy").toFloat(); peer.mvShown[3] = m.optDouble("dx").toFloat(); peer.mvShown[4] = m.optDouble("dy").toFloat()
                }
            }
            if (peer.mvPage == null) return
        }
        peer.act = a
    }

    private val peerMap = LinkedHashMap<String, Peer>()

    private val recentlyDoneIds = object : LinkedHashMap<String, Boolean>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 256
    }

    private fun onLive(u: String, p: JSONObject) {
        val peer = peerMap.getOrPut(u) { Peer(u) }
        val isNew = peer.seen == 0L
        peer.seen = System.currentTimeMillis()
        val nameChanged = peer.name != p.optString("n", "Guest")
        peer.name = p.optString("n", "Guest")
        peer.color = p.optInt("c", peer.color)
        p.optJSONObject("vp")?.let { vp ->
            val changed = peer.vpKey != vp.optString("pg") || kotlin.math.abs(peer.vpY - vp.optDouble("y").toFloat()) > 1f
            peer.vpKey = vp.optString("pg"); peer.vpY = vp.optDouble("y").toFloat()
            peer.vpX = if (vp.has("x")) vp.optDouble("x").toFloat() else null
            if (changed && _following.value == u) followTo(peer)
            if (changed) publishPeers()
        }
        if (p.has("act")) onActivity(peer, p.optJSONObject("act"))
        p.optJSONObject("cur")?.let { c ->
            peer.curKey = c.optString("pg"); peer.curX = c.optDouble("x").toFloat(); peer.curY = c.optDouble("y").toFloat()
            peer.curAt = System.currentTimeMillis()
        }
        p.optJSONObject("s")?.let { s ->
            val sid = s.optString("id")
            if (sid in recentlyDoneIds) return@let
            val st = peer.strokes.getOrPut(sid) {
                LiveStroke(s.optString("pg"), PenKind.of(s.optInt("k")), s.optInt("c"), s.optDouble("sz", 4.0).toFloat())
            }
            val pts = s.optJSONArray("p")
            if (pts != null) for (i in 0 until pts.length() / 3) {
                st.pts += pts.optDouble(i * 3).toFloat(); st.pts += pts.optDouble(i * 3 + 1).toFloat()
            }
            if (st.pts.size >= 2) {
                peer.curKey = st.pageKey; peer.curX = st.pts[st.pts.size - 2]; peer.curY = st.pts[st.pts.size - 1]
                peer.curAt = System.currentTimeMillis()
            }
            if (s.optBoolean("e")) st.ended = System.currentTimeMillis()
        }
        if (isNew || nameChanged) publishPeers()
        view.redrawOverlay()
    }

    private fun liveDone(itemId: Long) {
        val sid = itemId.toString()
        recentlyDoneIds[sid] = true
        for (peer in peerMap.values) {
            if (peer.strokes.remove(sid) != null) view.redrawOverlay()
            if (itemId in peer.mvIds) onActivity(peer, null) // the move landed
        }
    }

    private fun publishPeers() {
        _peers.value = peerMap.values.filter { it.seen > 0 }.map { PeerInfo(it.id, it.name, it.color, it.vpKey?.let(store::pageOf)) }
    }

    private fun followTo(peer: Peer) {
        val pid = peer.vpKey?.let(store::pageOf) ?: return
        view.centerOn(pid, peer.vpY, peer.vpX)
    }

    // ---------------------------------------------------------------- outgoing live

    private class OutStroke(val pageKey: String, val id: Long, val kind: PenKind, val color: Int, val size: Float) {
        val pts = ArrayList<Float>() // x, y, pressure
        var sent = 0
        var ended = false
        var lastX = Float.NaN
        var lastY = Float.NaN
    }

    private var out: OutStroke? = null
    private var curKey: String? = null
    private var curX = 0f
    private var curY = 0f
    private var curDirty = false
    private var lastVpPid = -1L
    private var lastVpX = Long.MIN_VALUE
    private var lastVpY = Long.MIN_VALUE
    private var lastSent = 0L
    private var lastPrune = 0L
    private var lastActivity = System.currentTimeMillis()

    private val sink = object : NoteCanvasView.LiveSink {
        override fun strokeStart(pageId: Long, strokeId: Long, kind: PenKind, color: Int, size: Float) {
            val wasIdle = System.currentTimeMillis() - lastActivity > 120_000L
            lastActivity = System.currentTimeMillis()
            val key = ensurePageKey(pageId) ?: return
            out?.let {
                if (!it.ended) it.ended = true
                sendLive(force = true)
            }
            out = OutStroke(key, strokeId, kind, color, size)
            if (wasIdle) {
                main.removeCallbacks(ticker)
                main.postDelayed(ticker, TICK_MS)
            }
        }

        override fun strokePoint(x: Float, y: Float, pressure: Float, flush: Boolean) {
            val now = System.currentTimeMillis()
            lastActivity = now
            val s = out ?: return
            if (s.ended) return
            val isFirst = s.pts.isEmpty()
            if (isFirst || s.lastX.isNaN() || hypot(x - s.lastX, y - s.lastY) >= 1.2f) {
                s.lastX = x; s.lastY = y
                s.pts += r1(x); s.pts += r1(y); s.pts += (pressure.coerceIn(0f, 1f) * 100f).toInt() / 100f
            }
            if (flush && s.pts.size > s.sent && (s.sent == 0 || now - lastSent >= LIVE_MS)) {
                sendLive(force = s.sent == 0)
            }
        }

        override fun strokeEnd() {
            lastActivity = System.currentTimeMillis()
            val s = out ?: return
            s.ended = true
            sendLive(force = true)
        }

        override fun cursor(pageId: Long, x: Float, y: Float) {
            val now = System.currentTimeMillis()
            val wasIdle = now - lastActivity > 120_000L
            lastActivity = now
            val key = ensurePageKey(pageId) ?: return
            curKey = key; curX = r1(x); curY = r1(y); curDirty = true
            if (wasIdle) {
                main.removeCallbacks(ticker)
                main.postDelayed(ticker, TICK_MS)
            }
            if (now - lastSent >= 45L) sendLive()
        }
    }

    private fun r1(v: Float) = Math.round(v * 10f) / 10f

    /** 100.1f.toDouble() is written as 100.0999984741211: round as a double to keep messages small. */
    private fun short(v: Float, scale: Int): Double = Math.round(v * scale) / scale.toDouble()

    private val ticker = object : Runnable {
        override fun run() {
            if (closed) return
            sendLive()
            val now = System.currentTimeMillis()
            if (now - lastPrune >= 500L) {
                lastPrune = now
                prune()
            }
            val isIdle = now - lastActivity > 120_000L
            main.postDelayed(this, if (isIdle) 500L else TICK_MS)
        }
    }

    private fun sendLive(force: Boolean = false) {
        if (!channel.isConnected) return
        val now = System.currentTimeMillis()
        val vpData = view.viewport()
        val vpKey = vpData?.let { (pid, _, _) -> store.keyOf(pid) }
        val vpPid = if (vpKey != null) vpData.first else -1L
        val vpX = if (vpKey != null) Math.round(vpData.third).toLong() else Long.MIN_VALUE
        val vpY = if (vpKey != null) Math.round(vpData.second).toLong() else Long.MIN_VALUE
        val vpChanged = vpPid != lastVpPid || vpX != lastVpX || vpY != lastVpY
        if (vpChanged) lastActivity = now
        val s = out
        val strokeNews = s != null && (s.pts.size > s.sent || s.ended)
        val isIdle = now - lastActivity > 120_000L
        val keepAlive = now - lastSent > (if (isIdle) 8_000L else 3000L)
        if (!force && !strokeNews && !curDirty && !vpChanged && !keepAlive) return
        // Stream wet ink up to 50 messages/s while writing; cursor-only up to ~22/s.
        if (!force && s?.ended != true && (now - lastSent < (if (strokeNews) LIVE_MS else 45L) || channel.isBusy)) return
        val msg = JSONObject().put("u", me.id).put("n", displayName).put("c", me.color)
        if ((force || keepAlive) && me.avatar.isNotBlank()) msg.put("a", me.avatar)
        if (vpKey != null && (vpChanged || force || keepAlive)) {
            msg.put("vp", JSONObject().put("pg", vpKey).put("y", vpY).put("x", vpX))
        }
        if (curDirty && curKey != null) msg.put("cur", JSONObject().put("pg", curKey).put("x", short(curX, 10)).put("y", short(curY, 10)))
        if (s != null && strokeNews) {
            val arr = JSONArray()
            for (i in s.sent until s.pts.size) arr.put(short(s.pts[i], if (i % 3 == 2) 100 else 10))
            msg.put("s", JSONObject().put("id", s.id.toString()).put("pg", s.pageKey).put("k", s.kind.ordinal)
                .put("c", s.color).put("sz", short(s.size, 100)).put("p", arr).put("e", s.ended))
            s.sent = s.pts.size
            if (s.ended) out = null
        }
        curDirty = false
        lastVpPid = vpPid
        lastVpX = vpX
        lastVpY = vpY
        lastSent = now
        channel.send("live", msg)
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        var changed = false
        val it = peerMap.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (now - p.seen > 10_000) { onActivity(p, null); it.remove(); changed = true; continue }
            if (p.act != null && now - p.actAt > 4000) { onActivity(p, null); view.redrawOverlay() }
            // A finished stroke stays until the real one arrives (or 3 s, if that message was lost).
            if (p.strokes.values.removeAll { it.ended > 0 && now - it.ended > 3000 }) view.redrawOverlay()
        }
        if (changed) {
            val f = _following.value
            if (f != null && f !in peerMap) _following.value = null
            publishPeers()
            view.redrawOverlay()
        }
    }

    // ---------------------------------------------------------------- drawing peers

    private val m = Matrix()
    private val pt = FloatArray(2)
    private val path = Path()
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); typeface = Typeface.DEFAULT_BOLD }
    private val arrow = Path()
    private val rect = RectF()

    private fun drawPeers(canvas: Canvas) {
        if (peerMap.isEmpty() && floats.isEmpty()) return
        val d = view.resources.displayMetrics.density
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        val margin = 80f * d
        var animating = false
        val now = System.currentTimeMillis()

        // In crowded rooms (e.g. 20+ peers), only render the 16 most recently active peers to maintain 144Hz
        val peersToDraw = if (peerMap.size > 16) {
            peerMap.values.sortedByDescending { it.curAt.coerceAtLeast(it.seen) }.take(16)
        } else {
            peerMap.values
        }

        for (peer in peersToDraw) {
            for (st in peer.strokes.values) {
                val pid = store.pageOf(st.pageKey) ?: continue
                if (!view.isPageVisible(pid)) continue
                if (!view.pageMatrix(pid, m)) continue
                val total = st.pts.size / 2
                if (total == 0) continue
                // Draw all received wet-ink points immediately with zero artificial catch-up delay.
                st.shown = total.toFloat()
                val n = total.coerceAtLeast(1)
                path.rewind()
                if (n == 1) {
                    path.moveTo(st.pts[0], st.pts[1])
                    path.lineTo(st.pts[0] + 0.1f, st.pts[1])
                } else if (n == 2) {
                    path.moveTo(st.pts[0], st.pts[1])
                    path.lineTo(st.pts[2], st.pts[3])
                } else {
                    path.moveTo(st.pts[0], st.pts[1])
                    var i = 1
                    while (i < n - 1) {
                        val xc = (st.pts[i * 2] + st.pts[(i + 1) * 2]) / 2f
                        val yc = (st.pts[i * 2 + 1] + st.pts[(i + 1) * 2 + 1]) / 2f
                        path.quadTo(st.pts[i * 2], st.pts[i * 2 + 1], xc, yc)
                        i++
                    }
                    path.lineTo(st.pts[(n - 1) * 2], st.pts[(n - 1) * 2 + 1])
                }
                canvas.save()
                canvas.concat(m)
                inkPaint.color = st.kind.paintColor(st.color)
                inkPaint.strokeWidth = when (st.kind) {
                    PenKind.FOUNTAIN, PenKind.PENCIL -> st.size * 0.75f
                    else -> st.size
                }
                inkPaint.pathEffect = if (st.kind == PenKind.DASHED) DashPathEffect(floatArrayOf(st.size * 3f, st.size * 2.5f), 0f) else null
                canvas.drawPath(path, inkPaint)
                canvas.restore()
            }
            drawActivity(canvas, peer, d)?.let { if (it) animating = true }
            val key = peer.curKey ?: continue
            if (now - peer.curAt > 6000) continue
            val pid = store.pageOf(key) ?: continue
            if (!view.isPageVisible(pid)) continue
            if (!view.pageMatrix(pid, m)) continue
            pt[0] = peer.curX; pt[1] = peer.curY
            m.mapPoints(pt)
            if (peer.sx.isNaN() || hypot(pt[0] - peer.sx, pt[1] - peer.sy) > 600f * d) { peer.sx = pt[0]; peer.sy = pt[1] }
            peer.sx += (pt[0] - peer.sx) * 0.8f
            peer.sy += (pt[1] - peer.sy) * 0.8f
            if (hypot(pt[0] - peer.sx, pt[1] - peer.sy) > 0.5f) animating = true
            // Viewport culling: only draw cursor if it is on-screen
            if (peer.sx >= -margin && peer.sx <= vw + margin && peer.sy >= -margin && peer.sy <= vh + margin) {
                drawCursor(canvas, peer.sx, peer.sy, peer.color, peer.name, d)
            }
        }
        if (drawFloats(canvas, d)) animating = true
        if (animating) view.redrawOverlay()
    }

    /** Draws a peer's in-progress action; returns true while it still needs frames. */
    private fun drawActivity(canvas: Canvas, peer: Peer, d: Float): Boolean? {
        val a = peer.act ?: return null
        val pid = store.pageOf(a.optString("pg")) ?: return null
        if (!view.pageMatrix(pid, m)) return null
        var anim = false
        canvas.save()
        canvas.concat(m)
        when (a.optString("k")) {
            "mv" -> {
                val t = a.optJSONObject("m")
                if (t != null && peer.mvPage == pid) {
                    val target = floatArrayOf(t.optDouble("s", 1.0).toFloat(), t.optDouble("ox").toFloat(), t.optDouble("oy").toFloat(), t.optDouble("dx").toFloat(), t.optDouble("dy").toFloat())
                    for (i in 0 until 5) { peer.mvShown[i] += (target[i] - peer.mvShown[i]) * 0.4f; if (kotlin.math.abs(target[i] - peer.mvShown[i]) > 0.05f) anim = true }
                    val (sc, ox, oy, dx, dy) = peer.mvShown.toList()
                    val all = session.content(pid)?.items ?: emptyList()
                    val moving = all.filter { it.id in peer.mvIds }
                    val mm = Matrix(m).apply { preTranslate(ox + dx, oy + dy); preScale(sc, sc); preTranslate(-ox, -oy) }
                    canvas.translate(ox + dx, oy + dy); canvas.scale(sc, sc); canvas.translate(-ox, -oy)
                    peerRenderer.drawItems(canvas, moving, mm, false, all)
                }
            }
            "sh" -> a.optJSONArray("st")?.let { strokes ->
                inkPaint.color = PenKind.of(a.optInt("kd")).paintColor(a.optInt("c")); inkPaint.strokeWidth = a.optDouble("sz", 4.0).toFloat(); inkPaint.pathEffect = null
                for (i in 0 until strokes.length()) {
                    val pts = strokes.optJSONArray(i) ?: continue
                    path.rewind()
                    for (j in 0 until pts.length() / 2) { val x = pts.optDouble(j * 2).toFloat(); val y = pts.optDouble(j * 2 + 1).toFloat(); if (j == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                    canvas.drawPath(path, inkPaint)
                }
            }
            "cn" -> {
                inkPaint.color = a.optInt("c", 0xFF5F6368.toInt()); inkPaint.strokeWidth = a.optDouble("s", 3.0).toFloat(); inkPaint.pathEffect = null
                canvas.drawLine(a.optDouble("ax").toFloat(), a.optDouble("ay").toFloat(), a.optDouble("bx").toFloat(), a.optDouble("by").toFloat(), inkPaint)
            }
            "fr" -> {
                inkPaint.color = peer.color; inkPaint.strokeWidth = 2f / view.zoomScale
                inkPaint.pathEffect = DashPathEffect(floatArrayOf(6f / view.zoomScale, 4f / view.zoomScale), 0f)
                val x = a.optDouble("x").toFloat(); val y = a.optDouble("y").toFloat()
                canvas.drawRect(x, y, x + a.optDouble("w").toFloat(), y + a.optDouble("h").toFloat(), inkPaint)
                inkPaint.pathEffect = null
            }
            "tx" -> {
                val x = a.optDouble("x").toFloat(); val y = a.optDouble("y").toFloat(); val w = a.optDouble("w", 300.0).toFloat()
                val v = a.optString("v")
                val box: RectF
                if (a.optInt("st") == 1) {
                    val h = a.optDouble("h", 150.0).toFloat()
                    peerRenderer.drawSticky(canvas, com.anik.notetaker.ink.StickyItem(-7L, x, y, w, h, a.optInt("c"), a.optDouble("ss", 20.0).toFloat(), v, a.optInt("f", 0)))
                    box = RectF(x - 3, y - 3, x + w + 3, y + h + 3)
                } else {
                    val t = com.anik.notetaker.ink.TextItem(-(v.hashCode().toLong() and 0xFFFFFFF) - 10, x, y, w, v, a.optDouble("s", 20.0).toFloat(), a.optInt("c", 0xFF111111.toInt()), a.optBoolean("b"), a.optInt("f", 0))
                    peerRenderer.drawText(canvas, t)
                    box = RectF(x - 4, y - 2, x + w + 4, y + t.measuredHeight + 2)
                }
                inkPaint.color = peer.color; inkPaint.strokeWidth = 2f / view.zoomScale
                inkPaint.pathEffect = DashPathEffect(floatArrayOf(6f / view.zoomScale, 4f / view.zoomScale), 0f)
                canvas.drawRect(box, inkPaint); inkPaint.pathEffect = null
                anim = true
            }
        }
        canvas.restore()
        return anim
    }

    private fun drawFloats(canvas: Canvas, d: Float): Boolean {
        if (floats.isEmpty()) return false
        val now = System.currentTimeMillis()
        floats.removeAll { now - it.t0 > 1800 }
        label.textAlign = Paint.Align.CENTER
        for (f in floats) {
            val pid = store.pageOf(f.pageKey) ?: continue
            if (!view.pageMatrix(pid, m)) continue
            pt[0] = f.x; pt[1] = f.y; m.mapPoints(pt)
            val k = (now - f.t0) / 1800f
            label.textSize = 40f * d; label.alpha = (minOf(1f, (1 - k) * 2) * 255).toInt()
            canvas.drawText(f.e, pt[0] + kotlin.math.sin(k * 9f) * 12f * d, pt[1] - k * 170f * d, label)
        }
        label.alpha = 255; label.textAlign = Paint.Align.LEFT
        return floats.isNotEmpty()
    }

    private fun drawCursor(canvas: Canvas, x: Float, y: Float, color: Int, name: String, d: Float) {
        arrow.rewind()
        arrow.moveTo(x, y)
        arrow.lineTo(x + 4f * d, y + 15f * d)
        arrow.lineTo(x + 7.5f * d, y + 9.5f * d)
        arrow.lineTo(x + 14f * d, y + 8f * d)
        arrow.close()
        fill.color = color
        outline.strokeWidth = 1.5f * d
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, outline)
        label.textSize = 12f * d
        val tw = label.measureText(name)
        rect.set(x + 12f * d, y + 14f * d, x + 12f * d + tw + 14f * d, y + 34f * d)
        canvas.drawRoundRect(rect, 10f * d, 10f * d, fill)
        canvas.drawText(name, rect.left + 7f * d, rect.bottom - 6f * d, label)
    }

    companion object {
        const val TICK_MS = 10L
        /** How long a session stays connected after leaving the app. */
        const val BACKGROUND_KEEP_MS = 2 * 60 * 60 * 1000L
        /** Realtime messages are limited in size; bigger edits are fetched from the database instead. */
        const val MAX_BROADCAST = 120_000

        /** Wet ink goes out at most this often. Faster floods the connection and arrives later, in bursts. */
        const val LIVE_MS = 20L
        /** An edit received live beats older database rows for this long (the server hints if it's saved later than 4 s). */
        const val OPS_GUARD_MS = 6_000L

        private val joinMutex = Mutex()
        private val joiningMap = ConcurrentHashMap<String, Deferred<Long>>()
        private val activeSessions = ConcurrentHashMap<Long, CollabSession>()

        fun activeSession(notebookId: Long): CollabSession? = activeSessions[notebookId]

        /** Downloads a shared image or background into this notebook's images folder (once); returns the local file name. */
        suspend fun downloadSharedFile(repo: Repository, notebookId: Long, store: CollabStore, url: String, prefix: String): String? {
            store.files.entries.firstOrNull { it.value == url && (it.key.startsWith("img:") || it.key.startsWith("bg:")) }
                ?.let { e ->
                    val name = e.key.substringAfter(':')
                    if (repo.imageFile(notebookId, name).exists()) return name
                }
            val bytes = runCatching { Supabase.download(url) }.getOrElse { Log.w("NoteTaker", "download $url", it); return null }
            val ext = url.substringAfterLast('.', "jpg").takeIf { it.length <= 4 } ?: "jpg"
            val name = "shared-" + CollabStore.randomKey(12) + "." + ext
            withContext(Dispatchers.IO) { repo.imageFile(notebookId, name).writeBytes(bytes) }
            store.files["$prefix:$name"] = url
            store.save()
            return name
        }

        fun shareLink(code: String): String =
            if (CollabConfig.WEB_URL.isBlank()) code else "${CollabConfig.WEB_URL.trimEnd('/')}/#$code"

        fun colorFor(id: String): Int = CollabConfig.PEER_COLORS[(id.hashCode() and 0x7fffffff) % CollabConfig.PEER_COLORS.size]

        /**
         * Makes sure the board exists on the current backend. If it doesn't (it was shared on a
         * previous one), it is created again under the same code, so old links keep working, and
         * everything is marked for upload. Returns true if it had to be created.
         */
        private suspend fun ensureBoard(store: CollabStore, title: String): Boolean {
            if (Supabase.rpc("nt_board", JSONObject().put("p_code", store.code)).trim() != "null") return false
            Log.i("NoteTaker", "board missing on this backend: uploading it again")
            // Saved before creating, so an interrupted upload starts over instead of looking finished.
            store.uploaded = false
            store.since = null
            store.pageRows.clear()
            store.files.clear() // these URLs point at the previous backend
            store.save()
            Supabase.rpc("nt_create_board", JSONObject().put("p_code", store.code).put("p_title", title))
            return true
        }

        /** Creates or retrieves the shared board for a notebook and returns its store (uploading happens on start). */
        suspend fun share(repo: Repository, notebookId: Long, title: String): CollabStore {
            val existing = CollabStore.load(repo.notebookDir(notebookId))
            if (existing != null) {
                if (!ensureBoard(existing, title)) {
                    runCatching { Supabase.rpc("nt_rename_board", JSONObject().put("p_code", existing.code).put("p_title", title)) }
                }
                RealtimeSync.broadcastBoardAdded(existing.code, title)
                return existing
            }
            val code = CollabStore.newCode()
            Supabase.rpc("nt_create_board", JSONObject().put("p_code", code).put("p_title", title))
            RealtimeSync.broadcastBoardAdded(code, title)
            return CollabStore.create(repo.notebookDir(notebookId), code)
        }

        /** The local notebook already linked to [code], if any (not in the trash). */
        suspend fun localNotebook(repo: Repository, code: String): Long? = withContext(Dispatchers.IO) {
            val norm = code.trim().lowercase()
            repo.root.listFiles()?.firstNotNullOfOrNull { dir ->
                val id = dir.name.toLongOrNull() ?: return@firstNotNullOfOrNull null
                val storeCode = CollabStore.load(dir)?.code?.trim()?.lowercase() ?: return@firstNotNullOfOrNull null
                if (storeCode != norm) return@firstNotNullOfOrNull null
                repo.dao.notebook(id)?.takeIf { !it.trashed }?.id
            }
        }

        /** Deduplicates notebooks that share the same collaboration code or redundant empty duplicates. */
        suspend fun deduplicateNotebooks(repo: Repository) = withContext(Dispatchers.IO) {
            runCatching {
                val allNotebooks = repo.dao.notebooks().firstOrNull() ?: return@runCatching
                val nonTrashed = allNotebooks.filter { !it.trashed }

                // 1. Group by collab code
                val codeMap = HashMap<String, MutableList<com.anik.notetaker.data.Notebook>>()
                for (nb in nonTrashed) {
                    val code = CollabStore.load(repo.notebookDir(nb.id))?.code?.trim()?.lowercase()
                    if (!code.isNullOrBlank()) {
                        codeMap.getOrPut(code) { mutableListOf() }.add(nb)
                    }
                }

                for ((c, list) in codeMap) {
                    if (list.size > 1) {
                        // Pick the best one: highest page count + content size, then newest updatedAt
                        val scores = list.associate { nb ->
                            val pages = repo.dao.pages(nb.id)
                            val totalSize = pages.sumOf { p -> repo.pageFile(nb.id, p.id).length() }
                            nb.id to (pages.size * 1_000_000L + totalSize)
                        }
                        val sorted = list.sortedWith(
                            compareByDescending<com.anik.notetaker.data.Notebook> { scores[it.id] ?: 0L }
                                .thenByDescending { it.updatedAt }
                        )
                        val keep = sorted.first()
                        val duplicates = sorted.drop(1)
                        Log.i("NoteTaker", "Deduplicating code $c: keeping ${keep.id} (${keep.title}), deleting ${duplicates.map { it.id }}")
                        for (dup in duplicates) {
                            repo.deleteForever(dup)
                        }
                    }
                }

                // 2. Look for redundant empty duplicates with the exact same title where one has content and one has 0 pages
                val titleMap = HashMap<String, MutableList<com.anik.notetaker.data.Notebook>>()
                val remaining = repo.dao.notebooks().firstOrNull()?.filter { !it.trashed } ?: emptyList()
                val remainingCounts = remaining.associate { it.id to repo.dao.pageCount(it.id) }
                for (nb in remaining) {
                    val t = nb.title.trim().lowercase()
                    if (t.isNotBlank()) titleMap.getOrPut(t) { mutableListOf() }.add(nb)
                }

                for ((_, list) in titleMap) {
                    if (list.size > 1) {
                        val withPages = list.filter { (remainingCounts[it.id] ?: 0) > 0 }
                        val empty = list.filter { (remainingCounts[it.id] ?: 0) == 0 }
                        if (withPages.isNotEmpty() && empty.isNotEmpty()) {
                            for (e in empty) {
                                Log.i("NoteTaker", "Removing empty duplicate notebook ${e.id} (${e.title})")
                                repo.deleteForever(e)
                            }
                        }
                    }
                }
            }.onFailure { Log.e("NoteTaker", "Error during deduplication", it) }
        }

        /** Joins a board: links existing local notebook or creates a new one idempotently. Returns its id. */
        suspend fun join(repo: Repository, code: String): Long = coroutineScope {
            val normCode = code.trim().lowercase()
            // If already local, return immediately
            val existing = localNotebook(repo, normCode)
            if (existing != null) return@coroutineScope existing

            // De-duplicate concurrent joins for the same code
            var deferred = joiningMap[normCode]
            if (deferred == null) {
                val newDeferred = async(Dispatchers.IO) {
                    joinMutex.withLock {
                        // Double-check under lock
                        val lockedLocal = localNotebook(repo, normCode)
                        if (lockedLocal != null) return@withLock lockedLocal

                        val raw = runCatching { Supabase.rpc("nt_join", JSONObject().put("p_code", normCode)) }
                            .getOrElse { Supabase.rpc("nt_board", JSONObject().put("p_code", normCode)) }
                        require(raw != "null") { "No shared notebook with that code" }
                        val bObj = JSONObject(raw)
                        val title = bObj.optString("title", "Shared notebook").trim()

                        // Check if an unlinked local notebook with the same title already exists
                        val allLocal = repo.dao.notebooks().firstOrNull() ?: emptyList()
                        val matchingLocal = allLocal.firstOrNull { nb ->
                            !nb.trashed && nb.title.trim().equals(title, ignoreCase = true) &&
                                CollabStore.load(repo.notebookDir(nb.id)) == null
                        }

                        val id = if (matchingLocal != null) {
                            Log.i("NoteTaker", "Linking existing local notebook ${matchingLocal.id} ($title) to code $normCode instead of creating duplicate")
                            matchingLocal.id
                        } else {
                            repo.createNotebook(
                                title = title.ifBlank { "Shared notebook" },
                                folderId = null,
                                cover = com.anik.notetaker.data.CoverColors.all[1],
                                template = com.anik.notetaker.data.Template.BLANK,
                                paper = com.anik.notetaker.data.PaperColors.WHITE,
                                size = com.anik.notetaker.data.PageSizes.all.first { !it.infinite },
                                pages = 0
                            )
                        }

                        val store = CollabStore.load(repo.notebookDir(id)) ?: CollabStore.create(repo.notebookDir(id), normCode)
                        store.uploaded = true

                        // Fetch pages and items from Supabase state so pages and content are populated immediately
                        runCatching {
                            val rawState = Supabase.rpc("nt_state", JSONObject().put("p_code", normCode))
                            if (rawState != "null") {
                                val state = JSONObject(rawState)
                                val pagesArr = state.optJSONArray("pages")
                                val pageKeyToId = mutableMapOf<String, Long>()
                                val existingPages = repo.dao.pages(id).toMutableList()

                                if (pagesArr != null && pagesArr.length() > 0) {
                                    for (i in 0 until pagesArr.length()) {
                                        val r = pagesArr.getJSONObject(i)
                                        if (r.optBoolean("del")) continue
                                        val key = r.getString("key")
                                        val tpl = r.optString("tpl", "BLANK")
                                        val paper = r.optInt("paper", 0)
                                        val w = r.optDouble("w", 1240.0).toFloat()
                                        val h = r.optDouble("h", 1754.0).toFloat()
                                        val inf = r.optBoolean("inf", false)
                                        val bg = r.optString("bg").takeIf { it.startsWith("http") }
                                        val bgFile = bg?.let { downloadSharedFile(repo, id, store, it, "bg") }

                                        val existingPageId = store.pageOf(key)
                                        val pageId = if (existingPageId != null) {
                                            val p = repo.dao.page(existingPageId)
                                            if (p != null) {
                                                val rw = if (inf && p.infinite) max(p.width, w) else w
                                                val nh = if (inf && p.infinite) max(p.height, h) else h
                                                repo.dao.updatePage(p.copy(template = tpl, paperColor = paper, width = rw, height = nh, infinite = inf && bgFile == null, imageFile = bgFile ?: p.imageFile))
                                            }
                                            existingPageId
                                        } else if (existingPages.any { store.keyOf(it.id) == null }) {
                                            val unmapped = existingPages.first { store.keyOf(it.id) == null }
                                            existingPages.remove(unmapped)
                                            val rw = if (inf && unmapped.infinite) max(unmapped.width, w) else w
                                            val nh = if (inf && unmapped.infinite) max(unmapped.height, h) else h
                                            repo.dao.updatePage(unmapped.copy(position = i, template = tpl, paperColor = paper, width = rw, height = nh, infinite = inf && bgFile == null, imageFile = bgFile ?: unmapped.imageFile))
                                            store.pageKeys[unmapped.id] = key
                                            unmapped.id
                                        } else {
                                            val newId = repo.dao.insertPage(
                                                Page(
                                                    notebookId = id, position = repo.dao.pageCount(id),
                                                    template = tpl, paperColor = paper, width = w, height = h, infinite = inf && bgFile == null, imageFile = bgFile
                                                )
                                            )
                                            store.pageKeys[newId] = key
                                            newId
                                        }
                                        store.pageRows[key] = r.toString()
                                        pageKeyToId[key] = pageId
                                    }
                                }
                                val itemsArr = state.optJSONArray("items")
                                if (itemsArr != null && itemsArr.length() > 0) {
                                    val files = HashMap<String, String>()
                                    for (j in 0 until itemsArr.length()) {
                                        val itemObj = itemsArr.getJSONObject(j)
                                        if (itemObj.optBoolean("del")) continue
                                        val d = itemObj.optJSONObject("data") ?: continue
                                        if (d.optString("t") == "img") {
                                            val url = d.optString("u")
                                            if (url.startsWith("http") && url !in files) {
                                                downloadSharedFile(repo, id, store, url, "img")?.let { files[url] = it }
                                            }
                                        }
                                    }
                                    val itemsByPage = mutableMapOf<Long, MutableList<PageItem>>()
                                    for (j in 0 until itemsArr.length()) {
                                        val itemObj = itemsArr.getJSONObject(j)
                                        if (itemObj.optBoolean("del")) continue
                                        val pageKey = itemObj.optString("page")
                                        val pageId = pageKeyToId[pageKey] ?: store.pageOf(pageKey) ?: continue
                                        val itemId = itemObj.optString("id").toLongOrNull() ?: continue
                                        val data = itemObj.optJSONObject("data") ?: continue
                                        val decoded = Wire.decode(itemId, data) { files[it] } ?: continue
                                        itemsByPage.getOrPut(pageId) { mutableListOf() }.add(decoded)
                                    }
                                    for ((pageId, items) in itemsByPage) {
                                        items.filterIsInstance<ImageItem>().forEach { repo.loadImageBitmap(id, it) }
                                        repo.saveContent(id, pageId, items)
                                    }
                                }
                                store.since = state.optString("now").takeIf { it.isNotBlank() } ?: store.since
                            }
                        }

                        // Ensure at least 1 page exists
                        if (repo.dao.pageCount(id) == 0) {
                            repo.addPage(id, 0, null)
                        }

                        store.save()
                        id
                    }
                }
                joiningMap[normCode] = newDeferred
                deferred = newDeferred
            }

            try {
                deferred.await()
            } finally {
                joiningMap.remove(normCode)
            }
        }

        /**
         * Background synchronization for an already joined notebook.
         * Fetches only changes since the last sync when possible, and skips disk/thumbnail work if nothing changed.
         */
        suspend fun syncBackground(repo: Repository, notebookId: Long, code: String) = withContext(Dispatchers.IO) {
            val normCode = CollabStore.parseCode(code) ?: return@withContext
            val store = CollabStore.load(repo.notebookDir(notebookId)) ?: return@withContext

            // If the notebook is currently open in an active CollabSession, trigger a full live sync on it
            val active = activeSessions[notebookId]
            if (active != null) {
                active.requestSync(forceFull = true)
                return@withContext
            }

            val existingPages = repo.dao.pages(notebookId).toMutableList()
            val hasAnyLocal = existingPages.any { p ->
                val f = repo.pageFile(notebookId, p.id)
                f.exists() && f.length() > 28L
            }
            val since = if (hasAnyLocal && store.since != null) {
                runCatching { OffsetDateTime.parse(store.since).minusSeconds(10).toString() }.getOrNull()
            } else null

            val rawState = Supabase.rpc("nt_state", JSONObject().put("p_code", normCode).put("p_since", since ?: JSONObject.NULL))
            if (rawState == "null") return@withContext
            val state = withContext(Dispatchers.Default) { JSONObject(rawState) }
            val pagesArr = state.optJSONArray("pages")
            val pageKeyToId = mutableMapOf<String, Long>()
            var anyChanged = false

            if (pagesArr != null && pagesArr.length() > 0) {
                for (i in 0 until pagesArr.length()) {
                    val r = pagesArr.getJSONObject(i)
                    val key = r.getString("key")
                    val existingPageId = store.pageOf(key)
                    if (r.optBoolean("del")) {
                        if (existingPageId != null) {
                            store.pageKeys.remove(existingPageId)
                            store.pageRows.remove(key)
                            repo.dao.page(existingPageId)?.let { repo.deletePage(it) }
                            anyChanged = true
                        }
                        continue
                    }
                    val tpl = r.optString("tpl", "BLANK")
                    val paper = r.optInt("paper", 0)
                    val w = r.optDouble("w", 1240.0).toFloat()
                    val h = r.optDouble("h", 1754.0).toFloat()
                    val inf = r.optBoolean("inf", false)
                    val bg = r.optString("bg").takeIf { it.startsWith("http") }
                    val bgFile = bg?.let { downloadSharedFile(repo, notebookId, store, it, "bg") }

                    val pageId = if (existingPageId != null) {
                        val p = repo.dao.page(existingPageId)
                        if (p != null) {
                            val rw = if (inf && p.infinite) max(p.width, w) else w
                            val nh = if (inf && p.infinite) max(p.height, h) else h
                            val newInf = inf && bgFile == null
                            val newImg = bgFile ?: p.imageFile
                            if (p.template != tpl || p.paperColor != paper || p.width != rw || p.height != nh || p.infinite != newInf || p.imageFile != newImg) {
                                repo.dao.updatePage(p.copy(template = tpl, paperColor = paper, width = rw, height = nh, infinite = newInf, imageFile = newImg))
                                anyChanged = true
                            }
                        }
                        existingPageId
                    } else if (existingPages.any { store.keyOf(it.id) == null }) {
                        val unmapped = existingPages.first { store.keyOf(it.id) == null }
                        existingPages.remove(unmapped)
                        val rw = if (inf && unmapped.infinite) max(unmapped.width, w) else w
                        val nh = if (inf && unmapped.infinite) max(unmapped.height, h) else h
                        repo.dao.updatePage(unmapped.copy(position = i, template = tpl, paperColor = paper, width = rw, height = nh, infinite = inf && bgFile == null, imageFile = bgFile ?: unmapped.imageFile))
                        store.pageKeys[unmapped.id] = key
                        anyChanged = true
                        unmapped.id
                    } else {
                        val newPageId = repo.dao.insertPage(
                            Page(
                                notebookId = notebookId, position = repo.dao.pageCount(notebookId),
                                template = tpl, paperColor = paper, width = w, height = h, infinite = inf && bgFile == null, imageFile = bgFile
                            )
                        )
                        store.pageKeys[newPageId] = key
                        anyChanged = true
                        newPageId
                    }
                    val rowStr = r.toString()
                    if (store.pageRows[key] != rowStr) {
                        store.pageRows[key] = rowStr
                    }
                    pageKeyToId[key] = pageId
                }
            }

            val itemsArr = state.optJSONArray("items")
            if (itemsArr != null && itemsArr.length() > 0) {
                val files = HashMap<String, String>()
                for (j in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.getJSONObject(j)
                    if (itemObj.optBoolean("del")) continue
                    val d = itemObj.optJSONObject("data") ?: continue
                    if (d.optString("t") == "img") {
                        val url = d.optString("u")
                        if (url.startsWith("http") && url !in files) {
                            downloadSharedFile(repo, notebookId, store, url, "img")?.let { files[url] = it }
                        }
                    }
                }
                val putByPage = mutableMapOf<Long, MutableList<PageItem>>()
                val delByPage = mutableMapOf<Long, MutableSet<Long>>()
                for (j in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.getJSONObject(j)
                    val pageKey = itemObj.optString("page")
                    val pageId = pageKeyToId[pageKey] ?: store.pageOf(pageKey) ?: continue
                    val itemId = itemObj.optString("id").toLongOrNull() ?: continue
                    if (itemObj.optBoolean("del")) {
                        delByPage.getOrPut(pageId) { HashSet() }.add(itemId)
                        continue
                    }
                    val data = itemObj.optJSONObject("data") ?: continue
                    val decoded = Wire.decode(itemId, data) { files[it] } ?: continue
                    putByPage.getOrPut(pageId) { mutableListOf() }.add(decoded)
                }
                val affectedPageIds = (putByPage.keys + delByPage.keys).toSet()
                for (pageId in affectedPageIds) {
                    val puts = putByPage[pageId].orEmpty()
                    val dels = delByPage[pageId].orEmpty()
                    if (since != null) {
                        val content = repo.loadContent(notebookId, pageId)
                        val putIds = puts.mapTo(HashSet()) { it.id }
                        val gone = content.items.filter { it.id in dels || it.id in putIds }
                        if (gone.isNotEmpty() || puts.isNotEmpty()) {
                            content.removeAll(gone)
                            content.addAll(puts)
                            repo.saveContent(notebookId, pageId, content.items)
                            anyChanged = true
                        }
                    } else {
                        repo.saveContent(notebookId, pageId, puts)
                        anyChanged = true
                    }
                }
            }

            val nextSince = state.optString("now").takeIf { it.isNotBlank() } ?: store.since
            if (nextSince != store.since || !store.uploaded || anyChanged) {
                store.since = nextSince
                store.uploaded = true
                store.save()
            }
            if (anyChanged || !repo.thumbFile(notebookId).exists()) {
                if (anyChanged) repo.dao.touchNotebook(notebookId)
                runCatching {
                    val firstPage = repo.pages(notebookId).firstOrNull()
                    if (firstPage != null) {
                        val firstContent = repo.loadContent(notebookId, firstPage.id, imageMaxDim = 720)
                        val widthPx = 360
                        val scale = widthPx / firstPage.width
                        val h = minOf(firstPage.height, firstPage.width * 1.5f)
                        val bmp = Bitmap.createBitmap(widthPx, (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        com.anik.notetaker.ink.ItemRenderer.renderPage(android.graphics.Canvas(bmp), firstPage, firstContent.items, null, scale)
                        repo.thumbFile(notebookId).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                    }
                }
            }
        }
    }
}
