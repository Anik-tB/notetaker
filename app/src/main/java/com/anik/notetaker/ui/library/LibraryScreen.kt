package com.anik.notetaker.ui.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anik.notetaker.NoteApp
import com.anik.notetaker.data.CoverColors
import com.anik.notetaker.data.Exporter
import com.anik.notetaker.data.Folder
import com.anik.notetaker.data.Notebook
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

private sealed interface Filter {
    data object All : Filter
    data object Favorites : Filter
    data object Trash : Filter
    data class InFolder(val folder: Folder) : Filter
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
    var addMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var hits by remember { mutableStateOf<List<HitRow>>(emptyList()) }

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
        if (uris.isNotEmpty()) importing("Saving scan…") {
            repo.importImagesAsPages(uris, currentFolderId, title = "Scan " + java.text.DateFormat.getDateInstance().format(java.util.Date()))
        }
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
        is Filter.InFolder -> notebooks.filter { it.folderId == f.folder.id }
    }.let { list ->
        when (sort) {
            1 -> list.sortedBy { it.title.lowercase() }
            2 -> list.sortedByDescending { it.createdAt }
            else -> list.sortedByDescending { it.updatedAt }
        }
    }

    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        // ---------------------------------------------------------------- sidebar
        Column(Modifier.width(250.dp).fillMaxHeight().padding(start = 14.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 22.dp)) {
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF0D84FF), Color(0xFF6A5BFF)))),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Edit, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
                Spacer(Modifier.width(12.dp))
                Text("NoteTaker", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            NavItem("All notes", Icons.Default.AutoStories, filter == Filter.All, count = notebooks.size) { filter = Filter.All; query = "" }
            NavItem("Favorites", Icons.Default.Star, filter == Filter.Favorites, count = notebooks.count { it.favorite }) { filter = Filter.Favorites; query = "" }
            NavItem("Recently deleted", Icons.Default.Delete, filter == Filter.Trash, count = trashed.size) { filter = Filter.Trash; query = "" }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp)) {
                Text("Folders", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 14.dp))
                IconButton(onClick = { showNewFolder = true }) { Icon(Icons.Default.CreateNewFolder, "New folder", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(folders, key = { it.id }) { f ->
                    FolderItem(f, notebooks.count { it.folderId == f.id }, selected = (filter as? Filter.InFolder)?.folder?.id == f.id,
                        onClick = { filter = Filter.InFolder(f); query = "" },
                        onRename = { name -> scope.launch { repo.renameFolder(f, name) } },
                        onDelete = { scope.launch { repo.deleteFolder(f); if ((filter as? Filter.InFolder)?.folder?.id == f.id) filter = Filter.All } })
                }
                if (folders.isEmpty()) item {
                    Text("Group notebooks into folders with the + button.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                }
            }
            NavItem("Settings", Icons.Default.Settings, false, onClick = onSettings)
        }

        // ---------------------------------------------------------------- main area
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Surface(
                Modifier.fillMaxSize().padding(14.dp),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
                    val title = when (val f = filter) {
                        Filter.All -> "All notes"
                        Filter.Favorites -> "Favorites"
                        Filter.Trash -> "Recently deleted"
                        is Filter.InFolder -> f.folder.name
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (query.isBlank()) title else "Search", style = MaterialTheme.typography.headlineMedium)
                            Text(
                                if (query.isBlank()) "${shown.size} notebook" + (if (shown.size == 1) "" else "s") else "${hits.size} matching pages",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SearchPill(query, { query = it }, Modifier.width(340.dp))
                        Box {
                            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                            DropdownMenu(sortMenu, { sortMenu = false }) {
                                listOf("Recently edited", "Title", "Date created").forEachIndexed { i, label ->
                                    DropdownMenuItem(text = { Text(label) }, trailingIcon = { if (sort == i) Text("✓") }, onClick = {
                                        sort = i; app.prefs.sortOrder = i; sortMenu = false
                                    })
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

                    if (query.isNotBlank()) {
                        SearchResults(hits) { onOpen(it.notebook.id, it.pageId) }
                    } else if (shown.isEmpty()) {
                        EmptyState(filter == Filter.Trash) { showNew = true }
                    } else {
                        if (filter == Filter.Trash) {
                            var confirmEmpty by remember { mutableStateOf(false) }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                                Text("Items stay here until you delete them.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                TextButton(onClick = { confirmEmpty = true }) { Text("Empty", color = MaterialTheme.colorScheme.error) }
                            }
                            if (confirmEmpty) ConfirmDialog("Empty trash?", "Permanently delete ${trashed.size} notebooks. This can't be undone.",
                                onDismiss = { confirmEmpty = false }) { scope.launch { trashed.forEach { repo.deleteForever(it) } } }
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(176.dp),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                            verticalArrangement = Arrangement.spacedBy(26.dp),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 120.dp),
                        ) {
                            if (filter == Filter.All && sort == 0 && shown.size > 4) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Text("Recent", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 2.dp))
                                }
                            }
                            items(shown, key = { it.id }) { nb ->
                                NotebookCard(nb, folders, onOpen = { if (!nb.trashed) onOpen(nb.id, null) }, onProgress = { progress = it })
                            }
                        }
                    }
                }
            }

            // New button
            Box(Modifier.align(Alignment.BottomEnd).padding(40.dp)) {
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
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    AddItem("Folder", "Group notebooks", Icons.Default.CreateNewFolder) { addMenu = false; showNewFolder = true }
                }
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
    if (showNewFolder) TextPromptDialog("New folder", "", onDismiss = { showNewFolder = false }) { name ->
        showNewFolder = false
        if (name.isNotBlank()) scope.launch { repo.createFolder(name, CoverColors.all.random()) }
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
        modifier.height(46.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 16.dp),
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
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; rename = true })
            DropdownMenuItem(text = { Text("Delete folder", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; confirm = true })
        }
    }
    if (rename) TextPromptDialog("Rename folder", f.name, onDismiss = { rename = false }) { rename = false; if (it.isNotBlank()) onRename(it) }
    if (confirm) ConfirmDialog("Delete folder?", "Notebooks inside are kept and moved to All notes.", onDismiss = { confirm = false }, onConfirm = onDelete)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookCard(nb: Notebook, folders: List<Folder>, onOpen: () -> Unit, onProgress: (String?) -> Unit) {
    val repo = NoteApp.instance.repo
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var moveMenu by remember { mutableStateOf(false) }
    var coverMenu by remember { mutableStateOf(false) }

    val thumb by produceState<Bitmap?>(null, nb.id, nb.updatedAt) {
        value = withContext(Dispatchers.IO) {
            repo.thumbFile(nb.id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        }
    }

    Column(Modifier.combinedClickable(onClick = onOpen, onLongClick = { menu = true })) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.74f)
                .shadow(10.dp, RoundedCornerShape(18.dp), ambientColor = Color(0x22000000), spotColor = Color(0x33000000))
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            val t = thumb
            if (t != null) {
                Image(t.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
                // cover colour as a thin spine
                Box(Modifier.width(7.dp).fillMaxHeight().background(Color(nb.coverColor)))
            } else {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(listOf(Color(nb.coverColor), Color(nb.coverColor).copy(alpha = 0.72f)))
                    )
                ) {
                    Box(Modifier.width(10.dp).fillMaxHeight().background(Color(0x22000000)))
                    Text(nb.title, color = Color.White, style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 24.dp, top = 24.dp, end = 14.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
            if (nb.favorite) Icon(Icons.Default.Star, null, tint = Color(0xFFFFB800),
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0xCCFFFFFF), CircleShape).padding(4.dp).size(16.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(nb.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(relativeTime(nb.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(34.dp)) { Icon(Icons.Default.MoreHoriz, "More", Modifier.size(20.dp)) }
                DropdownMenu(menu, { menu = false }) {
                    if (nb.trashed) {
                        DropdownMenuItem(text = { Text("Restore") }, onClick = { menu = false; scope.launch { repo.restore(nb) } })
                        DropdownMenuItem(text = { Text("Delete forever", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; confirmDelete = true })
                    } else {
                        DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; onOpen() })
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; rename = true })
                        DropdownMenuItem(
                            text = { Text(if (nb.favorite) "Remove from favorites" else "Add to favorites") },
                            leadingIcon = { Icon(if (nb.favorite) Icons.Default.StarBorder else Icons.Default.Star, null) },
                            onClick = { menu = false; scope.launch { repo.setFavorite(nb, !nb.favorite) } })
                        DropdownMenuItem(text = { Text("Move to folder…") }, onClick = { menu = false; moveMenu = true })
                        DropdownMenuItem(text = { Text("Cover colour…") }, onClick = { menu = false; coverMenu = true })
                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; scope.launch { repo.duplicateNotebook(nb) } })
                        DropdownMenuItem(text = { Text("Share as PDF") }, onClick = {
                            menu = false
                            onProgress("Exporting PDF…")
                            scope.launch {
                                runCatching { Exporter.notebookToPdf(context, repo, nb) }
                                    .onSuccess { Exporter.share(context, it, "application/pdf") }
                                    .onFailure { Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_LONG).show() }
                                onProgress(null)
                            }
                        })
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; scope.launch { repo.trash(nb) } })
                    }
                }
                DropdownMenu(moveMenu, { moveMenu = false }) {
                    DropdownMenuItem(text = { Text("No folder") }, onClick = { moveMenu = false; scope.launch { repo.moveToFolder(nb, null) } })
                    folders.forEach { f ->
                        DropdownMenuItem(text = { Text(f.name) }, leadingIcon = { Icon(Icons.Default.Folder, null, tint = Color(f.color)) },
                            onClick = { moveMenu = false; scope.launch { repo.moveToFolder(nb, f.id) } })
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
        }
    }
    if (rename) TextPromptDialog("Rename notebook", nb.title, label = "Title", onDismiss = { rename = false }) {
        rename = false
        scope.launch { repo.renameNotebook(nb, it) }
    }
    if (confirmDelete) ConfirmDialog("Delete forever?", "“${nb.title}” and all its pages will be permanently deleted.",
        onDismiss = { confirmDelete = false }) { scope.launch { repo.deleteForever(nb) } }
}
