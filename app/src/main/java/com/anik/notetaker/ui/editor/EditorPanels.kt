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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import com.anik.notetaker.data.PdfBookmark
import com.anik.notetaker.data.PdfSource
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    LaunchedEffect(Unit) { listState.scrollToItem(currentIndex.coerceAtLeast(0)) }
    Surface(Modifier.padding(12.dp).width(280.dp).fillMaxHeight(), shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface, shadowElevation = 14.dp) {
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
                                onClick = { onGo(b.pageIndex.coerceIn(0, pages.size - 1)) },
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
    val bmp by produceState<Bitmap?>(null, page, version) {
        if (version > 0) kotlinx.coroutines.delay(400) // let fast edits settle before re-rendering
        value = runCatching { session.thumbnail(page, 260) }.getOrNull()
    }
    var menu by remember { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(maxOf(page.width / page.height, 1f / EditorSession.THUMB_MAX_RATIO))
                .clip(RoundedCornerShape(6.dp))
                .background(Color(page.paperColor))
                .border(if (current) 3.dp else 1.dp, if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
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

private val TEXT_SIZES = floatArrayOf(14f, 18f, 22f, 28f, 36f, 48f, 64f, 80f, 96f, 128f, 160f)

/** Floating bar shown while a text box is being typed in on the page. */
@Composable
fun TextFormatBar(
    state: com.anik.notetaker.ink.NoteCanvasView.TextEditState,
    onSize: (Float) -> Unit, onBold: (Boolean) -> Unit, onColor: (Int) -> Unit,
    onDelete: () -> Unit, onDone: () -> Unit, onFont: (Int) -> Unit = {},
) {
    Surface(shape = RoundedCornerShape(18.dp), tonalElevation = 4.dp, shadowElevation = 4.dp) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // Hand-drawn (Excalidraw) font ⇄ clean font
            Row(Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp)) {
                listOf(com.anik.notetaker.ink.Fonts.HAND to "Hand", com.anik.notetaker.ink.Fonts.SANS to "Clean").forEach { (f, label) ->
                    val on = state.font == f
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) MaterialTheme.colorScheme.surface else Color.Transparent)
                            .clickable { onFont(f) }.padding(horizontal = 10.dp, vertical = 5.dp),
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
                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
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

    Surface(Modifier.padding(12.dp).width(400.dp).fillMaxHeight(), shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface, shadowElevation = 14.dp) {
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
