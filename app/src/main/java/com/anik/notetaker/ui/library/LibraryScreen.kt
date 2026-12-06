package com.anik.notetaker.ui.library

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anik.notetaker.NoteApp
import com.anik.notetaker.data.AutoBackup
import com.anik.notetaker.data.CoverColors
import com.anik.notetaker.data.Exporter
import com.anik.notetaker.data.Folder
import com.anik.notetaker.data.Notebook
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.ui.Auth
import com.anik.notetaker.ui.ColorDot
import com.anik.notetaker.ui.ConfirmDialog
import com.anik.notetaker.ui.NewNotebookDialog
import com.anik.notetaker.ui.TextPromptDialog
import com.anik.notetaker.ui.relativeTime
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anik.notetaker.collab.Account
import com.anik.notetaker.collab.CollabSession
import com.anik.notetaker.collab.CollabStore
import com.anik.notetaker.collab.RealtimeSync
import com.anik.notetaker.collab.Supabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

private sealed interface Filter {
    data object All : Filter
    data object Favorites : Filter
    data object Trash : Filter
    data object SharedLive : Filter
    data class InFolder(val folder: Folder) : Filter
}

private enum class Kind(val label: String) { All("All"), Notes("Notebooks"), Docs("PDFs & scans"), Shared("Shared live"), Locked("Locked") }

@Composable
private fun KindChips(selected: Kind, counts: Map<Kind, Int>, onPick: (Kind) -> Unit) {
    val scrollState = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState).padding(bottom = 4.dp)
    ) {
        Kind.entries.forEach { k ->
            val n = counts[k] ?: 0
            if (k != Kind.All && n == 0 && k != selected) return@forEach
            val on = k == selected
            Surface(
                onClick = { onPick(k) }, shape = CircleShape,
                color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (on) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
            ) {
                Text("${k.label}  $n", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
    }
}

/** "Today", "Yesterday", "This week", "This month", "Earlier". */
private fun whenGroup(t: Long): String {
    val c = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
    val today = c.timeInMillis
    val day = 86_400_000L
    return when {
        t >= today -> "Today"
        t >= today - day -> "Yesterday"
        t >= today - 6 * day -> "This week"
        t >= today - 30 * day -> "This month"
        else -> "Earlier"
    }
}

private data class HitRow(val notebook: Notebook, val pageId: Long, val pageNumber: Int, val snippet: String)

@Composable
fun LibraryScreen(onOpen: (Long, Long?) -> Unit, onSettings: () -> Unit) {
    val app = NoteApp.instance
    val repo = app.repo
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()

    val notebooks by repo.notebooks().collectAsState(initial = emptyList())
    val trashed by repo.trashed().collectAsState(initial = emptyList())
    val folders by repo.folders().collectAsState(initial = emptyList())

    var filter by remember { mutableStateOf<Filter>(Filter.All) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(app.prefs.sortOrder) }
    var showNew by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var hits by remember { mutableStateOf<List<HitRow>>(emptyList()) }
    var scanned by remember { mutableStateOf<List<android.net.Uri>?>(null) }
    var listView by remember { mutableStateOf(app.prefs.libraryList) }
    val pageCounts by repo.pageCounts().collectAsState(initial = emptyList()).let { st ->
        androidx.compose.runtime.derivedStateOf { st.value.associate { it.notebookId to it.count } }
    }
    val backupStatus by AutoBackup.status.collectAsState()
    val docIds by repo.notebooksWithDocuments().collectAsState(initial = emptyList())
    var kind by remember { mutableStateOf(Kind.All) }
    // Notebooks shared live (they have a collab.json next to their pages).
    val sharedIds by produceState(emptySet<Long>(), notebooks.size) {
        value = withContext(Dispatchers.IO) { notebooks.filter { com.anik.notetaker.collab.CollabStore.file(repo.notebookDir(it.id)).exists() }.mapTo(HashSet()) { it.id } }
    }
    LaunchedEffect(Unit) { AutoBackup.refresh(app.prefs) }

    val user by Account.user.collectAsState()
    var clipboardOffer by remember { mutableStateOf<String?>(null) }
    var dismissedClip by remember { mutableStateOf<String?>(null) }
    var isSyncingCloud by remember { mutableStateOf(false) }

    fun signInWithGoogle() {
        val act = activity ?: return
        scope.launch {
            runCatching { Account.signIn(act) }
                .onSuccess { res ->
                    if (res == Account.SignInResult.SIGNED_IN) {
                        Toast.makeText(context, "Signed in as ${Account.user.value?.name}", Toast.LENGTH_SHORT).show()
                    }
                }
                .onFailure { e ->
                    if (e !is androidx.credentials.exceptions.GetCredentialCancellationException) {
                        Toast.makeText(context, "Sign-in failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
        }
    }

    suspend fun syncCloudBoards(manual: Boolean = false) {
        val u = Account.user.value
        if (u == null) {
            if (manual) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Sign in with Google in Settings to sync web live notebooks", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if (isSyncingCloud) return
        isSyncingCloud = true
        try {
            withContext(Dispatchers.IO) {
                if (manual) CollabSession.deduplicateNotebooks(repo)
                runCatching {
                    val raw = Supabase.rpc("nt_my_boards", JSONObject())
                    val a = JSONArray(raw)
                    var newCount = 0
                    for (i in 0 until a.length()) {
                        val o = a.getJSONObject(i)
                        val code = o.getString("code")
                        val title = o.optString("title", "Shared notebook")
                        val localId = CollabSession.localNotebook(repo, code)
                        if (localId == null) {
                            CollabSession.join(repo, code)
                            newCount++
                        } else {
                            val nb = repo.dao.notebook(localId)
                            if (nb != null && title.isNotBlank() && title != "Untitled" && nb.title != title) {
                                repo.renameNotebook(nb, title)
                            }
                            runCatching { CollabSession.syncBackground(repo, localId, code) }
                        }
                    }
                    newCount
                }.onSuccess { count ->
                    if (count > 0 || manual) {
                        withContext(Dispatchers.Main) {
                            val msg = if (count > 0) "Synced $count live notebook${if (count > 1) "s" else ""} from web" else "Live notebooks up to date"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }.onFailure { e ->
                    if (manual) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "Cloud sync failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        } finally {
            isSyncingCloud = false
        }
    }

    // Auto-sync cloud boards periodically when signed in
    LaunchedEffect(user) {
        if (user == null) return@LaunchedEffect
        withContext(Dispatchers.IO) { CollabSession.deduplicateNotebooks(repo) }
        while (isActive) {
            syncCloudBoards()
            delay(20_000L)
        }
    }

    // Check clipboard and sync on app resume
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runCatching {
                    val clipMgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText = clipMgr?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                    val code = clipText?.let { CollabStore.parseCode(it) }
                    if (code != null && code != dismissedClip) {
                        scope.launch {
                            val exists = withContext(Dispatchers.IO) { CollabSession.localNotebook(repo, code) != null }
                            if (!exists) {
                                clipboardOffer = code
                            }
                        }
                    }
                }
                AutoBackup.refresh(app.prefs)
                scope.launch { syncCloudBoards() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    /** Opens a notebook; locked ones ask for fingerprint / face / PIN first. */
    fun open(nb: Notebook, pageId: Long?) {
        val act = activity
        if (nb.locked && act != null) {
            Auth.authenticate(act, "Unlock “${nb.title}”", "This notebook is locked", onSuccess = { onOpen(nb.id, pageId) })
        } else onOpen(nb.id, pageId)
    }

    val currentFolderId = (filter as? Filter.InFolder)?.folder?.id

    fun importing(label: String, block: suspend () -> Long) {
        progress = label
        scope.launch {
            runCatching { block() }
                .onSuccess { onOpen(it, null) }
                .onFailure { Toast.makeText(context, "Import failed: ${it.message}", Toast.LENGTH_LONG).show() }
            progress = null
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importing("Importing PDF…") { repo.importPdf(uri, currentFolderId) { progress = it } }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris ->
        if (uris.isNotEmpty()) importing("Importing images…") { repo.importImagesAsPages(uris, currentFolderId, title = "Images") }
    }
    val scanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
        val uris = result?.pages?.map { it.imageUri }.orEmpty()
        if (uris.isNotEmpty()) scanned = uris
    }

    fun startScan() {
        val act = activity ?: return
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(100)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(act)
            .addOnSuccessListener { scanLauncher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { Toast.makeText(context, "Scanner unavailable: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    LaunchedEffect(query) {
        if (query.isBlank()) { hits = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(200)
        val all = repo.search(query)
        val byId = notebooks.associateBy { it.id }
        hits = all.mapNotNull { h ->
            val nb = byId[h.notebookId] ?: return@mapNotNull null
            val page = repo.dao.page(h.pageId) ?: return@mapNotNull null
            HitRow(nb, h.pageId, page.position + 1, h.snippet)
        }
    }

    val shown = when (val f = filter) {
        Filter.All -> notebooks
        Filter.Favorites -> notebooks.filter { it.favorite }
        Filter.Trash -> trashed
        Filter.SharedLive -> notebooks.filter { it.id in sharedIds }
        is Filter.InFolder -> notebooks.filter { it.folderId == f.folder.id }
    }.let { list ->
        val docs = docIds.toHashSet()
        when (if (filter == Filter.Trash || filter == Filter.SharedLive) Kind.All else kind) {
            Kind.All -> list
            Kind.Notes -> list.filter { it.id !in docs }
            Kind.Docs -> list.filter { it.id in docs }
            Kind.Shared -> list.filter { it.id in sharedIds }
            Kind.Locked -> list.filter { it.locked }
        }
    }.let { list ->
        when (sort) {
            1 -> list.sortedBy { it.title.lowercase() }
            2 -> list.sortedByDescending { it.createdAt }
            else -> list.sortedByDescending { it.updatedAt }
        }
    }

    val configuration = LocalConfiguration.current
    val isPortrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT
    val isLandscapeTablet = !isPortrait && configuration.screenWidthDp >= 900

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    BackHandler(enabled = isPortrait && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    @Composable
    fun MainArea(onOpenDrawer: () -> Unit) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(isPortrait) {
                    if (isPortrait) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            if (dragAmount > 20f && change.position.x < 300f) {
                                onOpenDrawer()
                            }
                        }
                    }
                }
        ) {
            Surface(
                modifier = if (isPortrait) Modifier.fillMaxSize() else Modifier.fillMaxSize().padding(12.dp),
                shape = RoundedCornerShape(if (isPortrait) 0.dp else 24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = if (isPortrait) null else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = if (isPortrait) 16.dp else 26.dp)) {
                    val title = when (val f = filter) {
                        Filter.All -> greeting()
                        Filter.Favorites -> "Favorites"
                        Filter.Trash -> "Recently deleted"
                        Filter.SharedLive -> "Shared live"
                        is Filter.InFolder -> f.folder.name
                    }
                    if (isPortrait) {
                        // Portrait / Vertical tablet header: 3 clean, uncrowded rows
                        Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 14.dp)) {
                            // Row 1: App Bar (Menu, Title, Sync, View, Sort)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = onOpenDrawer) {
                                    Icon(Icons.Default.Menu, "Open navigation menu", tint = MaterialTheme.colorScheme.onSurface)
                                }
                                Spacer(Modifier.width(4.dp))
                                val inFolder = filter as? Filter.InFolder
                                if (inFolder != null) {
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color(inFolder.folder.color)))
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = if (query.isBlank()) title else "Search",
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { scope.launch { syncCloudBoards(manual = true) } }) {
                                    Icon(Icons.Default.Sync, "Sync cloud notebooks", tint = MaterialTheme.colorScheme.onSurface)
                                }
                                IconButton(onClick = { listView = !listView; app.prefs.libraryList = listView }) {
                                    Icon(if (listView) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList, if (listView) "Grid view" else "List view")
                                }
                                Box {
                                    IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                                    DropdownMenu(sortMenu, { sortMenu = false }, shape = RoundedCornerShape(16.dp)) {
                                        listOf(
                                            Triple("Recently edited", Icons.Default.Schedule, 0),
                                            Triple("Title", Icons.Default.SortByAlpha, 1),
                                            Triple("Date created", Icons.Default.CalendarToday, 2)
                                        ).forEach { (label, icon, i) ->
                                            DropdownMenuItem(
                                                text = { Text(label) },
                                                leadingIcon = { Icon(icon, null) },
                                                trailingIcon = { if (sort == i) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) },
                                                onClick = {
                                                    sort = i; app.prefs.sortOrder = i; sortMenu = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            // Row 2: Subtitle (Date + Cloud Backup pill badge)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 52.dp, top = 2.dp, bottom = 12.dp)
                            ) {
                                Text(
                                    text = when {
                                        query.isNotBlank() -> "${hits.size} matching pages"
                                        filter == Filter.All -> java.text.SimpleDateFormat("EEEE, MMMM d", java.util.Locale.getDefault()).format(java.util.Date())
                                        else -> "${shown.size} notebook" + (if (shown.size == 1) "" else "s")
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (filter == Filter.All && query.isBlank()) {
                                    Spacer(Modifier.width(12.dp))
                                    BackupBadge(backupStatus, onSettings)
                                }
                            }
                            // Row 3: Dedicated Search Bar spanning the full width
                            SearchPill(query, { query = it }, Modifier.fillMaxWidth())
                        }
                    } else {
                        // Landscape tablet header: spacious horizontal layout
                        Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!isLandscapeTablet) {
                                IconButton(onClick = onOpenDrawer) {
                                    Icon(Icons.Default.Menu, "Open navigation menu", tint = MaterialTheme.colorScheme.onSurface)
                                }
                                Spacer(Modifier.width(4.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                val inFolder = filter as? Filter.InFolder
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (inFolder != null) {
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(inFolder.folder.color)))
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(if (query.isBlank()) title else "Search", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                                    Text(
                                        when {
                                            query.isNotBlank() -> "${hits.size} matching pages"
                                            filter == Filter.All -> java.text.SimpleDateFormat("EEEE, MMMM d", java.util.Locale.getDefault()).format(java.util.Date())
                                            else -> "${shown.size} notebook" + (if (shown.size == 1) "" else "s")
                                        },
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (filter == Filter.All && query.isBlank()) {
                                        Spacer(Modifier.width(12.dp))
                                        BackupBadge(backupStatus, onSettings)
                                    }
                                }
                            }
                            SearchPill(query, { query = it }, Modifier.width(320.dp))
                            Spacer(Modifier.width(6.dp))
                            IconButton(onClick = { scope.launch { syncCloudBoards(manual = true) } }) {
                                Icon(Icons.Default.Sync, "Sync cloud notebooks")
                            }
                            IconButton(onClick = { listView = !listView; app.prefs.libraryList = listView }) {
                                Icon(if (listView) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList, if (listView) "Grid view" else "List view")
                            }
                            Box {
                                IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                                DropdownMenu(sortMenu, { sortMenu = false }, shape = RoundedCornerShape(16.dp)) {
                                    listOf(
                                        Triple("Recently edited", Icons.Default.Schedule, 0),
                                        Triple("Title", Icons.Default.SortByAlpha, 1),
                                        Triple("Date created", Icons.Default.CalendarToday, 2)
                                    ).forEach { (label, icon, i) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            leadingIcon = { Icon(icon, null) },
                                            trailingIcon = { if (sort == i) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) },
                                            onClick = {
                                                sort = i; app.prefs.sortOrder = i; sortMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    AnimatedVisibility(progress != null) {
                        Column(Modifier.padding(bottom = 12.dp)) {
                            Text(progress ?: "", style = MaterialTheme.typography.bodySmall)
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp).clip(CircleShape))
                        }
                    }
                    AnimatedVisibility(clipboardOffer != null) {
                        val code = clipboardOffer ?: ""
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(Icons.Default.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Live notebook link found", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    Text("Code: $code · Join and write together", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                                }
                                TextButton(onClick = {
                                    dismissedClip = code
                                    clipboardOffer = null
                                }) {
                                    Text("Dismiss", color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f))
                                }
                                Button(
                                    onClick = {
                                        val targetCode = code
                                        clipboardOffer = null
                                        dismissedClip = targetCode
                                        progress = "Joining live notebook…"
                                        scope.launch {
                                            runCatching {
                                                CollabSession.localNotebook(repo, targetCode) ?: CollabSession.join(repo, targetCode)
                                            }.onSuccess { id ->
                                                progress = null
                                                onOpen(id, null)
                                            }.onFailure { e ->
                                                progress = null
                                                Toast.makeText(context, "Couldn't join: ${e.message}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                ) {
                                    Text("Open")
                                }
                            }
                        }
                    }

                    if (query.isNotBlank()) {
                        SearchResults(hits) { h -> open(h.notebook, h.pageId) }
                    } else {
                        var confirmEmpty by remember { mutableStateOf(false) }
                        if (confirmEmpty) ConfirmDialog("Empty trash?", "Permanently delete ${trashed.size} notebooks. This can't be undone.",
                            onDismiss = { confirmEmpty = false }) { scope.launch { trashed.forEach { repo.deleteForever(it) } } }
                        LazyVerticalGrid(
                            columns = if (listView) GridCells.Fixed(1) else GridCells.Adaptive(if (isPortrait) 160.dp else 176.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 16.dp else 22.dp),
                            verticalArrangement = Arrangement.spacedBy(if (listView) 8.dp else (if (isPortrait) 20.dp else 26.dp)),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 130.dp),
                        ) {
                            if (filter == Filter.All) {
                                item(span = { GridItemSpan(maxLineSpan) }, key = "actions") {
                                    QuickActions(
                                        onNotebook = { showNew = true },
                                        onQuick = { scope.launch { onOpen(repo.createQuickNote(null), null) } },
                                        onPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                                        onScan = { startScan() },
                                        onImages = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                        onShared = { showJoin = true },
                                    )
                                }
                                val recent = notebooks.sortedByDescending { it.updatedAt }.take(if (isPortrait) 2 else 3)
                                if (recent.isNotEmpty() && notebooks.size > 1) {
                                    item(span = { GridItemSpan(maxLineSpan) }, key = "continue-title") { SectionTitle("Continue writing") }
                                    item(span = { GridItemSpan(maxLineSpan) }, key = "continue") {
                                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            recent.forEach { nb ->
                                                ContinueCard(nb, pageCounts[nb.id] ?: 0, Modifier.weight(1f)) { open(nb, null) }
                                            }
                                            val maxRecent = if (isPortrait) 2 else 3
                                            repeat(maxRecent - recent.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                                item(span = { GridItemSpan(maxLineSpan) }, key = "all-title") {
                                    SectionTitle("All notebooks", "${notebooks.size}")
                                }
                            }
                            if (filter != Filter.Trash && notebooks.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "kinds") {
                                KindChips(kind, counts = mapOf(
                                    Kind.All to notebooks.size,
                                    Kind.Notes to notebooks.count { it.id !in docIds },
                                    Kind.Docs to notebooks.count { it.id in docIds },
                                    Kind.Shared to sharedIds.size,
                                    Kind.Locked to notebooks.count { it.locked },
                                )) { kind = it }
                            }
                            if (filter == Filter.Trash && trashed.isNotEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }, key = "trash-bar") {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Items stay here until you delete them.", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                        TextButton(onClick = { confirmEmpty = true }) { Text("Empty", color = MaterialTheme.colorScheme.error) }
                                    }
                                }
                            }
                            if (shown.isEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                                    Box(Modifier.fillMaxWidth().height(420.dp)) {
                                        if (filter == Filter.SharedLive) {
                                            SharedLiveEmptyState(
                                                user = user,
                                                onJoin = { showJoin = true },
                                                onSignIn = ::signInWithGoogle
                                            )
                                        } else {
                                            EmptyState(filter == Filter.Trash) { showNew = true }
                                        }
                                    }
                                }
                            }
                            val groups = if (sort == 0 && filter != Filter.Trash) shown.groupBy { whenGroup(it.updatedAt) } else mapOf("" to shown)
                            groups.forEach { (label, list) ->
                                if (label.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "g-$label") {
                                    Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                                }
                                items(list, key = { it.id }) { nb ->
                                    val count = pageCounts[nb.id] ?: 0
                                    if (listView) NotebookRow(nb, count, folders, onOpen = { if (!nb.trashed) open(nb, null) }, onProgress = { progress = it })
                                    else NotebookCard(nb, count, folders, onOpen = { if (!nb.trashed) open(nb, null) }, onProgress = { progress = it })
                                }
                            }
                        }
                    }
                }
            }

            // New button
            Box(Modifier.align(Alignment.BottomEnd).padding(if (isPortrait) 24.dp else 40.dp)) {
                Surface(
                    onClick = { addMenu = true },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    shadowElevation = 8.dp,
                ) {
                    Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("New", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleMedium)
                    }
                }
                DropdownMenu(addMenu, { addMenu = false }, shape = RoundedCornerShape(20.dp)) {
                    AddItem("Notebook", "Blank, lined, grid or infinite pages", Icons.Default.AutoStories) { addMenu = false; showNew = true }
                    AddItem("Import PDF", "Annotate a PDF document", Icons.Default.PictureAsPdf) { addMenu = false; pdfPicker.launch(arrayOf("application/pdf")) }
                    AddItem("Import images", "Each image becomes a page", Icons.Default.Image) {
                        addMenu = false; imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    AddItem("Scan document", "Camera scanner with auto-crop", Icons.Default.DocumentScanner) { addMenu = false; startScan() }
                    AddItem("Shared notebooks", "Your shared notebooks, or join with a code", Icons.Default.Groups) { addMenu = false; showJoin = true }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    AddItem("Folder", "Group notebooks", Icons.Default.CreateNewFolder) { addMenu = false; showNewFolder = true }
                }
            }
        }
    }

    if (isLandscapeTablet) {
        // Landscape tablet (width >= 900dp, e.g. 1164dp): permanent docked split view
        Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            SidebarContent(
                filter = filter,
                notebooksCount = notebooks.size,
                favoritesCount = notebooks.count { it.favorite },
                trashCount = trashed.size,
                sharedCount = sharedIds.size,
                folders = folders,
                notebooksInFolder = { fId -> notebooks.count { it.folderId == fId } },
                user = user,
                onSignInGoogle = ::signInWithGoogle,
                onSelectFilter = { f -> filter = f; query = "" },
                onNewFolder = { showNewFolder = true },
                onRenameFolder = { f, name -> scope.launch { repo.renameFolder(f, name) } },
                onDeleteFolder = { f ->
                    scope.launch {
                        repo.deleteFolder(f)
                        if ((filter as? Filter.InFolder)?.folder?.id == f.id) filter = Filter.All
                    }
                },
                onSettings = onSettings,
                modifier = Modifier.width(260.dp).fillMaxHeight().padding(start = 12.dp, top = 12.dp, bottom = 12.dp)
            )
            Box(Modifier.weight(1f).fillMaxHeight()) {
                MainArea(onOpenDrawer = {})
            }
        }
    } else {
        // Portrait tablet & compact mode: ModalNavigationDrawer with full SWIPE gesture!
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true, // Enables swiping from left edge of screen to open drawer!
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.width(320.dp).fillMaxHeight()
                ) {
                    SidebarContent(
                        filter = filter,
                        notebooksCount = notebooks.size,
                        favoritesCount = notebooks.count { it.favorite },
                        trashCount = trashed.size,
                        sharedCount = sharedIds.size,
                        folders = folders,
                        notebooksInFolder = { fId -> notebooks.count { it.folderId == fId } },
                        user = user,
                        onSignInGoogle = ::signInWithGoogle,
                        onSelectFilter = { f ->
                            filter = f
                            query = ""
                            scope.launch { drawerState.close() }
                        },
                        onNewFolder = { showNewFolder = true },
                        onRenameFolder = { f, name -> scope.launch { repo.renameFolder(f, name) } },
                        onDeleteFolder = { f ->
                            scope.launch {
                                repo.deleteFolder(f)
                                if ((filter as? Filter.InFolder)?.folder?.id == f.id) filter = Filter.All
                            }
                        },
                        onSettings = {
                            scope.launch { drawerState.close() }
                            onSettings()
                        },
                    )
                }
            }
        ) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
                MainArea(onOpenDrawer = { scope.launch { drawerState.open() } })
            }
        }
    }

    scanned?.let { uris ->
        com.anik.notetaker.ui.ScanReviewDialog(uris, saveLabel = "Save as notebook", allowPdf = true, onDismiss = { scanned = null }) { pages, pdf ->
            scanned = null
            progress = "Saving scan…"
            scope.launch {
                runCatching {
                    val id = repo.importImagesAsPages(pages, currentFolderId, title = "Scan " + java.text.DateFormat.getDateInstance().format(java.util.Date()))
                    if (pdf) {
                        val nb = repo.dao.notebook(id)
                        if (nb != null) Exporter.share(context, Exporter.notebookToPdf(context, repo, nb) { i, n -> progress = "Making PDF — page $i of $n" }, "application/pdf")
                    } else onOpen(id, null)
                }.onFailure { Toast.makeText(context, "Scan failed: ${it.message}", Toast.LENGTH_LONG).show() }
                progress = null
            }
        }
    }
    if (showNew) NewNotebookDialog(onDismiss = { showNew = false }) { spec ->
        showNew = false
        scope.launch {
            val id = repo.createNotebook(spec.title, currentFolderId, spec.cover, spec.template, spec.paper, spec.size)
            onOpen(id, null)
        }
    }
    if (showJoin) SharedNotebooksDialog(onDismiss = { showJoin = false }) { code ->
        showJoin = false
        scope.launch {
            // Already on this pad → open it; otherwise make a local copy that fills itself live.
            runCatching {
                com.anik.notetaker.collab.CollabSession.localNotebook(repo, code)
                    ?: com.anik.notetaker.collab.CollabSession.join(repo, code)
            }.onSuccess { onOpen(it, null) }
                .onFailure { Toast.makeText(context, "Couldn't open: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    if (showNewFolder) TextPromptDialog("New folder", "", onDismiss = { showNewFolder = false }) { name ->
        showNewFolder = false
        if (name.isNotBlank()) scope.launch { repo.createFolder(name, CoverColors.all.random()) }
    }
}

@Composable
private fun SidebarContent(
    filter: Filter,
    notebooksCount: Int,
    favoritesCount: Int,
    trashCount: Int,
    sharedCount: Int,
    folders: List<Folder>,
    notebooksInFolder: (Long) -> Int,
    user: Account.User?,
    onSignInGoogle: () -> Unit,
    onSelectFilter: (Filter) -> Unit,
    onNewFolder: () -> Unit,
    onRenameFolder: (Folder, String) -> Unit,
    onDeleteFolder: (Folder) -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 22.dp)) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF0F0C20), Color(0xFF221A45))))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    androidx.compose.ui.res.painterResource(com.anik.notetaker.R.drawable.ic_launcher_fg),
                    null,
                    tint = Color.Unspecified,
                    modifier = Modifier.requiredSize(54.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text("NoteTaker", fontFamily = com.anik.notetaker.ui.HandFont, fontSize = 22.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        NavItem("All notes", Icons.Default.AutoStories, filter == Filter.All, count = notebooksCount) { onSelectFilter(Filter.All) }
        NavItem("Favorites", Icons.Default.Star, filter == Filter.Favorites, count = favoritesCount) { onSelectFilter(Filter.Favorites) }
        NavItem("Shared live", Icons.Default.Groups, filter == Filter.SharedLive, count = sharedCount) { onSelectFilter(Filter.SharedLive) }
        NavItem("Recently deleted", Icons.Default.Delete, filter == Filter.Trash, count = trashCount) { onSelectFilter(Filter.Trash) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp)) {
            Text(
                "Folders", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 14.dp)
            )
            IconButton(onClick = onNewFolder) {
                Icon(Icons.Default.CreateNewFolder, "New folder", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(folders, key = { it.id }) { f ->
                FolderItem(
                    f = f,
                    count = notebooksInFolder(f.id),
                    selected = (filter as? Filter.InFolder)?.folder?.id == f.id,
                    onClick = { onSelectFilter(Filter.InFolder(f)) },
                    onRename = { name -> onRenameFolder(f, name) },
                    onDelete = { onDeleteFolder(f) }
                )
            }
            if (folders.isEmpty()) item {
                Text(
                    "Group notebooks into folders with the + button.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
        if (user != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.AccountCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(user.name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(user.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else if (Account.available) {
            Surface(
                onClick = onSignInGoogle,
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.CloudSync, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Sync web live notes", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("Sign in with Google", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        NavItem("Settings", Icons.Default.Settings, false, onClick = onSettings)
    }
}

@Composable
private fun NavItem(label: String, icon: ImageVector, selected: Boolean, count: Int? = null, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, color = fg, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f))
        if (count != null && count > 0) Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AddItem(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        leadingIcon = {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }
        },
        onClick = onClick,
        modifier = Modifier.width(300.dp),
    )
}

@Composable
private fun SearchPill(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .height(46.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), CircleShape)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("Search notes, handwriting, PDFs", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            BasicTextField(value, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
        }
        if (value.isNotEmpty()) Icon(Icons.Default.Close, "Clear", Modifier.size(20.dp).clip(CircleShape).clickable { onChange("") },
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SearchResults(hits: List<HitRow>, onOpen: (HitRow) -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 120.dp)) {
        items(hits, key = { it.pageId }) { h ->
            Surface(
                onClick = { onOpen(h) }, shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color(h.notebook.coverColor)))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${h.notebook.title}  ·  page ${h.pageNumber}", style = MaterialTheme.typography.titleSmall)
                        Text(h.snippet.replace("‹", "").replace("›", ""), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(trash: Boolean, onNew: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(bottom = 80.dp)) {
            Box(Modifier.size(88.dp).clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center) {
                Icon(if (trash) Icons.Default.Delete else Icons.Default.AutoStories, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.height(18.dp))
            Text(if (trash) "Nothing here" else "Start your first notebook", style = MaterialTheme.typography.titleLarge)
            Text(if (trash) "Deleted notebooks appear here." else "Write with the Focus Pen, import PDFs or scan paper.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            if (!trash) TextButton(onClick = onNew, modifier = Modifier.padding(top = 10.dp)) { Text("Create notebook") }
        }
    }
}

@Composable
private fun SharedLiveEmptyState(
    user: Account.User?,
    onJoin: () -> Unit,
    onSignIn: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(bottom = 60.dp, start = 24.dp, end = 24.dp)) {
            Box(Modifier.size(88.dp).clip(RoundedCornerShape(26.dp)).background(Color(0xFF6B4BFF).copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Groups, null, tint = Color(0xFF6B4BFF), modifier = Modifier.size(44.dp))
            }
            Spacer(Modifier.height(18.dp))
            Text("No shared live notebooks yet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(
                if (user == null)
                    "Notebooks you create on web automatically appear here when you sign in with Google. You can also join any notebook with a link or code."
                else
                    "Notebooks you create on web (or other devices) will automatically appear here. You can also join a friend's live notebook.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.widthIn(max = 480.dp)
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (user == null && Account.available) {
                    Button(onClick = onSignIn) {
                        Icon(Icons.Default.AccountCircle, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Sign in with Google")
                    }
                }
                Button(
                    onClick = onJoin,
                    colors = if (user != null) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()
                ) {
                    Icon(Icons.Default.Groups, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Join with code / link")
                }
            }
        }
    }
}

@Composable
private fun FolderItem(f: Folder, count: Int, selected: Boolean, onClick: () -> Unit, onRename: (String) -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    Box {
        Row(
            Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Folder, null, tint = Color(f.color), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(14.dp))
            Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            if (count > 0) Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton({ menu = true }, Modifier.size(36.dp)) { Icon(Icons.Default.MoreHoriz, "Folder options", Modifier.size(18.dp)) }
        }
        DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(16.dp)) {
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { menu = false; rename = true }
            )
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text("Delete folder", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; confirm = true }
            )
        }
    }
    if (rename) TextPromptDialog("Rename folder", f.name, onDismiss = { rename = false }) { rename = false; if (it.isNotBlank()) onRename(it) }
    if (confirm) ConfirmDialog("Delete folder?", "Notebooks inside are kept and moved to All notes.", onDismiss = { confirm = false }, onConfirm = onDelete)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookCard(nb: Notebook, pages: Int, folders: List<Folder>, onOpen: () -> Unit, onProgress: (String?) -> Unit) {
    var menu by remember { mutableStateOf(false) }

    val thumb = rememberThumb(nb)

    Column(Modifier.combinedClickable(onClick = onOpen, onLongClick = { menu = true })) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.74f)
                .shadow(6.dp, RoundedCornerShape(18.dp), ambientColor = Color(0x15000000), spotColor = Color(0x20000000))
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            val t = thumb.takeIf { !nb.locked }
            if (t != null) {
                Image(t.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                // cover colour as a thin spine with clean edge
                Row(Modifier.fillMaxHeight()) {
                    Box(Modifier.width(7.dp).fillMaxHeight().background(Color(nb.coverColor)))
                    Box(Modifier.width(0.8.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                }
            } else {
                val isCoverDark = PaperColors.isDark(nb.coverColor)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(listOf(Color(nb.coverColor), Color(nb.coverColor).copy(alpha = 0.72f)))
                    )
                ) {
                    Box(Modifier.width(10.dp).fillMaxHeight().background(Color(0x22000000)))
                    Text(
                        nb.title,
                        color = if (isCoverDark) Color.White else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 24.dp, top = 24.dp, end = 14.dp),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (nb.favorite) Icon(Icons.Default.Star, null, tint = Color(0xFFFFB800),
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0xCCFFFFFF), CircleShape).padding(4.dp).size(16.dp))
            if (nb.locked) Box(Modifier.align(Alignment.Center).size(56.dp).clip(CircleShape).background(Color(0x33FFFFFF)),
                contentAlignment = Alignment.Center) { Icon(Icons.Default.Lock, "Locked", tint = Color.White, modifier = Modifier.size(28.dp)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(nb.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${pages} page" + (if (pages == 1) "" else "s") + " · " + relativeTime(nb.updatedAt),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            NotebookMenu(nb, folders, menu, { menu = it }, onOpen, onProgress)
        }
    }
}

/** Long-press / ⋯ menu shared by grid cards and list rows. */
@Composable
private fun NotebookMenu(
    nb: Notebook, folders: List<Folder>, menu: Boolean, setMenu: (Boolean) -> Unit,
    onOpen: () -> Unit, onProgress: (String?) -> Unit,
) {
    val repo = NoteApp.instance.repo
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var moveMenu by remember { mutableStateOf(false) }
    var coverMenu by remember { mutableStateOf(false) }
    val setMenuState = setMenu
            Box {
                IconButton(onClick = { setMenuState(true) }, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.MoreHoriz, "More", Modifier.size(20.dp)) }
                DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { setMenuState(false) },
                    shape = RoundedCornerShape(16.dp),
                ) {
                    if (nb.trashed) {
                        DropdownMenuItem(
                            text = { Text("Restore") },
                            leadingIcon = { Icon(Icons.Default.Restore, null) },
                            onClick = { setMenuState(false); scope.launch { repo.restore(nb) } }
                        )
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            text = { Text("Delete forever", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { setMenuState(false); confirmDelete = true }
                        )
                    } else {
                        // Notebook Header inside menu
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text(nb.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(relativeTime(nb.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))

                        // Group 1: Open & Rename
                        DropdownMenuItem(
                            text = { Text("Open") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) },
                            onClick = { setMenuState(false); onOpen() }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                            onClick = { setMenuState(false); rename = true }
                        )

                        HorizontalDivider(Modifier.padding(vertical = 4.dp))

                        // Group 2: Organization & Style
                        DropdownMenuItem(
                            text = { Text(if (nb.favorite) "Remove from favorites" else "Add to favorites") },
                            leadingIcon = {
                                Icon(
                                    if (nb.favorite) Icons.Default.Star else Icons.Default.StarBorder,
                                    null,
                                    tint = if (nb.favorite) Color(0xFFFFB800) else LocalContentColor.current
                                )
                            },
                            onClick = { setMenuState(false); scope.launch { repo.setFavorite(nb, !nb.favorite) } }
                        )
                        DropdownMenuItem(
                            text = { Text("Move to folder…") },
                            leadingIcon = { Icon(Icons.Default.DriveFileMove, null) },
                            onClick = { setMenuState(false); moveMenu = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Cover colour…") },
                            leadingIcon = { Icon(Icons.Default.Palette, null) },
                            onClick = { setMenuState(false); coverMenu = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                            onClick = { setMenuState(false); scope.launch { repo.duplicateNotebook(nb) } }
                        )

                        HorizontalDivider(Modifier.padding(vertical = 4.dp))

                        // Group 3: Share & Security
                        DropdownMenuItem(
                            text = { Text("Share as PDF") },
                            leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) },
                            onClick = {
                                setMenuState(false)
                                onProgress("Exporting PDF…")
                                scope.launch {
                                    runCatching { Exporter.notebookToPdf(context, repo, nb) { i, n -> onProgress("Exporting “${nb.title}” — page $i of $n") } }
                                        .onSuccess { Exporter.share(context, it, "application/pdf") }
                                        .onFailure { Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_LONG).show() }
                                    onProgress(null)
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (nb.locked) "Remove lock" else "Lock with fingerprint / PIN") },
                            leadingIcon = { Icon(if (nb.locked) Icons.Default.LockOpen else Icons.Default.Lock, null) },
                            onClick = {
                                setMenuState(false)
                                val act = activity ?: return@DropdownMenuItem
                                Auth.authenticate(act, if (nb.locked) "Remove lock" else "Lock notebook", nb.title,
                                    onSuccess = { scope.launch { repo.setLocked(nb, !nb.locked) } })
                            }
                        )

                        HorizontalDivider(Modifier.padding(vertical = 4.dp))

                        // Group 4: Danger zone
                        DropdownMenuItem(
                            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = {
                                setMenuState(false)
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        val store = CollabStore.load(repo.notebookDir(nb.id))
                                        if (store != null) {
                                            runCatching { Supabase.rpc("nt_leave_board", JSONObject().put("p_code", store.code)) }
                                            RealtimeSync.broadcastBoardRemoved(store.code)
                                        }
                                    }
                                    repo.trash(nb)
                                }
                            }
                        )
                    }
                }
                DropdownMenu(moveMenu, { moveMenu = false }, shape = RoundedCornerShape(16.dp)) {
                    DropdownMenuItem(
                        text = { Text("No folder") },
                        leadingIcon = { Icon(Icons.Default.FolderOff, null) },
                        onClick = { moveMenu = false; scope.launch { repo.moveToFolder(nb, null) } }
                    )
                    folders.forEach { f ->
                        DropdownMenuItem(
                            text = { Text(f.name) },
                            leadingIcon = { Icon(Icons.Default.Folder, null, tint = Color(f.color)) },
                            onClick = { moveMenu = false; scope.launch { repo.moveToFolder(nb, f.id) } }
                        )
                    }
                    if (folders.isEmpty()) Text("Create a folder from the sidebar first.", style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(16.dp))
                }
                DropdownMenu(coverMenu, { coverMenu = false }) {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CoverColors.all.forEach { c -> ColorDot(c, c == nb.coverColor) { coverMenu = false; scope.launch { repo.setCover(nb, c) } } }
                    }
                }
            }
    if (rename) TextPromptDialog("Rename notebook", nb.title, label = "Title", onDismiss = { rename = false }) {
        rename = false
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
    if (confirmDelete) ConfirmDialog("Delete forever?", "“${nb.title}” and all its pages will be permanently deleted.",
        onDismiss = { confirmDelete = false }) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val store = CollabStore.load(repo.notebookDir(nb.id))
                if (store != null) {
                    runCatching { Supabase.rpc("nt_leave_board", JSONObject().put("p_code", store.code)) }
                    RealtimeSync.broadcastBoardRemoved(store.code)
                }
            }
            repo.deleteForever(nb)
        }
    }
}

private val libraryThumbCache = object : android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

internal fun trimLibraryThumbCache(level: Int) {
    com.anik.notetaker.trimLruCache(libraryThumbCache, level, 4 * 1024 * 1024)
}

@Composable
private fun rememberThumb(nb: Notebook): Bitmap? {
    val repo = NoteApp.instance.repo
    val key = "${nb.id}:${nb.updatedAt}"
    val cached = remember(key) { libraryThumbCache.get(key)?.takeIf { !it.isRecycled } }
    val thumb by produceState<Bitmap?>(cached, key) {
        if (cached != null) {
            value = cached
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            repo.thumbFile(nb.id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        }
        if (decoded != null) libraryThumbCache.put(key, decoded)
        value = decoded
    }
    return thumb
}

private fun greeting(): String = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    else -> "Good evening"
}

@Composable
private fun SectionTitle(text: String, trailing: String? = null) {
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        if (trailing != null) Text("  $trailing", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shows whether automatic backup is set up and when it last ran; tap to open settings. */
@Composable
private fun BackupBadge(status: AutoBackup.Status, onClick: () -> Unit) {
    val (icon, text, color) = when (status) {
        AutoBackup.Status.NotSetUp -> Triple(Icons.Default.CloudOff, "Backup not set up", MaterialTheme.colorScheme.tertiary)
        AutoBackup.Status.Running -> Triple(Icons.Default.CloudSync, "Backing up…", MaterialTheme.colorScheme.primary)
        is AutoBackup.Status.Done -> Triple(Icons.Default.CloudDone, "Backed up " + relativeTime(status.time), Color(0xFF1FA463))
        is AutoBackup.Status.Failed -> Triple(Icons.Default.CloudOff, "Backup failed", MaterialTheme.colorScheme.error)
    }
    Row(
        Modifier.clip(CircleShape).background(color.copy(alpha = 0.12f)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun QuickActions(
    onNotebook: () -> Unit,
    onQuick: () -> Unit,
    onPdf: () -> Unit,
    onScan: () -> Unit,
    onImages: () -> Unit,
    onShared: () -> Unit,
) {
    val scrollState = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(bottom = 6.dp)
    ) {
        ActionTile("New notebook", "Blank & lined", Icons.Default.AutoStories, Color(0xFF0D84FF), Modifier.width(148.dp), onNotebook)
        ActionTile("Quick note", "Instant page", Icons.Default.Bolt, Color(0xFFFF8A00), Modifier.width(148.dp), onQuick)
        ActionTile("Shared live", "Join link / code", Icons.Default.Groups, Color(0xFF6B4BFF), Modifier.width(148.dp), onShared)
        ActionTile("Import PDF", "Annotate", Icons.Default.PictureAsPdf, Color(0xFFE5484D), Modifier.width(148.dp), onPdf)
        ActionTile("Scan", "Doc scanner", Icons.Default.DocumentScanner, Color(0xFF1FA463), Modifier.width(148.dp), onScan)
        ActionTile("Images", "From photos", Icons.Default.Image, Color(0xFF7B5CFF), Modifier.width(148.dp), onImages)
    }
}

@Composable
private fun ActionTile(title: String, subtitle: String, icon: ImageVector, accent: Color, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 1.dp,
        modifier = modifier
    ) {
        Column(Modifier.padding(14.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Wide card for the "Continue writing" row: preview of the page you were on. */
@Composable
private fun ContinueCard(nb: Notebook, pages: Int, modifier: Modifier, onOpen: () -> Unit) {
    val thumb = rememberThumb(nb).takeIf { !nb.locked }
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 1.dp,
        modifier = modifier
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(78.dp).aspectRatio(0.74f).clip(RoundedCornerShape(12.dp))
                    .background(if (thumb != null) Color.White else Color(nb.coverColor))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) Image(thumb.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                else if (nb.locked) Icon(Icons.Default.Lock, null, tint = Color.White)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(nb.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text("Page ${(nb.lastPage + 1).coerceAtMost(pages.coerceAtLeast(1))} of ${pages.coerceAtLeast(1)}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(relativeTime(nb.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text("Continue  →", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** List-view row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookRow(nb: Notebook, pages: Int, folders: List<Folder>, onOpen: () -> Unit, onProgress: (String?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val thumb = rememberThumb(nb).takeIf { !nb.locked }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = onOpen, onLongClick = { menu = true })
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(44.dp).aspectRatio(0.74f).clip(RoundedCornerShape(8.dp))
                .background(if (thumb != null) Color.White else Color(nb.coverColor))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) Image(thumb.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
            else if (nb.locked) Icon(Icons.Default.Lock, null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(nb.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (nb.favorite) Icon(Icons.Default.Star, null, tint = Color(0xFFFFB800), modifier = Modifier.padding(start = 6.dp).size(16.dp))
            }
            Text("${pages} page" + (if (pages == 1) "" else "s"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(relativeTime(nb.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        NotebookMenu(nb, folders, menu, { menu = it }, onOpen, onProgress)
    }
}
