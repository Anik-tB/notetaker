package com.anik.notetaker.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkRemove
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anik.notetaker.KeyBus
import com.anik.notetaker.NoteApp
import com.anik.notetaker.PenPreset
import com.anik.notetaker.ui.isAppDark
import com.anik.notetaker.ui.openInBrowser
import com.anik.notetaker.ink.PenButtonAction
import com.anik.notetaker.ai.StudyAssistant
import com.anik.notetaker.collab.CollabSession
import com.anik.notetaker.collab.CollabStore
import com.anik.notetaker.collab.RealtimeSync
import com.anik.notetaker.collab.Supabase
import org.json.JSONObject
import com.anik.notetaker.data.Exporter
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.data.Template
import com.anik.notetaker.ink.EditorSession
import com.anik.notetaker.ink.InkItem
import com.anik.notetaker.ink.NoteCanvasView
import com.anik.notetaker.ink.Tool
import com.anik.notetaker.ink.ShapeKind
import com.anik.notetaker.ink.TextItem
import com.anik.notetaker.recognition.HandwritingRecognizer
import com.anik.notetaker.scan.ScanFlow
import com.anik.notetaker.ui.ColorPickerDialog
import com.anik.notetaker.ui.ConfirmDialog
import com.anik.notetaker.ui.TextPromptDialog
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun EditorScreen(notebookId: Long, startPageId: Long?, onClose: () -> Unit, onSettings: () -> Unit) {
    val app = NoteApp.instance
    val repo = app.repo
    val prefs = app.prefs
    val context = LocalContext.current
    val activity = LocalActivity.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val notebook by repo.dao.notebookFlow(notebookId).collectAsState(initial = null)
    val pages by repo.pagesFlow(notebookId).collectAsState(initial = null)

    var tools by remember { mutableStateOf(prefs.loadTools().let { if (!it.fingerDrawing) it.copy(fingerDrawing = true) else it }) }
    var presets by remember { mutableStateOf(prefs.presets) }
    var toolBeforeButton by remember { mutableStateOf(Tool.PEN) }
    var zoomMenu by remember { mutableStateOf(false) }
    var pasteAt by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var goToPage by remember { mutableStateOf(false) }
    var linkToPage by remember { mutableStateOf(false) }
    var customColors by remember { mutableStateOf(prefs.customColors) }
    var canUndo by remember { mutableStateOf(false) }
    var canRedo by remember { mutableStateOf(false) }
    var pageIndex by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableIntStateOf(100) }
    var selection by remember { mutableStateOf<NoteCanvasView.SelectionInfo?>(null) }
    var textEdit by remember { mutableStateOf<NoteCanvasView.TextEditState?>(null) }
    var showPages by remember { mutableStateOf(false) }
    var showAi by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showProps by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var menuDrawer by remember { mutableStateOf(false) }
    var styleFor by remember { mutableStateOf<Page?>(null) }
    var deleteFor by remember { mutableStateOf<Page?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var pickColor by remember { mutableStateOf(false) }
    var convertText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf<List<android.net.Uri>?>(null) }
    var scannedAutoCrop by remember { mutableStateOf(false) }
    /** 0…1 when the busy job knows how far it is (PDF export), else null (spinner bar). */
    var busyFrac by remember { mutableStateOf<Float?>(null) }
    var readOnly by remember { mutableStateOf(false) }
    var stylusOnly by remember { mutableStateOf(!tools.fingerDrawing) }
    var toolbarCollapsed by remember { mutableStateOf(false) }
    var pendingScrollTo by remember { mutableStateOf(startPageId) }
    var firstLayout by remember { mutableStateOf(true) }
    val versions = remember { mutableStateMapOf<Long, Int>() }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()

    val session = remember { EditorSession(repo, notebookId, app.appScope) }
    val view = remember { NoteCanvasView(context) }
    var collab by remember { mutableStateOf<CollabSession?>(null) }
    var showCollab by remember { mutableStateOf(false) }
    var collabStarting by remember { mutableStateOf(false) }
    var stickyEdit by remember { mutableStateOf<Pair<Long, com.anik.notetaker.ink.StickyItem>?>(null) }
    var showMinimap by remember { mutableStateOf(false) }
    var viewportInfo by remember { mutableStateOf<NoteCanvasView.ViewportInfo?>(null) }
    var isDualPage by remember { mutableStateOf(view.dualPageMode) }

    fun startCollab(store: CollabStore) {
        collab?.close()
        val account = com.anik.notetaker.collab.Account.user.value
        collab = CollabSession(repo, notebookId, session, view, store,
            CollabSession.Me(prefs.collabId, account?.name ?: prefs.collabName, CollabSession.colorFor(prefs.collabId), account?.avatar ?: "")
        ).also { it.start() }
    }

    fun addPageAfter(page: Page?, showFeedback: Boolean = false) {
        view.finishTextEdit()
        scope.launch {
            val cur = page ?: pages?.getOrNull(pageIndex) ?: session.pages.getOrNull(pageIndex)
            val p = repo.addPage(notebookId, (cur?.position ?: pageIndex) + 1, cur)
            pendingScrollTo = p.id
            if (showFeedback) Toast.makeText(context, "New page added", Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleMinimap() {
        val next = !showMinimap
        showMinimap = next
        viewportInfo = if (next) view.getViewportInfo() else null
    }

    DisposableEffect(Unit) {
        session.recognitionLanguage = prefs.recognitionLang
        session.recognitionEnabled = prefs.recognitionEnabled
        session.onPageChanged = { id, dirty, added ->
            view.onPageContentChanged(id, dirty, added)
            versions[id] = (versions[id] ?: 0) + 1
        }
        session.onUndoState = { u, r -> canUndo = u; canRedo = r }
        session.onPagesChanged = { view.relayout() }
        view.session = session
        view.tools = tools
        view.recognitionLang = prefs.recognitionLang
        view.keepScreenOn = prefs.keepScreenOn
        view.textFont = prefs.textFont
        view.onPasteUri = { _, uri, pt ->
            busy = "Adding image…"; busyFrac = null
            scope.launch {
                try {
                    val r = repo.importImageFile(notebookId, uri) ?: return@launch toast("Couldn't read that image")
                    val bmp = withContext(Dispatchers.IO) { EditorSession.decodeSampled(repo.imageFile(notebookId, r.first), 2600) }
                        ?: return@launch toast("Couldn't read that image")
                    view.insertImage(r.first, bmp, pt)
                    tools = tools.copy(tool = Tool.LASSO)
                } finally { busy = null }
            }
        }
        view.listener = object : NoteCanvasView.Listener {
            override fun onCurrentPage(index: Int) { pageIndex = index }
            override fun onSelection(info: NoteCanvasView.SelectionInfo?) {
                selection = info
                if (info != null) {
                    pasteAt = null
                }
            }
            override fun onPasteMenu(x: Float, y: Float) { pasteAt = androidx.compose.ui.geometry.Offset(x, y) }
            override fun onTextEditing(state: NoteCanvasView.TextEditState?) { textEdit = state }
            override fun onZoom(percent: Int) { zoom = percent }
            override fun onUndoGesture() { session.undo() }
            override fun onRedoGesture() { session.redo() }
            override fun onStickyEdit(pageId: Long, item: com.anik.notetaker.ink.StickyItem) { stickyEdit = pageId to item }
            override fun onPageLink(pageKey: String) {
                val id = collab?.pageIdOf(pageKey)
                val index = session.pages.indexOfFirst { it.id == id }
                if (index >= 0) view.scrollToPage(index, smooth = true) else toast("That page was deleted")
            }
            override fun onUserNavigate() { collab?.let { if (it.following.value != null) it.follow(null) } }
            override fun onViewport(info: NoteCanvasView.ViewportInfo) {
                if (showMinimap) viewportInfo = info
            }
            override fun onShapeFinished() {
                // Keep the active shape tool selected so user can draw multiple shapes seamlessly
            }
            override fun onPenButtonClick() {
                // Focus Pen button click: switch to the button's tool, click again to switch back.
                val target = when (tools.buttonAction) {
                    PenButtonAction.ERASER -> Tool.ERASER
                    PenButtonAction.LASSO -> Tool.LASSO
                    PenButtonAction.HIGHLIGHTER -> Tool.HIGHLIGHTER
                    PenButtonAction.NONE -> return
                }
                tools = if (tools.tool == target) tools.copy(tool = toolBeforeButton)
                else { toolBeforeButton = tools.tool; tools.copy(tool = target) }
            }
        }
        KeyBus.handler = { e ->
            handleKey(
                e, view, session,
                getTools = { tools },
                setTools = { tools = it },
                aiOpen = { showAi },
                onSearch = { showSearch = true },
                onHelp = { showHelp = true },
                onHome = onClose,
                onPages = { showPages = !showPages; if (showPages) showAi = false },
                onAddPage = { addPageAfter(null, showFeedback = true) }
            )
        }
        onDispose {
            collab?.close()
            prefs.saveTools(view.tools)
            session.onPageChanged = { _, _, _ -> }
            session.onPagesChanged = {}
            KeyBus.handler = null
            val idx = view.currentPageIndex
            view.release()
            // Finish saving after the screen is gone, then refresh the library thumbnail.
            app.appScope.launch {
                session.saveNow(syncToDisk = true)
                repo.dao.setLastPage(notebookId, idx)
                val first = session.pages.firstOrNull()
                if (first != null && (session.everChanged || !repo.thumbFile(notebookId).exists())) {
                    runCatching {
                        val bmp = session.thumbnail(first, 360)
                        withContext(Dispatchers.IO) {
                            repo.thumbFile(notebookId).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                        }
                        repo.dao.touchNotebook(notebookId)
                    }
                }
            }
        }
    }

    // Save whenever the app goes to the background.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_PAUSE -> app.appScope.launch { session.saveNow(syncToDisk = true) }
                Lifecycle.Event.ON_STOP -> { view.onHostStop(); collab?.onBackground() }
                // Back from another app: fresh ink layer + repaint (no dark screen), reconnect sharing.
                Lifecycle.Event.ON_START -> { view.onHostStart(); collab?.onResume() }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    // A notebook shared earlier reconnects by itself when opened (or if linked while already open).
    LaunchedEffect(Unit) {
        val store = withContext(Dispatchers.IO) { CollabStore.load(repo.notebookDir(notebookId)) }
        if (store != null && collab == null) startCollab(store)
        RealtimeSync.joinedNotebooks.collect { joinedId ->
            if (joinedId == notebookId && collab == null) {
                val joinedStore = withContext(Dispatchers.IO) { CollabStore.load(repo.notebookDir(notebookId)) }
                if (joinedStore != null && collab == null) startCollab(joinedStore)
            }
        }
    }

    LaunchedEffect(pages) {
        val list = pages ?: return@LaunchedEffect
        session.setPages(list)
        collab?.onLocalPages()
        val target = pendingScrollTo
        if (firstLayout) {
            firstLayout = false
            val idx = target?.let { id -> list.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
                ?: (notebook?.lastPage ?: repo.dao.notebook(notebookId)?.lastPage ?: 0).coerceIn(0, (list.size - 1).coerceAtLeast(0))
            pendingScrollTo = null
            view.doOnLayout { view.scrollToPage(idx) }
        } else if (target != null) {
            val idx = list.indexOfFirst { it.id == target }
            if (idx >= 0) { pendingScrollTo = null; view.post { view.scrollToPage(idx, smooth = true) } }
        }
    }
    LaunchedEffect(tools) { view.tools = tools }
    var prevScribble by remember { mutableStateOf(tools.scribbleEnabled) }
    LaunchedEffect(tools.scribbleEnabled, prefs.recognitionLang) {
        view.recognitionLang = prefs.recognitionLang
        val turnedOn = tools.scribbleEnabled && !prevScribble
        prevScribble = tools.scribbleEnabled
        if (tools.scribbleEnabled) {
            if (!HandwritingRecognizer.isModelReady(prefs.recognitionLang)) {
                Toast.makeText(context, "Downloading handwriting model for Scribble…", Toast.LENGTH_SHORT).show()
                val ok = HandwritingRecognizer.ensureModel(prefs.recognitionLang)
                Toast.makeText(
                    context,
                    if (ok) "Live Scribble ready — write naturally to turn into neat text"
                    else "Handwriting model download failed (check internet)",
                    Toast.LENGTH_LONG,
                ).show()
            } else if (turnedOn) {
                Toast.makeText(context, "Live Scribble ON — write naturally, or scratch over text to erase", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val isDark = isAppDark
    val pagePaper = pages?.getOrNull(pageIndex)?.paperColor ?: PaperColors.WHITE
    val isPageDark = PaperColors.isDark(pagePaper)
    val desk = when {
        isDark && isPageDark -> 0xFF121417.toInt()
        isDark && !isPageDark -> 0xFF1E2024.toInt()
        !isDark && isPageDark -> 0xFFD8DCE3.toInt()
        else -> 0xFFF1F3F6.toInt()
    }
    LaunchedEffect(desk) { view.deskColor = desk }
    LaunchedEffect(readOnly) { view.readOnly = readOnly }

    BackHandler {
        when {
            textEdit != null -> view.finishTextEdit()
            showAi -> showAi = false
            showPages -> showPages = false
            selection != null -> view.clearSelection()
            else -> onClose()
        }
    }

    // ----------------------------------------------------------------------- pickers

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        busy = "Adding image…"; busyFrac = null
        scope.launch {
            try {
                val r = repo.importImageFile(notebookId, uri) ?: return@launch toast("Couldn't read that image")
                val bmp = withContext(Dispatchers.IO) { EditorSession.decodeSampled(repo.imageFile(notebookId, r.first), 2600) }
                    ?: return@launch toast("Couldn't read that image")
                view.insertImage(r.first, bmp)
                tools = tools.copy(tool = Tool.LASSO)
            } finally { busy = null }
        }
    }
    val pdfInsert = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        busy = "Inserting PDF…"
        scope.launch {
            runCatching { repo.importPdf(uri, null, intoNotebook = notebookId, atPosition = pageIndex + 1) { busy = it } }
                .onFailure { toast("Couldn't insert PDF: ${it.message}") }
            busy = null
        }
    }
    val imagesAsPages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = "Adding pages…"
        scope.launch {
            repo.importImagesAsPages(uris, null, intoNotebook = notebookId, atPosition = pageIndex + 1)
            busy = null
        }
    }
    val scanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val uris = GmsDocumentScanningResult.fromActivityResultIntent(res.data)?.pages?.map { it.imageUri }.orEmpty()
        if (uris.isNotEmpty()) {
            scannedAutoCrop = false
            scanned = uris
        }
    }
    val scanPhotoFallback = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris ->
        if (uris.isNotEmpty()) {
            scannedAutoCrop = true
            scanned = uris
        }
    }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val nb = notebook
        if (uri == null || nb == null) return@rememberLauncherForActivityResult
        busy = "Exporting PDF…"; busyFrac = 0f
        scope.launch {
            session.saveNow()
            runCatching {
                val f = Exporter.notebookToPdf(context, repo, nb) { i, n -> busy = "Exporting PDF — page $i of $n (you can keep writing)"; busyFrac = (i - 1f) / n }
                busy = "Saving PDF…"; busyFrac = 1f
                Exporter.copyTo(context, f, uri)
            }.onSuccess { toast("PDF saved") }.onFailure { toast("Export failed: ${it.message}") }
            busy = null; busyFrac = null
        }
    }

    fun startScan() {
        val act = activity ?: return
        ScanFlow.launch(act, scanLauncher) {
            scanPhotoFallback.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }

    fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("notes", text))
    }

    fun sharePdf() {
        val nb = notebook ?: return
        busy = "Exporting PDF…"; busyFrac = 0f
        scope.launch {
            session.saveNow()
            runCatching { Exporter.notebookToPdf(context, repo, nb) { i, n -> busy = "Exporting PDF — page $i of $n (you can keep writing)"; busyFrac = (i - 1f) / n } }
                .onSuccess { Exporter.share(context, it, "application/pdf") }
                .onFailure { toast("Export failed: ${it.message}") }
            busy = null; busyFrac = null
        }
    }

    fun sharePagePng() {
        val nb = notebook ?: return
        val page = session.pages.getOrNull(pageIndex) ?: return
        busy = "Rendering page…"
        scope.launch {
            session.saveNow()
            runCatching { Exporter.pageToPng(context, repo, nb, page, pageIndex) }
                .onSuccess { Exporter.share(context, it, "image/png") }
                .onFailure { toast("Export failed: ${it.message}") }
            busy = null
        }
    }

    suspend fun pageText(page: Page, fresh: Boolean): String {
        val content = session.content(page.id) ?: repo.loadContent(notebookId, page.id)
        val stored = repo.dao.text(page.id)
        val ink = if (fresh) {
            val strokes = content.items.filterIsInstance<InkItem>().filter { !it.kind.isHighlighter }
            if (strokes.isEmpty()) "" else HandwritingRecognizer.recognizePage(strokes, prefs.recognitionLang) ?: stored?.ink.orEmpty()
        } else stored?.ink.orEmpty()
        val typed = content.items.filterIsInstance<TextItem>().joinToString("\n") { it.text }
        return listOf(ink, stored?.pdf.orEmpty(), typed).filter { it.isNotBlank() }.joinToString("\n")
    }

    // ----------------------------------------------------------------------- layout

    val pageCount = pages?.size ?: 0

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())

        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .onGloballyPositioned { coordinates ->
                    val topbarBottomPx = coordinates.boundsInRoot().bottom
                    view.topInset = topbarBottomPx + with(density) { 12.dp.toPx() }
                }
        ) {
            val curPage = pages?.getOrNull(pageIndex) ?: session.pages.getOrNull(pageIndex)
            EditorTopBar(
                title = notebook?.title ?: "",
                pageLabel = if (pageCount > 0) "Page ${pageIndex + 1} of $pageCount" else "",
                tools = tools, presets = presets, customColors = customColors,
                canUndo = canUndo, canRedo = canRedo, canPaste = view.canPaste,
                propsOpen = showProps,
                dualPageMode = isDualPage,
                readOnly = readOnly,
                stylusOnly = stylusOnly,
                curPageBookmarked = curPage?.bookmarked == true,
                toolbarCollapsed = toolbarCollapsed,
                onBack = onClose,
                onMenu = { menuDrawer = true },
                onRename = { renaming = true },
                onTools = { t ->
                    val sameTool = tools.tool == t.tool && (t.tool != Tool.SHAPE || tools.shapeKind == t.shapeKind)
                    if (sameTool && (t.tool == Tool.PEN || t.tool == Tool.HIGHLIGHTER || t.tool == Tool.SHAPE || t.tool == Tool.ERASER)) {
                        showProps = !showProps
                    }
                    tools = t
                    if (readOnly) readOnly = false
                },
                onPenKind = { k -> tools = tools.copy(penKind = k, penSize = prefs.penSize(k)) },
                onCustomColor = { pickColor = true },
                onPreset = { i -> tools = presets[i].applyTo(tools); readOnly = false },
                onSavePreset = { i ->
                    presets = presets.toMutableList().also { it[i] = PenPreset.from(tools) }
                    prefs.presets = presets
                    toast("Saved current pen to preset ${i + 1}")
                },
                onPaste = {
                    view.paste()
                    toast("Pasted")
                },
                onUndo = { session.undo() },
                onRedo = { session.redo() },
                onImage = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onScan = { startScan() },
                onToggleRuler = { tools = tools.copy(rulerEnabled = !tools.rulerEnabled) },
                onAddPage = { addPageAfter(curPage, showFeedback = true) },
                onPages = { showPages = !showPages; if (showPages) showAi = false },
                onSearch = { showSearch = true },
                onAi = { showAi = !showAi; if (showAi) showPages = false },
                onToggleProps = { showProps = !showProps },
                onToggleReadOnly = {
                    readOnly = !readOnly
                    toast(if (readOnly) "Reading mode (Pen locked)" else "Editing mode")
                },
                onToggleStylusOnly = {
                    stylusOnly = !stylusOnly
                    tools = tools.copy(fingerDrawing = !stylusOnly)
                    toast(if (stylusOnly) "Stylus only (Palm rejection ON: pen writes, finger scrolls)" else "Finger drawing ON (Draw with finger or pen)")
                },
                onToggleBookmark = {
                    curPage?.let { p ->
                        scope.launch {
                            repo.setBookmarked(p, !p.bookmarked)
                            toast(if (!p.bookmarked) "Page bookmarked" else "Bookmark removed")
                        }
                    }
                },
                onPageStyle = { styleFor = curPage },
                onInsertSticky = { view.insertSticky(com.anik.notetaker.ink.StickyItem.COLORS[0]) },
                onInsertSticker = { sticker ->
                    view.insertSticker(sticker)
                    toast("Sticker added")
                },
                onSplitScreen = {
                    if (pageCount <= 1) {
                        toast("Add at least 2 pages to use split view")
                    } else {
                        view.dualPageMode = !view.dualPageMode
                        isDualPage = view.dualPageMode
                        toast(if (view.dualPageMode) "Split view (2-page spread)" else "Single page view")
                    }
                },
                onToggleCollapse = { toolbarCollapsed = !toolbarCollapsed },
                onToggleMinimap = { toggleMinimap() }
            )
        }

        busy?.let {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = 64.dp)
            ) {
                Column {
                    val f = busyFrac
                    if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }

            pasteAt?.let { at ->
                LaunchedEffect(at) { kotlinx.coroutines.delay(5000); pasteAt = null }
                val half = with(density) { 60.dp.toPx() }
                Box(Modifier.offset { IntOffset((at.x - half).roundToInt().coerceAtLeast(8), (at.y - half * 1.3f).roundToInt().coerceAtLeast(8)) }) {
                    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.TextButton(onClick = { pasteAt = null; view.paste() }) {
                                Icon(Icons.Default.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Paste")
                            }
                            androidx.compose.material3.IconButton(onClick = { pasteAt = null }) { Icon(Icons.Default.Close, "Cancel", Modifier.size(18.dp)) }
                        }
                    }
                }
            }

            selection?.let { sel ->
                val barH = with(density) { 56.dp.toPx() }
                val margin = with(density) { 8.dp.toPx() }
                val y = (sel.screenRect.top - barH - margin).let { if (it < margin) sel.screenRect.bottom + margin else it }
                val x = (sel.screenRect.left).coerceAtLeast(margin)
                Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }) {
                    SelectionBar(
                        inkCount = sel.inkCount,
                        textItem = sel.singleText,
                        onDelete = {
                            view.deleteSelection()
                            selection = null
                        },
                        onCut = {
                            view.cutSelection()
                            selection = null
                            toast("Cut to clipboard — tap Paste to insert")
                        },
                        onCopy = {
                            view.copySelection()
                            toast("Copied to clipboard — tap Paste to insert")
                        },
                        onDuplicate = { view.duplicateSelection() },
                        onColor = { view.recolorSelection(it) },
                        onToText = {
                            val ink = view.selectedInk()
                            busy = "Recognising handwriting…"
                            scope.launch {
                                val text = HandwritingRecognizer.recognizeSelection(ink, prefs.recognitionLang)
                                busy = null
                                if (text == null) toast("Recognition unavailable. Check the handwriting language in Settings (needs a one-time download).")
                                else convertText = text
                            }
                        },
                        onClose = {
                            view.clearSelection()
                            selection = null
                        },
                        onSizeDown = { view.stepSelectedTextSize(false) },
                        onSizeUp = { view.stepSelectedTextSize(true) },
                        onBold = { view.toggleSelectedTextBold() },
                        onFont = { view.toggleSelectedTextFont() },
                        onEdit = { view.editSelectedText() }
                    )
                }
            }

            textEdit?.let { st ->
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                ) {
                    TextFormatBar(
                        st,
                        onSize = { view.setTextEditStyle(size = it) },
                        onBold = { view.setTextEditStyle(bold = it) },
                        onColor = { view.setTextEditStyle(color = it) },
                        onDelete = { view.finishTextEdit(delete = true) },
                        onDone = { view.finishTextEdit() },
                        onFont = { f -> view.setTextEditStyle(font = f); prefs.textFont = f },
                    )
                }
            }

            val curPage = pages?.getOrNull(pageIndex) ?: session.pages.getOrNull(pageIndex)
            val curPaperColor = curPage?.paperColor ?: com.anik.notetaker.data.PaperColors.WHITE
            val propsTopClearance = if (toolbarCollapsed) 56.dp else 98.dp

            if (showProps) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(start = 16.dp, top = propsTopClearance)
                ) {
                    ExcalidrawPropertiesPanel(
                        tools = tools,
                        currentPaperColor = curPaperColor,
                        customColors = customColors,
                        onTools = { t -> tools = t; if (readOnly) readOnly = false },
                        onPenKind = { k -> tools = tools.copy(penKind = k, penSize = prefs.penSize(k)) },
                        onPaperColor = { c ->
                            val target = view.currentPage ?: curPage
                            target?.let { p ->
                                view.updatePagePaperColor(p.id, c)
                                scope.launch {
                                    repo.updatePageStyle(p, Template.of(p.template), c, p.infinite)
                                }
                            }
                        },
                        onCustomColor = { pickColor = true },
                        onClose = { showProps = false }
                    )
                }
            }

            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(start = 14.dp, bottom = 14.dp)
            ) {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    if (showMinimap) {
                        val curPage = session.pages.getOrNull(pageIndex)
                        val curPageId = curPage?.id
                        val curItems = curPageId?.let { session.content(it)?.items }.orEmpty()
                        val bgBmp = curPage?.let { p ->
                            val pdf = session.pdfFile(p)
                            if (pdf != null) com.anik.notetaker.data.PdfSource.anyCached(pdf, p.pdfPage) else null
                        }
                        CanvasMinimap(
                            viewport = viewportInfo ?: view.getViewportInfo(),
                            items = curItems,
                            pageIndex = pageIndex,
                            pageCount = pageCount,
                            zoomPercent = zoom,
                            bgBitmap = bgBmp,
                            contentVersion = curPageId?.let { versions[it] } ?: 0,
                            onNavigate = { px, py ->
                                curPageId?.let { view.panToPagePoint(it, px, py) }
                            },
                            onNavigateEnd = {
                                view.reportPage()
                            },
                            onFit = {
                                view.setZoomPercent(100)
                            },
                            onCenter = {
                                curPage?.let { view.centerOn(it.id, it.height / 2f, it.width / 2f) }
                            },
                            onClose = {
                                showMinimap = false
                                viewportInfo = null
                            },
                            onPrevPage = {
                                if (pageIndex > 0) view.scrollToPage(pageIndex - 1, smooth = true)
                            },
                            onNextPage = {
                                if (pageIndex < pageCount - 1) view.scrollToPage(pageIndex + 1, smooth = true)
                            },
                            onToggleZoom = {
                                val target = if (zoom > 105) 100 else 150
                                view.setZoomPercent(target)
                            }
                        )
                    }
                    BottomHistoryZoomDock(
                        zoomPercent = zoom,
                        minimapOpen = showMinimap,
                        onZoomClick = { zoomMenu = true },
                        onToggleMinimap = { toggleMinimap() }
                    )
                }
                DropdownMenu(zoomMenu, { zoomMenu = false }) {
                    MoreMenuItem("Go to page…") { zoomMenu = false; goToPage = true }
                    pages.orEmpty().withIndex().filter { it.value.bookmarked }.take(12).forEach { (i, _) ->
                        MoreMenuItem("Bookmark · page ${i + 1}", Icons.Default.Bookmark) { zoomMenu = false; view.scrollToPage(i, smooth = true) }
                    }
                    MoreMenuItem("All pages…", Icons.Default.GridView) { zoomMenu = false; showPages = true; showAi = false }
                    MoreMenuItem("Add page after this", Icons.Default.Add) { zoomMenu = false; addPageAfter(null) }
                    MoreMenuItem("Delete this page", Icons.Default.Delete, danger = true) {
                        zoomMenu = false
                        if ((pages?.size ?: 0) <= 1) toast("A notebook needs at least one page") else deleteFor = session.pages.getOrNull(pageIndex)
                    }
                    HorizontalDivider()
                    listOf(100 to "Fit width", 150 to "150%", 200 to "200%", 300 to "300%", 60 to "Overview").forEach { (p, label) ->
                        MoreMenuItem(label) { zoomMenu = false; view.setZoomPercent(p) }
                    }
                }
            }

            val targetCollabEndPadding = when {
                showAi -> 424.dp
                showPages -> 304.dp
                else -> 14.dp
            }
            val collabEndPadding by animateDpAsState(
                targetValue = targetCollabEndPadding,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                ),
                label = "collabEndPadding"
            )
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(end = collabEndPadding.coerceAtLeast(0.dp), bottom = 14.dp)
            ) {
                CollabPresence(collab, onOpen = { showCollab = true })
            }

            if (showPages) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            onClick = { showPages = false }
                        )
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(top = if (toolbarCollapsed) 52.dp else 96.dp, bottom = 16.dp, end = 12.dp)
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = {} // prevent click through
                            )
                    ) {
                        PagesPanel(
                            session = session, pages = pages.orEmpty(), currentIndex = pageIndex, versions = versions,
                            onGo = { view.scrollToPage(it, smooth = true) },
                            onAddAfter = { addPageAfter(it) },
                            onDuplicate = { p -> scope.launch { session.saveNow(); pendingScrollTo = repo.duplicatePage(p).id } },
                            onMove = { from, to -> scope.launch { repo.movePage(notebookId, from, to) } },
                            onStyle = { styleFor = it },
                            onClear = { session.clearPage(it.id) },
                            onBookmark = { p -> scope.launch { repo.setBookmarked(p, !p.bookmarked) } },
                            onDelete = {
                                if (pageCount <= 1) toast("A notebook needs at least one page") else deleteFor = it
                            },
                            onClose = { showPages = false },
                        )
                    }
                }
            }
            if (showAi) {
                Box(Modifier.align(Alignment.CenterEnd)) {
                    AiPanel(
                        hasKey = prefs.aiApiKey.isNotBlank(),
                        run = { action, whole, question ->
                            val current = session.pages.getOrNull(pageIndex)
                            val text = if (whole) {
                                session.pages.mapIndexed { i, p -> "--- Page ${i + 1} ---\n" + pageText(p, fresh = p.id == current?.id) }.joinToString("\n")
                            } else current?.let { pageText(it, fresh = true) }.orEmpty()
                            StudyAssistant.run(prefs.aiApiKey, prefs.aiModel, action, text, question)
                        },
                        onInsert = { view.insertText(it, 20f); tools = tools.copy(tool = Tool.LASSO) },
                        onCopy = { copyToClipboard(it); toast("Copied") },
                        onSettings = onSettings,
                        onClose = { showAi = false },
                    )
                }
            }
        }

    // ----------------------------------------------------------------------- dialogs

    scanned?.let { uris ->
        com.anik.notetaker.ui.ScanReviewDialog(
            uris = uris,
            saveLabel = "Add ${uris.size} page" + (if (uris.size == 1) "" else "s"),
            allowPdf = false,
            autoDetectQuad = scannedAutoCrop,
            onDismiss = { scanned = null },
        ) { pages, _ ->
            scanned = null
            busy = "Adding scanned pages…"; busyFrac = null
            scope.launch {
                runCatching { repo.importImagesAsPages(pages, null, intoNotebook = notebookId, atPosition = pageIndex + 1) }
                    .onFailure { toast("Couldn't add the scan: ${it.message}") }
                busy = null
            }
        }
    }
    convertText?.let { initial ->
        ConvertTextDialog(initial, onDismiss = { convertText = null },
            onCopy = { copyToClipboard(it); toast("Copied"); convertText = null },
            onReplace = { view.replaceSelectionWithText(it); convertText = null })
    }
    styleFor?.let { page ->
        PageStyleDialog(page, onDismiss = { styleFor = null }) { template: Template, paper: Int, all: Boolean, infinite: Boolean ->
            styleFor = null
            if (all) {
                view.updateAllPagesPaperColor(paper)
            } else {
                view.updatePagePaperColor(page.id, paper)
            }
            scope.launch {
                if (all) repo.applyStyleToAll(notebookId, template, paper, infinite)
                else repo.updatePageStyle(page, template, paper, infinite)
            }
        }
    }
    deleteFor?.let { page ->
        val number = (pages?.indexOfFirst { it.id == page.id } ?: -1).let { if (it >= 0) it + 1 else page.position + 1 }
        ConfirmDialog("Delete page $number?", "Everything on this page will be deleted.", onDismiss = { deleteFor = null }) {
            deleteFor = null
            session.forgetPage(page.id)
            scope.launch { repo.deletePage(page); toast("Page $number deleted") }
        }
    }
    stickyEdit?.let { (pageId, item) ->
        // Edit the latest version (a collaborator may have changed it meanwhile).
        val current = session.content(pageId)?.items?.firstOrNull { it.id == item.id } as? com.anik.notetaker.ink.StickyItem ?: item
        StickyDialog(
            current,
            onSave = { text, color ->
                stickyEdit = null
                val now = session.content(pageId)?.items?.firstOrNull { it.id == item.id } as? com.anik.notetaker.ink.StickyItem
                if (now != null && (now.text != text || now.color != color)) {
                    session.apply(com.anik.notetaker.ink.EditAction(pageId, listOf(now), listOf(now.copy(text = text.trimEnd(), color = color))))
                }
            },
            onDelete = {
                stickyEdit = null
                val now = session.content(pageId)?.items?.firstOrNull { it.id == item.id }
                if (now != null) session.apply(com.anik.notetaker.ink.EditAction(pageId, listOf(now), emptyList()))
            },
            onDismiss = { stickyEdit = null },
        )
    }

    if (showCollab) CollabDialog(
        collab = collab,
        name = prefs.collabName,
        starting = collabStarting,
        onStart = { name ->
            prefs.collabName = name
            collabStarting = true
            scope.launch {
                runCatching {
                    session.saveNow()
                    CollabSession.share(repo, notebookId, notebook?.title ?: "Shared notebook")
                }.onSuccess { startCollab(it) }
                    .onFailure { toast("Couldn't start sharing: ${it.message}") }
                collabStarting = false
            }
        },
        onRename = { n -> prefs.collabName = n; collab?.displayName = prefs.collabName },
        onStop = {
            collab?.close()
            collab = null
            showCollab = false
            scope.launch(Dispatchers.IO) {
                val store = CollabStore.load(repo.notebookDir(notebookId))
                if (store != null) {
                    runCatching { Supabase.rpc("nt_leave_board", JSONObject().put("p_code", store.code)) }
                    RealtimeSync.broadcastBoardRemoved(store.code)
                    CollabStore.remove(repo.notebookDir(notebookId))
                }
            }
            toast("Stopped sharing on this device. Others keep their copy.")
        },
        onDismiss = { showCollab = false },
    )

    if (renaming) notebook?.let { nb ->
        TextPromptDialog("Rename notebook", nb.title, label = "Title", onDismiss = { renaming = false }) {
            renaming = false
            scope.launch {
                repo.renameNotebook(nb, it)
                withContext(Dispatchers.IO) {
                    val store = CollabStore.load(repo.notebookDir(nb.id))
                    if (store != null) {
                        runCatching {
                            Supabase.rpc("nt_rename_board", JSONObject().put("p_code", store.code).put("p_title", it))
                            RealtimeSync.broadcastBoardRenamed(store.code, it)
                        }
                    }
                }
            }
        }
    }
    if (linkToPage) {
        TextPromptDialog("Link to a page", "", label = "Page (1–${pages?.size ?: 1})", onDismiss = { linkToPage = false }) {
            linkToPage = false
            val n = it.trim().toIntOrNull()
            val key = n?.let { i -> pages?.getOrNull(i - 1) }?.let { p -> collab?.pageKeyOf(p.id) }
            if (key == null) toast("There is no such page") else view.insertPageLink(key, "Page $n")
        }
    }
    if (goToPage) {
        TextPromptDialog("Go to page", "${pageIndex + 1}", label = "Page (1–${pages?.size ?: 1})", onDismiss = { goToPage = false }) {
            goToPage = false
            it.toIntOrNull()?.let { n -> view.scrollToPage((n - 1).coerceIn(0, (pages?.size ?: 1).coerceAtLeast(1) - 1), smooth = true) }
        }
    }
    if (pickColor) {
        val initial = if (tools.tool == Tool.HIGHLIGHTER) tools.highlighterColor else tools.penColor
        ColorPickerDialog(initial, onDismiss = { pickColor = false }) { c ->
            pickColor = false
            customColors = (customColors - c + c).takeLast(6)
            prefs.customColors = customColors
            tools = if (tools.tool == Tool.HIGHLIGHTER) tools.copy(highlighterColor = c) else tools.copy(penColor = c)
        }
    }
    if (showSearch) {
        NotebookSearchDialog(
            search = { q ->
                session.saveNow()
                val ids = session.pages.map { it.id }
                repo.search(q).filter { it.notebookId == notebookId }
                .mapNotNull { h -> ids.indexOf(h.pageId).takeIf { it >= 0 }?.let { NotebookHit(it, h.snippet) } }
                .sortedBy { it.index }
            },
            onDismiss = { showSearch = false },
            onGo = { showSearch = false; view.scrollToPage(it, smooth = true) },
        )
    }

    if (menuDrawer) {
        val cur = view.currentPage ?: session.pages.getOrNull(pageIndex)
        EditorMenuDialog(
            notebookTitle = notebook?.title ?: "Notebook",
            pageLabel = if ((pages?.size ?: 0) > 0) "Page ${(cur?.position ?: pageIndex) + 1} of ${pages?.size ?: 1}" else "",
            curPageBookmarked = cur?.bookmarked == true,
            currentPaperColor = cur?.paperColor ?: com.anik.notetaker.data.PaperColors.WHITE,
            readOnly = readOnly,
            laserActive = tools.tool == Tool.LASER,
            collabActive = collab != null,
            onHome = onClose,
            onSavePdf = { savePdf.launch((notebook?.title ?: "notes") + ".pdf") },
            onShareImage = { sharePagePng() },
            onCollab = { showCollab = true },
            onSearch = { showSearch = true },
            onAllPages = { showPages = true; showAi = false },
            onAddPage = { addPageAfter(null) },
            onDuplicatePage = { cur?.let { p -> scope.launch { session.saveNow(); pendingScrollTo = repo.duplicatePage(p).id } } },
            onRename = { renaming = true },
            onPaperColor = { c ->
                val target = view.currentPage ?: cur
                target?.let { p ->
                    view.updatePagePaperColor(p.id, c)
                    scope.launch {
                        repo.updatePageStyle(p, Template.of(p.template), c, p.infinite)
                    }
                }
            },
            onPageStyle = { styleFor = cur },
            onBookmark = { cur?.let { p -> scope.launch { repo.setBookmarked(p, !p.bookmarked) } } },
            onResetCanvas = { confirmReset = true },
            onDeletePage = {
                if ((pages?.size ?: 0) <= 1) toast("A notebook needs at least one page") else deleteFor = cur
            },
            onInsertSticky = { view.insertSticky(com.anik.notetaker.ink.StickyItem.COLORS[0]) },
            onInsertPageLink = {
                if (collab == null) toast("Page links work in shared notebooks. Tap Collaborate first.")
                else if ((pages?.size ?: 0) < 2) toast("Add a second page first, then link to it")
                else linkToPage = true
            },
            onOpenWeb = {
                collab?.let { c -> runCatching { context.openInBrowser(c.link) }.onFailure { toast("Open ${c.link} in a browser") } }
            },
            onScan = { startScan() },
            onInsertPdf = { pdfInsert.launch(arrayOf("application/pdf")) },
            onInsertImages = { imagesAsPages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onToggleLaser = { tools = tools.copy(tool = if (tools.tool == Tool.LASER) Tool.PEN else Tool.LASER) },
            onToggleReadOnly = { readOnly = !readOnly },
            onHelp = { showHelp = true },
            onSettings = onSettings,
            onDismiss = { menuDrawer = false }
        )
    }

    if (showHelp) {
        HelpShortcutsDialog(onDismiss = { showHelp = false })
    }

    if (confirmReset) {
        ConfirmDialog(
            title = "Reset the canvas?",
            message = "All drawings, handwriting and items on this page will be cleared. (You can undo with Ctrl+Z).",
            confirm = "Reset",
            onDismiss = { confirmReset = false }
        ) {
            confirmReset = false
            session.pages.getOrNull(pageIndex)?.let { session.clearPage(it.id) }
            toast("Canvas reset. Tap Undo or Ctrl+Z to revert.")
        }
    }

    // Remember the pen size per pen type.
    LaunchedEffect(tools.penSize, tools.penKind) { prefs.setPenSize(tools.penKind, tools.penSize) }
}

/**
 * Hardware keys. The Xiaomi Focus Pen's button arrives as NUMPAD_ADD from a Bluetooth device
 * named "Xiaomi Focus Pen"; hold = temporary eraser (or chosen tool), click = toggle.
 * Keyboard: Ctrl+Z / Ctrl+Y / Ctrl+Shift+Z, Ctrl+C/X/V for selections, Delete, Esc, PgUp/PgDn,
 * single-key shortcuts: V, P, H, E, R, D, O, A, L, T, G, ?.
 */
private fun handleKey(
    e: android.view.KeyEvent,
    view: NoteCanvasView,
    session: EditorSession,
    getTools: () -> com.anik.notetaker.ink.ToolState,
    setTools: (com.anik.notetaker.ink.ToolState) -> Unit,
    aiOpen: () -> Boolean,
    onSearch: () -> Unit,
    onHelp: () -> Unit,
    onHome: () -> Unit,
    onPages: () -> Unit,
    onAddPage: () -> Unit,
): Boolean {
    val down = e.action == android.view.KeyEvent.ACTION_DOWN
    val fromPen = e.device?.name?.contains("Focus Pen", ignoreCase = true) == true
    if (fromPen || e.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ADD) {
        android.util.Log.d("NoteTaker", "pen key ${e.keyCode} action=${e.action} repeat=${e.repeatCount} dev=${e.device?.name}")
    }
    if (e.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ADD && (fromPen || e.device == null || e.device?.isExternal == true)) {
        if (e.repeatCount == 0 || !down) view.onPenKey(down, e.eventTime)
        return true
    }
    if (!down) return false
    if (fromPen) {
        when (e.keyCode) {
            android.view.KeyEvent.KEYCODE_PAGE_UP, android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                view.scrollToPage((view.currentPageIndex - 1).coerceAtLeast(0), smooth = true); return true
            }
            android.view.KeyEvent.KEYCODE_PAGE_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                view.scrollToPage(view.currentPageIndex + 1, smooth = true); return true
            }
        }
    }
    if (view.isEditingText) return false // typing on the page: keys belong to the text box
    if (aiOpen()) return false // let the AI text field have the keyboard
    val ctrl = e.isCtrlPressed

    // Single-key shortcuts (when not holding ctrl)
    if (!ctrl && !e.isAltPressed && !e.isMetaPressed) {
        when (e.keyCode) {
            android.view.KeyEvent.KEYCODE_V, android.view.KeyEvent.KEYCODE_1 -> {
                setTools(getTools().copy(tool = Tool.LASSO)); return true
            }
            android.view.KeyEvent.KEYCODE_P, android.view.KeyEvent.KEYCODE_7 -> {
                setTools(getTools().copy(tool = Tool.PEN)); return true
            }
            android.view.KeyEvent.KEYCODE_H, android.view.KeyEvent.KEYCODE_8 -> {
                setTools(getTools().copy(tool = Tool.HIGHLIGHTER)); return true
            }
            android.view.KeyEvent.KEYCODE_E, android.view.KeyEvent.KEYCODE_0 -> {
                setTools(getTools().copy(tool = Tool.ERASER)); return true
            }
            android.view.KeyEvent.KEYCODE_R, android.view.KeyEvent.KEYCODE_2 -> {
                setTools(getTools().copy(tool = Tool.SHAPE, shapeKind = ShapeKind.RECT)); return true
            }
            android.view.KeyEvent.KEYCODE_D, android.view.KeyEvent.KEYCODE_3 -> {
                setTools(getTools().copy(tool = Tool.SHAPE, shapeKind = ShapeKind.DIAMOND)); return true
            }
            android.view.KeyEvent.KEYCODE_O, android.view.KeyEvent.KEYCODE_4 -> {
                setTools(getTools().copy(tool = Tool.SHAPE, shapeKind = ShapeKind.ELLIPSE)); return true
            }
            android.view.KeyEvent.KEYCODE_A, android.view.KeyEvent.KEYCODE_5 -> {
                setTools(getTools().copy(tool = Tool.SHAPE, shapeKind = ShapeKind.ARROW)); return true
            }
            android.view.KeyEvent.KEYCODE_L, android.view.KeyEvent.KEYCODE_6 -> {
                setTools(getTools().copy(tool = Tool.SHAPE, shapeKind = ShapeKind.LINE)); return true
            }
            android.view.KeyEvent.KEYCODE_T, android.view.KeyEvent.KEYCODE_9 -> {
                setTools(getTools().copy(tool = Tool.TEXT)); return true
            }
            android.view.KeyEvent.KEYCODE_G -> {
                onPages(); return true
            }
            android.view.KeyEvent.KEYCODE_SLASH -> {
                if (e.isShiftPressed) { onHelp(); return true }
            }
        }
    }

    return when {
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_Z && e.isShiftPressed -> { session.redo(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_Z -> { session.undo(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_Y -> { session.redo(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_C && view.hasSelection -> { view.copySelection(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_X && view.hasSelection -> { view.cutSelection(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_V && view.canPaste -> { view.paste(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_D && view.hasSelection -> { view.duplicateSelection(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_F -> { onSearch(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_H -> { onHome(); true }
        ctrl && e.keyCode == android.view.KeyEvent.KEYCODE_N -> { onAddPage(); true }
        (e.keyCode == android.view.KeyEvent.KEYCODE_DEL || e.keyCode == android.view.KeyEvent.KEYCODE_FORWARD_DEL) && view.hasSelection -> { view.deleteSelection(); true }
        e.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE && view.hasSelection -> { view.clearSelection(); true }
        e.keyCode == android.view.KeyEvent.KEYCODE_PAGE_UP -> { view.scrollToPage((view.currentPageIndex - 1).coerceAtLeast(0), smooth = true); true }
        e.keyCode == android.view.KeyEvent.KEYCODE_PAGE_DOWN -> { view.scrollToPage(view.currentPageIndex + 1, smooth = true); true }
        else -> false
    }
}
