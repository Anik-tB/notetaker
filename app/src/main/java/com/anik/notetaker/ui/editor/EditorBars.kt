package com.anik.notetaker.ui.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.HighlightAlt
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import com.anik.notetaker.audio.AudioState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anik.notetaker.PenPreset
import com.anik.notetaker.ink.DEFAULT_PALETTE
import com.anik.notetaker.ink.EraserMode
import com.anik.notetaker.ink.HIGHLIGHTER_PALETTE
import com.anik.notetaker.ink.PenKind
import com.anik.notetaker.ink.Tool
import com.anik.notetaker.ink.ToolState
import com.anik.notetaker.ui.ColorDot

private data class ToolDef(val tool: Tool, val icon: ImageVector, val label: String)

private val toolDefs: List<ToolDef>
    get() = listOf(
        ToolDef(Tool.PEN, Icons.Default.Edit, "Pen"),
        ToolDef(Tool.HIGHLIGHTER, Icons.Default.Highlight, "Highlighter"),
        ToolDef(Tool.ERASER, EraserIcon, "Eraser"),
        ToolDef(Tool.LASSO, Icons.Default.HighlightAlt, "Select"),
        ToolDef(Tool.SHAPE, Icons.Default.Category, "Shapes"),
        ToolDef(Tool.TEXT, Icons.Default.TextFields, "Text"),
    )

/**
 * One clean top bar. Tap a tool to pick it; tap it again for its options (pen type, colour,
 * size…). Pen presets switch pen + colour + size in one tap (long-press saves the current pen).
 */
@Composable
fun EditorTopBar(
    title: String,
    pageLabel: String,
    tools: ToolState,
    presets: List<PenPreset>,
    customColors: List<Int>,
    canUndo: Boolean,
    canRedo: Boolean,
    canPaste: Boolean,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onTools: (ToolState) -> Unit,
    onPenKind: (PenKind) -> Unit,
    onCustomColor: () -> Unit,
    onPreset: (Int) -> Unit,
    onSavePreset: (Int) -> Unit,
    onPaste: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onImage: () -> Unit,
    onToggleRuler: () -> Unit,
    audioState: AudioState,
    onToggleAudioRecord: () -> Unit,
    onPages: () -> Unit,
    onSearch: () -> Unit,
    onAi: () -> Unit,
    more: @Composable () -> Unit,
) {
    // HyperOS style: no bar background; floating white capsules over the desk.
    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        val scrollState = rememberScrollState()
        Row(
            Modifier.fillMaxWidth().height(64.dp).horizontalScroll(scrollState).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Capsule {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.width(160.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onRename).padding(horizontal = 6.dp, vertical = 2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pageLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))

            Capsule {
                Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    toolDefs.forEach { d -> ToolButton(d, tools, customColors, canPaste, onTools, onPenKind, onCustomColor, onPaste) }
                    IconButton(onClick = onToggleRuler) {
                        Icon(
                            Icons.Default.Straighten,
                            "Straightedge ruler",
                            tint = if (tools.rulerEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onImage) { Icon(Icons.Default.Image, "Insert image", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    VerticalDivider(Modifier.height(24.dp).padding(horizontal = 6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 6.dp)) {
                        presets.forEachIndexed { i, p ->
                            PresetDot(p, active = p.matches(tools), onClick = { onPreset(i) }, onLongClick = { onSavePreset(i) })
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))

            Capsule {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onUndo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                    IconButton(onClick = onRedo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                }
            }
            Spacer(Modifier.width(8.dp))
            Capsule {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleAudioRecord) {
                        Icon(
                            if (audioState.isRecording) Icons.Default.MicOff else Icons.Default.Mic,
                            "Record audio",
                            tint = if (audioState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onPages) { Icon(Icons.Default.ViewAgenda, "Pages") }
                    IconButton(onClick = onSearch) { Icon(Icons.Default.Search, "Search in notebook") }
                    IconButton(onClick = onAi) { Icon(Icons.Default.AutoAwesome, "AI assistant", tint = MaterialTheme.colorScheme.primary) }
                    more()
                }
            }
        }
    }
}

@Composable
fun AudioPlaybackBar(
    audioState: AudioState,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onStopRecord: () -> Unit,
    onClose: () -> Unit,
) {
    if (!audioState.isRecording && !audioState.isPlaying && audioState.activeSession == null) return

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 6.dp,
            modifier = Modifier.height(48.dp)
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (audioState.isRecording) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(MaterialTheme.colorScheme.error, CircleShape)
                    )
                    Text(
                        "Recording: ${formatAudioTime(audioState.recordDurationMs)}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onStopRecord,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.Stop, "Stop", Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    IconButton(onClick = onTogglePlay, modifier = Modifier.size(36.dp)) {
                        Icon(
                            if (audioState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            "Play/Pause",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        formatAudioTime(audioState.playPositionMs),
                        style = MaterialTheme.typography.labelMedium
                    )
                    val maxDur = maxOf(1f, audioState.playDurationMs.toFloat())
                    Slider(
                        value = audioState.playPositionMs.toFloat().coerceIn(0f, maxDur),
                        onValueChange = { onSeek(it.toLong()) },
                        valueRange = 0f..maxDur,
                        modifier = Modifier.width(180.dp)
                    )
                    Text(
                        formatAudioTime(audioState.playDurationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, "Close audio bar", Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

fun formatAudioTime(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    val m = sec / 60
    val s = sec % 60
    return "%02d:%02d".format(m, s)
}

/** White floating pill used for every toolbar group. */
@Composable
fun Capsule(content: @Composable () -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 3.dp, tonalElevation = 0.dp) { content() }
}

@Composable
private fun ToolButton(
    d: ToolDef,
    tools: ToolState,
    customColors: List<Int>,
    canPaste: Boolean,
    onTools: (ToolState) -> Unit,
    onPenKind: (PenKind) -> Unit,
    onCustomColor: () -> Unit,
    onPaste: () -> Unit,
) {
    val active = tools.tool == d.tool
    var open by remember { mutableStateOf(false) }
    val accent = when (d.tool) {
        Tool.PEN, Tool.SHAPE -> tools.penColor
        Tool.HIGHLIGHTER -> tools.highlighterColor
        else -> null
    }
    Box {
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.13f) else Color.Transparent)
                .clickable { if (active) open = true else onTools(tools.copy(tool = d.tool)) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(d.icon, d.label, tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (active && accent != null) {
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(width = 16.dp, height = 3.dp).clip(CircleShape).background(Color(accent)))
            }
        }
        DropdownMenu(open, { open = false }, shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.width(340.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolOptions(d.tool, tools, customColors, canPaste, onTools, onPenKind, { open = false; onCustomColor() }, { open = false; onPaste() })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolOptions(
    tool: Tool,
    tools: ToolState,
    customColors: List<Int>,
    canPaste: Boolean,
    onTools: (ToolState) -> Unit,
    onPenKind: (PenKind) -> Unit,
    onCustomColor: () -> Unit,
    onPaste: () -> Unit,
) {
    when (tool) {
        Tool.PEN, Tool.SHAPE -> {
            Label("Pen")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PenKind.entries.filter { !it.isHighlighter }.forEach { k ->
                    FilterChip(k == tools.penKind, { onPenKind(k) }, label = { Text(k.label) })
                }
            }
            Label("Colour")
            Palette(DEFAULT_PALETTE + customColors, tools.penColor, onCustomColor) { onTools(tools.copy(penColor = it)) }
            SizeSlider(tools.penKind, tools.penSize, tools.penColor) { onTools(tools.copy(penSize = it)) }
            if (tool == Tool.SHAPE) {
                Hint("Draw roughly: it becomes a clean line, arrow, circle, rectangle or triangle.")
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(tools.holdToShape, { onTools(tools.copy(holdToShape = it)) })
                    Text("Hold at the end of a stroke to make a shape", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Tool.HIGHLIGHTER -> {
            Label("Colour")
            Palette(HIGHLIGHTER_PALETTE + customColors, tools.highlighterColor, onCustomColor) { onTools(tools.copy(highlighterColor = it)) }
            SizeSlider(PenKind.HIGHLIGHTER, tools.highlighterSize, tools.highlighterColor) { onTools(tools.copy(highlighterSize = it)) }
        }
        Tool.ERASER -> {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                EraserMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(tools.eraserMode == m, { onTools(tools.copy(eraserMode = m)) },
                        SegmentedButtonDefaults.itemShape(i, EraserMode.entries.size)) { Text(m.label) }
                }
            }
            Label("Size  ${tools.eraserSize.toInt()}")
            Slider(tools.eraserSize, { onTools(tools.copy(eraserSize = it)) }, valueRange = 8f..90f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(tools.eraseHighlighterOnly, { onTools(tools.copy(eraseHighlighterOnly = it)) })
                Text("Erase highlighter only")
            }
        }
        Tool.LASSO -> {
            Hint("Tap an object to select it, or drag it to move it. Drag on empty paper to box-select several. Drag the corner dot to resize.")
            if (canPaste) TextButton(onClick = onPaste) { Icon(Icons.Default.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text("Paste") }
        }
        Tool.TEXT -> Hint("Tap the page and type right there. Tap existing text to edit it. Tap anywhere else when you\u0027re done.")
        else -> Unit
    }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Palette(colors: List<Int>, selected: Int, onCustom: () -> Unit, onPick: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.distinct().forEach { c -> ColorDot(c, c == selected, 30.dp) { onPick(c) } }
        Box(
            Modifier.size(30.dp).clip(CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape).clickable(onClick = onCustom),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Default.Palette, "Custom colour", Modifier.size(18.dp)) }
    }
}

@Composable
private fun SizeSlider(kind: PenKind, size: Float, color: Int, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label("Size")
        Spacer(Modifier.weight(1f))
        Box(Modifier.width(60.dp).height(28.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(52.dp).height((size / 2.2f).coerceIn(1f, 26f).dp).clip(CircleShape).background(Color(kind.paintColor(color))))
        }
        Text(String.format("%.1f", size), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(36.dp))
    }
    Slider(size, onChange, valueRange = kind.minSize..kind.maxSize)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetDot(p: PenPreset, active: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val kind = PenKind.of(p.kind)
    Box(
        Modifier.size(34.dp).clip(CircleShape)
            .border(if (active) 2.5.dp else 1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        val d = (6f + (p.size - kind.minSize) / (kind.maxSize - kind.minSize) * 16f).coerceIn(6f, 24f).dp
        Box(Modifier.size(d).clip(if (kind.isHighlighter) RoundedCornerShape(3.dp) else CircleShape).background(Color(kind.paintColor(p.color))))
    }
}

/** Floating actions for the lasso selection. */
@Composable
fun SelectionBar(
    inkCount: Int,
    onDelete: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onDuplicate: () -> Unit,
    onColor: (Int) -> Unit,
    onToText: () -> Unit,
    onClose: () -> Unit,
) {
    var colors by remember { mutableStateOf(false) }
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete") }
            IconButton(onClick = onCut) { Icon(Icons.Default.ContentCut, "Cut") }
            IconButton(onClick = onCopy) { Icon(Icons.Default.ContentCopy, "Copy") }
            IconButton(onClick = onDuplicate) { Icon(Icons.Default.FilterNone, "Duplicate") }
            Box {
                IconButton(onClick = { colors = true }) { Icon(Icons.Default.Palette, "Colour") }
                DropdownMenu(colors, { colors = false }) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DEFAULT_PALETTE.forEach { c -> ColorDot(c, false, 26.dp) { colors = false; onColor(c) } }
                    }
                }
            }
            if (inkCount > 0) {
                TextButton(onClick = onToText) { Icon(Icons.Default.Title, null); Spacer(Modifier.width(4.dp)); Text("To text") }
            }
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Deselect") }
        }
    }
}

@Composable
fun MoreMenuItem(text: String, icon: ImageVector? = null, danger: Boolean = false, onClick: () -> Unit) {
    val c = if (danger) androidx.compose.material3.MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified
    DropdownMenuItem(text = { Text(text, color = c) }, leadingIcon = icon?.let { { Icon(it, null, tint = if (danger) c else androidx.compose.material3.LocalContentColor.current) } }, onClick = onClick)
}

/** Small grey heading that groups menu items (Page, Insert, Share & export…). */
@Composable
fun MenuSection(text: String) {
    Text(
        text.uppercase(), style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = androidx.compose.ui.Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp, end = 16.dp),
    )
}

@Composable
fun AddIcon() = Icon(Icons.Default.Add, null)

@Composable
fun MoreIcon() = Icon(Icons.Default.MoreVert, "More")

/** Eraser glyph (Material "ink_eraser" shape), since the icon pack doesn't include one. */
val EraserIcon: ImageVector by lazy {
    ImageVector.Builder("Eraser", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M15.14,3c-0.51,0 -1.02,0.2 -1.41,0.59L2.59,14.73c-0.78,0.78 -0.78,2.05 0,2.83L5.03,20h7.66" +
                "l8.72,-8.73c0.79,-0.77 0.79,-2.04 0,-2.83l-4.85,-4.85C16.17,3.2 15.65,3 15.14,3z" +
                "M6.25,18L4,15.75l3.47,-3.47l4.25,4.25L10.25,18H6.25z M17,18h4v2h-6z"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}
