package com.anik.notetaker.ui.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
        if (uris.isNotEmpty()) importing("Saving scan…") { repo.importImagesAsPages(uris, currentFolderId, title = "Scan " + java.text.DateFormat.getDateInstance().format(java.util.Date())) }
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
        val byId = (notebooks + trashed).associateBy { it.id }
        hits = all.mapNotNull { h ->
            val nb = byId[h.notebookId]?.takeIf { !it.trashed } ?: return@mapNotNull null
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
        Column(
            Modifier.width(240.dp).fillMaxHeight().padding(12.dp)
        ) {
            Text("NoteTaker", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 16.dp))
            NavigationDrawerItem(label = { Text("All notebooks") }, icon = { Icon(Icons.Default.Book, null) },
                selected = filter == Filter.All, onClick = { filter = Filter.All })
            NavigationDrawerItem(label = { Text("Favorites") }, icon = { Icon(Icons.Default.Star, null) },
                selected = filter == Filter.Favorites, onClick = { filter = Filter.Favorites })
            NavigationDrawerItem(label = { Text("Trash (${trashed.size})") }, icon = { Icon(Icons.Default.Delete, null) },
                selected = filter == Filter.Trash, onClick = { filter = Filter.Trash })
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Folders", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 12.dp))
                IconButton(onClick = { showNewFolder = true }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(folders, key = { it.id }) { f ->
                    FolderItem(f, selected = (filter as? Filter.InFolder)?.folder?.id == f.id, onClick = { filter = Filter.InFolder(f) },
                        onRename = { name -> scope.launch { repo.renameFolder(f, name) } },
                        onDelete = { scope.launch { repo.deleteFolder(f); if ((filter as? Filter.InFolder)?.folder?.id == f.id) filter = Filter.All } })
                }
            }
            NavigationDrawerItem(label = { Text("Settings") }, icon = { Icon(Icons.Default.Settings, null) },
                selected = false, onClick = onSettings)
        }

        // ---------------------------------------------------------------- main area
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        query, { query = it },
                        placeholder = { Text("Search handwriting, PDFs and text…") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "Clear") } },
                        singleLine = true, shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Box {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            listOf("Recently edited", "Title", "Date created").forEachIndexed { i, label ->
                                DropdownMenuItem(text = { Text(label + if (sort == i) "  ✓" else "") }, onClick = {
                                    sort = i; app.prefs.sortOrder = i; sortMenu = false
                                })
                            }
                        }
                    }
                }
                progress?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                val title = when (val f = filter) {
                    Filter.All -> "All notebooks"
                    Filter.Favorites -> "Favorites"
                    Filter.Trash -> "Trash"
                    is Filter.InFolder -> f.folder.name
                }
                if (query.isNotBlank()) {
                    Text("${hits.size} results", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 12.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 96.dp)) {
                        items(hits, key = { it.pageId }) { h ->
                            Surface(
                                shape = RoundedCornerShape(12.dp), tonalElevation = 1.dp,
                                modifier = Modifier.fillMaxWidth().clickable { onOpen(h.notebook.id, h.pageId) },
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Text("${h.notebook.title} · page ${h.pageNumber}", style = MaterialTheme.typography.titleSmall)
                                    Text(h.snippet.replace("‹", "").replace("›", ""), style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        if (filter == Filter.Trash && trashed.isNotEmpty()) {
                            var confirmEmpty by remember { mutableStateOf(false) }
                            TextButton(onClick = { confirmEmpty = true }) { Text("Empty trash") }
                            if (confirmEmpty) ConfirmDialog("Empty trash?", "Permanently delete ${trashed.size} notebooks. This can't be undone.",
                                onDismiss = { confirmEmpty = false }) { scope.launch { trashed.forEach { repo.deleteForever(it) } } }
                        }
                    }
                    if (shown.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(if (filter == Filter.Trash) "Trash is empty" else "No notebooks yet. Tap “New” to start writing.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(170.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        contentPadding = PaddingValues(bottom = 110.dp),
                    ) {
                        items(shown, key = { it.id }) { nb ->
                            NotebookCard(nb, folders, onOpen = { if (!nb.trashed) onOpen(nb.id, null) }, onProgress = { progress = it })
                        }
                    }
                }
            }

            Box(Modifier.align(Alignment.BottomEnd).padding(24.dp)) {
                ExtendedFloatingActionButton(
                    onClick = { addMenu = true },
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text("New") },
                )
                DropdownMenu(addMenu, { addMenu = false }) {
                    DropdownMenuItem(text = { Text("New notebook") }, leadingIcon = { Icon(Icons.Default.Book, null) },
                        onClick = { addMenu = false; showNew = true })
                    DropdownMenuItem(text = { Text("Import PDF") }, leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) },
                        onClick = { addMenu = false; pdfPicker.launch(arrayOf("application/pdf")) })
                    DropdownMenuItem(text = { Text("Import images") }, leadingIcon = { Icon(Icons.Default.Image, null) },
                        onClick = { addMenu = false; imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                    DropdownMenuItem(text = { Text("Scan document") }, leadingIcon = { Icon(Icons.Default.DocumentScanner, null) },
                        onClick = { addMenu = false; startScan() })
                    DropdownMenuItem(text = { Text("New folder") }, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) },
                        onClick = { addMenu = false; showNewFolder = true })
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
private fun FolderItem(f: Folder, selected: Boolean, onClick: () -> Unit, onRename: (String) -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Box {
        NavigationDrawerItem(
            label = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            icon = { Icon(Icons.Default.Folder, null, tint = Color(f.color)) },
            selected = selected, onClick = onClick,
            badge = { IconButton({ menu = true }, Modifier.size(28.dp)) { Icon(Icons.Default.MoreVert, null) } },
        )
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; rename = true })
            DropdownMenuItem(text = { Text("Delete folder") }, onClick = { menu = false; confirm = true })
        }
    }
    if (rename) TextPromptDialog("Rename folder", f.name, onDismiss = { rename = false }) { rename = false; if (it.isNotBlank()) onRename(it) }
    if (confirm) ConfirmDialog("Delete folder?", "Notebooks inside are kept and moved to All notebooks.", onDismiss = { confirm = false }, onConfirm = onDelete)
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
            Modifier.fillMaxWidth().aspectRatio(0.72f)
                .shadow(4.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Color(nb.coverColor))
        ) {
            val t = thumb
            if (t != null) {
                Image(t.asImageBitmap(), null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().padding(start = 10.dp).clip(RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)))
            } else {
                Text(nb.title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 22.dp, top = 22.dp, end = 12.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            // binding strip
            Box(Modifier.width(10.dp).fillMaxHeight().background(Color(nb.coverColor)))
            if (nb.favorite) Icon(Icons.Default.Star, null, tint = Color(0xFFFFC94D),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color(0x55000000), CircleShape).padding(3.dp).size(18.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                Text(nb.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(relativeTime(nb.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    if (nb.trashed) {
                        DropdownMenuItem(text = { Text("Restore") }, onClick = { menu = false; scope.launch { repo.restore(nb) } })
                        DropdownMenuItem(text = { Text("Delete forever") }, onClick = { menu = false; confirmDelete = true })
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
                        DropdownMenuItem(text = { Text("Export as PDF") }, onClick = {
                            menu = false
                            onProgress("Exporting PDF…")
                            scope.launch {
                                runCatching { Exporter.notebookToPdf(context, repo, nb) }
                                    .onSuccess { Exporter.share(context, it, "application/pdf") }
                                    .onFailure { Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_LONG).show() }
                                onProgress(null)
                            }
                        })
                        DropdownMenuItem(text = { Text("Move to trash") }, onClick = { menu = false; scope.launch { repo.trash(nb) } })
                    }
                }
                DropdownMenu(moveMenu, { moveMenu = false }) {
                    DropdownMenuItem(text = { Text("No folder") }, onClick = { moveMenu = false; scope.launch { repo.moveToFolder(nb, null) } })
                    folders.forEach { f ->
                        DropdownMenuItem(text = { Text(f.name) }, leadingIcon = { Icon(Icons.Default.Folder, null, tint = Color(f.color)) },
                            onClick = { moveMenu = false; scope.launch { repo.moveToFolder(nb, f.id) } })
                    }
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
