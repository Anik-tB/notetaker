package com.anik.notetaker.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkRemove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Wallpaper
import com.anik.notetaker.data.PdfBookmark
import com.anik.notetaker.data.PdfSource
import com.anik.notetaker.ui.isAppDark
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anik.notetaker.ai.StudyAssistant
import com.anik.notetaker.data.Page
import com.anik.notetaker.data.Template
import com.anik.notetaker.ink.DEFAULT_PALETTE
import com.anik.notetaker.ink.EditorSession
import com.anik.notetaker.ink.TextItem
import com.anik.notetaker.ui.ColorDot
import com.anik.notetaker.ui.TemplatePicker

// ---------------------------------------------------------------------------- pages panel

@Composable
fun PagesPanel(
    session: EditorSession,
    pages: List<Page>,
    currentIndex: Int,
    versions: Map<Long, Int>,
    onGo: (Int) -> Unit,
    onAddAfter: (Page) -> Unit,
    onDuplicate: (Page) -> Unit,
    onMove: (Int, Int) -> Unit,
    onStyle: (Page) -> Unit,
    onClear: (Page) -> Unit,
    onBookmark: (Page) -> Unit,
    onDelete: (Page) -> Unit,
    onClose: () -> Unit,
) {
    val listState = rememberLazyListState()
    var selectedTab by remember { mutableStateOf(0) } // 0 = All, 1 = Bookmarks, 2 = Outline
    val pdfFile = remember(pages) { pages.firstNotNullOfOrNull { session.pdfFile(it) } }
    var outlines by remember { mutableStateOf<List<PdfBookmark>>(emptyList()) }
    var loadingOutline by remember { mutableStateOf(false) }

    LaunchedEffect(pdfFile) {
        if (pdfFile != null) {
            loadingOutline = true
            outlines = PdfSource.outline(pdfFile)
            loadingOutline = false
        }
    }

    val visible = pages.withIndex().filter { selectedTab != 1 || it.value.bookmarked }
    LaunchedEffect(Unit) {
        if (visible.isNotEmpty()) listState.scrollToItem(currentIndex.coerceIn(0, visible.lastIndex))
    }
    Surface(
        Modifier.padding(12.dp).width(280.dp).fillMaxHeight(),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isAppDark) Color(0x28FFFFFF) else Color(0x14000000)),
        shadowElevation = 14.dp
    ) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pages (${pages.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selectedTab == 0, { selectedTab = 0 }, label = { Text("All") })
                FilterChip(selectedTab == 1, { selectedTab = 1 }, label = { Text("Bookmarked") },
                    leadingIcon = { Icon(Icons.Default.Bookmark, null, Modifier.size(16.dp)) })
                if (pdfFile != null || outlines.isNotEmpty()) {
                    FilterChip(selectedTab == 2, { selectedTab = 2 }, label = { Text("Outline") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, null, Modifier.size(16.dp)) })
                }
            }
            if (selectedTab == 1 && visible.isEmpty()) {
                Text("No bookmarks yet. Use ⋮ → Bookmark this page.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp))
            }
            if (selectedTab == 2) {
                if (loadingOutline) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else if (outlines.isEmpty()) {
                    Text("No outline or table of contents found in this document.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp).weight(1f))
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(outlines.size) { idx ->
                            val b = outlines[idx]
                            Surface(
                                onClick = { if (pages.isNotEmpty()) onGo(b.pageIndex.coerceIn(0, pages.size - 1)) },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth().padding(start = (b.level * 12).coerceAtMost(48).dp)
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        b.title,
                                        style = if (b.level == 0) MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) else MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "p. ${b.pageIndex + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(visible.size, key = { visible[it].value.id }) { k ->
                        val (i, page) = visible[k]
                        PageThumb(session, page, i, i == currentIndex, versions[page.id] ?: 0, pages.size,
                            onClick = { onGo(i) }, onAddAfter = { onAddAfter(page) }, onDuplicate = { onDuplicate(page) },
                            onMove = { to -> onMove(i, to) }, onStyle = { onStyle(page) }, onClear = { onClear(page) },
                            onBookmark = { onBookmark(page) }, onDelete = { onDelete(page) })
                    }
                }
            }
            HorizontalDivider()
            TextButton(onClick = { pages.lastOrNull()?.let(onAddAfter) }, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                AddIcon(); Spacer(Modifier.width(6.dp)); Text("Add page at end")
            }
        }
    }
}

@Composable
private fun PageThumb(
    session: EditorSession, page: Page, index: Int, current: Boolean, version: Int, count: Int,
    onClick: () -> Unit, onAddAfter: () -> Unit, onDuplicate: () -> Unit, onMove: (Int) -> Unit,
    onStyle: () -> Unit, onClear: () -> Unit, onBookmark: () -> Unit, onDelete: () -> Unit,
) {
    val cached = remember(page, version) { session.cachedThumbnail(page, 260) }
    val bmp by produceState<Bitmap?>(cached, page, version) {
        if (cached != null) {
            value = cached
            return@produceState
        }
        if (value != null && version > 0) kotlinx.coroutines.delay(400) // let fast edits settle before re-rendering
        value = runCatching { session.thumbnail(page, 260) }.getOrNull()
    }
    var menu by remember { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(maxOf(page.width.coerceAtLeast(1f) / page.height.coerceAtLeast(1f), 1f / EditorSession.THUMB_MAX_RATIO))
                .clip(RoundedCornerShape(12.dp))
                .background(Color(page.paperColor))
                .border(if (current) 3.dp else 1.dp, if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
        ) {
            bmp?.let { Image(it.asImageBitmap(), "Page ${index + 1}", Modifier.fillMaxSize()) }
            if (page.bookmarked) Icon(Icons.Default.Bookmark, "Bookmarked", tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Page options") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Insert page after") }, onClick = { menu = false; onAddAfter() })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; onDuplicate() })
                    if (index > 0) DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; onMove(index - 1) })
                    if (index < count - 1) DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; onMove(index + 1) })
                    DropdownMenuItem(text = { Text(if (page.bookmarked) "Remove bookmark" else "Bookmark") }, onClick = { menu = false; onBookmark() })
                    DropdownMenuItem(text = { Text("Template & paper…") }, onClick = { menu = false; onStyle() })
                    DropdownMenuItem(text = { Text("Clear page") }, onClick = { menu = false; onClear() })
                    DropdownMenuItem(text = { Text("Delete page", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- page style

@Composable
fun PageStyleDialog(page: Page, onDismiss: () -> Unit, onApply: (Template, Int, Boolean, Boolean) -> Unit) {
    var template by remember { mutableStateOf(Template.of(page.template)) }
    var paper by remember { mutableIntStateOf(page.paperColor) }
    var all by remember { mutableStateOf(false) }
    var infinite by remember { mutableStateOf(page.infinite) }
    val isBackground = page.pdfFile != null || page.imageFile != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Page template & paper") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (page.pdfFile != null || page.imageFile != null) {
                    Text("This page shows a PDF/image, so only the paper colour around it changes.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
                }
                TemplatePicker(template, paper, { template = it }, { paper = it })
                if (!isBackground) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Checkbox(infinite, { infinite = it })
                    Text("Infinite page (grows as you write)")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(all, { all = it })
                    Text("Apply to all pages (and new pages)")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(template, paper, all, infinite) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------------------- text

private val TEXT_SIZES = floatArrayOf(12f, 14f, 16f, 18f, 20f, 24f, 28f, 36f, 48f, 64f)

/** Floating bar shown while a text box is being typed in on the page. */
@Composable
fun TextFormatBar(
    state: com.anik.notetaker.ink.NoteCanvasView.TextEditState,
    onSize: (Float) -> Unit, onBold: (Boolean) -> Unit, onColor: (Int) -> Unit,
    onDelete: () -> Unit, onDone: () -> Unit, onFont: (Int) -> Unit = {},
) {
    val isDark = isAppDark
    Surface(
        shape = CircleShape,
        color = if (isDark) Color(0xF01E2026) else Color(0xF8FFFFFF),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isDark) Color(0x2EFFFFFF) else Color(0x18000000)),
        shadowElevation = if (isDark) 4.dp else 6.dp
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // Hand-drawn (Excalidraw) font ⇄ clean font
            Row(Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp)) {
                listOf(com.anik.notetaker.ink.Fonts.HAND to "Hand", com.anik.notetaker.ink.Fonts.SANS to "Clean").forEach { (f, label) ->
                    val on = state.font == f
                    Box(
                        Modifier.clip(CircleShape).background(if (on) MaterialTheme.colorScheme.surface else Color.Transparent)
                            .clickable { onFont(f) }.padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(label, fontFamily = if (f == com.anik.notetaker.ink.Fonts.HAND) com.anik.notetaker.ui.HandFont else null,
                            fontSize = if (f == com.anik.notetaker.ink.Fonts.HAND) 17.sp else 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = { onSize(TEXT_SIZES.lastOrNull { it < state.size - 0.5f } ?: TEXT_SIZES.first()) }) {
                Text("A", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            Text("${state.size.toInt()}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(30.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick = { onSize(TEXT_SIZES.firstOrNull { it > state.size + 0.5f } ?: TEXT_SIZES.last()) }) {
                Text("A", fontSize = 21.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                Modifier.size(36.dp).clip(CircleShape)
                    .background(if (state.bold) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .clickable { onBold(!state.bold) },
                contentAlignment = Alignment.Center,
            ) { Text("B", fontSize = 18.sp, fontWeight = FontWeight.Black) }
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                DEFAULT_PALETTE.forEach { c -> ColorDot(c, c == state.color, 26.dp) { onColor(c) } }
            }
            Spacer(Modifier.width(4.dp))
            if (state.existing) TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            Button(onClick = onDone, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) { Text("Done") }
        }
    }
}

@Composable
fun ConvertTextDialog(initial: String, onDismiss: () -> Unit, onCopy: (String) -> Unit, onReplace: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Handwriting → text") },
        text = {
            Column {
                Text("Fix anything that was misread, then replace the ink or copy the text.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = com.anik.notetaker.ui.HandFont))
                Text("“Replace” puts it on the page in the Excalidraw hand-drawn font.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onReplace(text) }, enabled = text.isNotBlank()) { Text("Replace ink") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onCopy(text) }) { Text("Copy") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

// ---------------------------------------------------------------------------- search in notebook

data class NotebookHit(val index: Int, val snippet: String)

@Composable
fun NotebookSearchDialog(search: suspend (String) -> List<NotebookHit>, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<NotebookHit>>(emptyList()) }
    LaunchedEffect(q) {
        kotlinx.coroutines.delay(200)
        hits = if (q.isBlank()) emptyList() else search(q)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Search this notebook") },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Words in handwriting, PDF or text") })
                Text("Handwriting is indexed a few seconds after writing.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                    itemsIndexed(hits) { _, h ->
                        Column(Modifier.fillMaxWidth().clickable { onGo(h.index) }.padding(vertical = 8.dp)) {
                            Text("Page ${h.index + 1}", style = MaterialTheme.typography.titleSmall)
                            Text(h.snippet.replace("‹", "").replace("›", ""), style = MaterialTheme.typography.bodySmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

// ---------------------------------------------------------------------------- AI panel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiPanel(
    hasKey: Boolean,
    run: suspend (StudyAssistant.Action, Boolean, String) -> StudyAssistant.Result,
    onInsert: (String) -> Unit,
    onCopy: (String) -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    var wholeNotebook by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<Pair<StudyAssistant.Action, String>?>(null) }
    var result by remember { mutableStateOf<StudyAssistant.Result?>(null) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(pending) {
        val p = pending ?: return@LaunchedEffect
        loading = true
        result = run(p.first, wholeNotebook, p.second)
        loading = false
        pending = null
    }

    Surface(
        Modifier.padding(12.dp).width(400.dp).fillMaxHeight(),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isAppDark) Color(0x28FFFFFF) else Color(0x14000000)),
        shadowElevation = 14.dp
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AI study assistant", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close") }
            }
            if (!hasKey) {
                Text("Add your Anthropic API key in Settings to use the assistant. Your notes are only sent when you tap an action.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onSettings) { Text("Open settings") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!wholeNotebook, { wholeNotebook = false }, label = { Text("This page") })
                FilterChip(wholeNotebook, { wholeNotebook = true }, label = { Text("Whole notebook") })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StudyAssistant.Action.entries.filter { it != StudyAssistant.Action.ASK }.forEach { a ->
                    OutlinedButton(onClick = { pending = a to "" }, enabled = !loading) { Text(a.label) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                OutlinedTextField(question, { question = it }, modifier = Modifier.weight(1f), placeholder = { Text("Ask about your notes…") }, maxLines = 3)
                Button(onClick = { pending = StudyAssistant.Action.ASK to question }, enabled = question.isNotBlank() && !loading,
                    modifier = Modifier.padding(start = 6.dp)) { Text("Ask") }
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    result is StudyAssistant.Result.Error -> Text((result as StudyAssistant.Result.Error).message, color = MaterialTheme.colorScheme.error)
                    result is StudyAssistant.Result.Ok -> SelectionContainer(Modifier.verticalScroll(rememberScrollState())) {
                        Text((result as StudyAssistant.Result.Ok).text, style = MaterialTheme.typography.bodyMedium)
                    }
                    else -> Text("Summaries, explanations, quizzes and flashcards from your handwriting and PDFs.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            (result as? StudyAssistant.Result.Ok)?.let { ok ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Button(onClick = { onInsert(ok.text) }) { Text("Put on page") }
                    OutlinedButton(onClick = { onCopy(ok.text) }) { Text("Copy") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- Notebook Drawer Menu & Shortcuts

@Composable
fun EditorMenuDialog(
    notebookTitle: String,
    pageLabel: String,
    curPageBookmarked: Boolean,
    currentPaperColor: Int = com.anik.notetaker.data.PaperColors.WHITE,
    readOnly: Boolean,
    laserActive: Boolean,
    collabActive: Boolean,
    onHome: () -> Unit,
    onSavePdf: () -> Unit,
    onShareImage: () -> Unit,
    onCollab: () -> Unit,
    onSearch: () -> Unit,
    onAllPages: () -> Unit,
    onAddPage: () -> Unit,
    onDuplicatePage: () -> Unit,
    onRename: () -> Unit,
    onPaperColor: (Int) -> Unit,
    onPageStyle: () -> Unit,
    onBookmark: () -> Unit,
    onResetCanvas: () -> Unit,
    onDeletePage: () -> Unit,
    onInsertSticky: () -> Unit,
    onInsertPageLink: () -> Unit,
    onOpenWeb: () -> Unit,
    onScan: () -> Unit,
    onInsertPdf: () -> Unit,
    onInsertImages: () -> Unit,
    onToggleLaser: () -> Unit,
    onToggleReadOnly: () -> Unit,
    onHelp: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(notebookTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (pageLabel.isNotBlank()) {
                        Text(pageLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, "Close")
                }
            }
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MenuSection("Storage & Export")
                EditorMenuItem("All notebooks / Home", Icons.AutoMirrored.Filled.ArrowBack, shortcut = "Ctrl+H") { onDismiss(); onHome() }
                EditorMenuItem("Save PDF to device…", Icons.Default.Download) { onDismiss(); onSavePdf() }
                EditorMenuItem("Export page as image", Icons.Default.Image, shortcut = "Ctrl+Shift+E") { onDismiss(); onShareImage() }
                EditorMenuItem(if (collabActive) "Shared live · invite…" else "Collaborate live…", Icons.Default.Groups) { onDismiss(); onCollab() }
                if (collabActive) EditorMenuItem("History & flashcards (web)…", Icons.Default.Language) { onDismiss(); onOpenWeb() }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                MenuSection("Canvas & Tools")
                EditorMenuItem("Find on canvas", Icons.Default.Search, shortcut = "Ctrl+F") { onDismiss(); onSearch() }
                EditorMenuItem("All pages…", Icons.Default.GridView, shortcut = "G") { onDismiss(); onAllPages() }
                EditorMenuItem("Help & shortcuts", HelpIcon, shortcut = "?") { onDismiss(); onHelp() }
                EditorMenuItem("Reset the canvas", Icons.Default.Delete, danger = true) { onDismiss(); onResetCanvas() }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                MenuSection("Preferences")
                Text(
                    "Canvas background",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, top = 2.dp, bottom = 4.dp)
                )
                @OptIn(ExperimentalMaterial3Api::class)
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.anik.notetaker.data.PaperColors.all.forEach { c ->
                            val isSel = c == currentPaperColor
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(c))
                                    .border(
                                        width = if (isSel) 2.5.dp else 1.dp,
                                        color = if (isSel) Color(0xFF6965DB) else MaterialTheme.colorScheme.outlineVariant,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onPaperColor(c) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSel) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = if (com.anik.notetaker.data.PaperColors.isDark(c)) Color.White else Color.Black,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                EditorMenuItem("Rename notebook…", Icons.Default.Edit) { onDismiss(); onRename() }
                EditorMenuItem("Page template & paper…", Icons.Default.Wallpaper) { onDismiss(); onPageStyle() }
                EditorMenuItem(if (curPageBookmarked) "Remove bookmark" else "Bookmark this page", Icons.Default.Bookmark) { onDismiss(); onBookmark() }
                EditorMenuItem(if (laserActive) "Laser pointer: on" else "Laser pointer (presenting)", Icons.Default.FlashOn) { onDismiss(); onToggleLaser() }
                EditorMenuItem(if (readOnly) "Turn off read-only" else "Read-only mode", if (readOnly) Icons.Default.LockOpen else Icons.Default.Lock) { onDismiss(); onToggleReadOnly() }
                EditorMenuItem("Settings", Icons.Default.Settings) { onDismiss(); onSettings() }

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                MenuSection("Page Actions & Insert")
                EditorMenuItem("Add page after this", Icons.Default.Add, shortcut = "Ctrl+N") { onDismiss(); onAddPage() }
                EditorMenuItem("Duplicate this page", Icons.Default.ContentCopy) { onDismiss(); onDuplicatePage() }
                EditorMenuItem("Delete this page", Icons.Default.Delete, danger = true) { onDismiss(); onDeletePage() }
                EditorMenuItem("Sticky note", Icons.AutoMirrored.Filled.StickyNote2) { onDismiss(); onInsertSticky() }
                EditorMenuItem("Link to a page…", Icons.Default.Link) { onDismiss(); onInsertPageLink() }
                EditorMenuItem("Scan document…", Icons.Default.DocumentScanner) { onDismiss(); onScan() }
                EditorMenuItem("PDF pages…", Icons.Default.PictureAsPdf) { onDismiss(); onInsertPdf() }
                EditorMenuItem("Images as pages…", Icons.Default.Image) { onDismiss(); onInsertImages() }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun EditorMenuItem(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    shortcut: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(icon, null, tint = color, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.bodyMedium, color = color, fontWeight = if (danger) FontWeight.SemiBold else FontWeight.Normal)
        }
        if (shortcut != null) {
            Text(
                shortcut,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
        }
    }
}

@Composable
fun HelpShortcutsDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HelpIcon, null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Help & Shortcuts")
            }
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("GESTURES & STYLUS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                ShortcutRow("Focus Pen click", "Toggle between drawing tool & eraser")
                ShortcutRow("Focus Pen hold", "Temporary eraser while drawing")
                ShortcutRow("2-finger tap", "Undo last stroke")
                ShortcutRow("3-finger tap", "Redo last stroke")
                ShortcutRow("Hold end of stroke", "Convert rough drawing to shape")
                ShortcutRow("Pinch 2 fingers", "Zoom canvas in / out")
                ShortcutRow("Drag 2 fingers", "Pan / scroll page")

                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("KEYBOARD SHORTCUTS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                ShortcutRow("P or 7", "Draw (Pen)")
                ShortcutRow("H or 8", "Highlighter")
                ShortcutRow("E or 0", "Eraser")
                ShortcutRow("V or 1", "Select (Lasso)")
                ShortcutRow("R or 2", "Rectangle shape")
                ShortcutRow("D or 3", "Diamond shape")
                ShortcutRow("O or 4", "Ellipse / Circle")
                ShortcutRow("A or 5", "Arrow")
                ShortcutRow("L or 6", "Line")
                ShortcutRow("T or 9", "Text box")
                ShortcutRow("Ctrl + Z", "Undo")
                ShortcutRow("Ctrl + Y / Ctrl+Shift+Z", "Redo")
                ShortcutRow("Ctrl + C / X / V", "Copy / Cut / Paste")
                ShortcutRow("Ctrl + D", "Duplicate selection")
                ShortcutRow("Delete", "Delete selection")
                ShortcutRow("Ctrl + F", "Find on canvas")
                ShortcutRow("Ctrl + N", "Add new page")
                ShortcutRow("?", "Show shortcuts help")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Got it") } }
    )
}

@Composable
private fun ShortcutRow(key: String, desc: String) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)) {
            Text(key, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}
