package com.anik.notetaker.ui.editor

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.GridView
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anik.notetaker.PenPreset
import com.anik.notetaker.ink.DEFAULT_PALETTE
import com.anik.notetaker.ink.EraserMode
import com.anik.notetaker.ink.HIGHLIGHTER_PALETTE
import com.anik.notetaker.ink.ImageItem
import com.anik.notetaker.ink.InkItem
import com.anik.notetaker.ink.NoteCanvasView
import com.anik.notetaker.ink.PageItem
import com.anik.notetaker.ink.PenKind
import com.anik.notetaker.ink.ShapeKind
import com.anik.notetaker.ink.StickyItem
import com.anik.notetaker.ink.TextItem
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
 * One clean top bar styled after Excalidraw's centered pill layout.
 * Left capsule: Back + Title + Menu
 * Center capsule: Excalidraw toolset (Hand, Select, Rect, Pen, Highlighter, Text, Image, Eraser, Ruler)
 * Right capsule: Audio record, AI Assistant, More options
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
    val config = LocalConfiguration.current
    val isPortrait = config.orientation == Configuration.ORIENTATION_PORTRAIT
    val padHorizontal = if (isPortrait) 8.dp else 14.dp
    val toolBtnSize = if (isPortrait) 34.dp else 38.dp
    val toolIconSize = if (isPortrait) 18.dp else 20.dp

    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = padHorizontal, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Group: Back to notebooks & Menu pill (and title on wide landscape)
            Capsule {
                Row(
                    Modifier.padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(if (isPortrait) 36.dp else 40.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to notebooks", modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = onPages, modifier = Modifier.size(if (isPortrait) 36.dp else 40.dp)) {
                        Icon(MenuIcon, "Menu & pages", modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                    }
                    if (!isPortrait) {
                        Column(
                            Modifier
                                .widthIn(min = 36.dp, max = 150.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRename)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (pageLabel.isNotBlank()) {
                                Text(pageLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // Center Group: Excalidraw Toolset Capsule (horizontally scrollable in narrow viewports)
            Capsule {
                Row(
                    Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = if (isPortrait) 2.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 1.dp else 2.dp)
                ) {
                    ExcalToolButton(
                        icon = LockIcon,
                        label = "Lock tool",
                        active = tools.toolLock,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(toolLock = !tools.toolLock)) }
                    )
                    VerticalDivider(Modifier.height(18.dp).padding(horizontal = 1.dp))
                    ExcalToolButton(
                        icon = HandIcon,
                        label = "Pan",
                        active = tools.tool == Tool.HAND,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.HAND)) }
                    )
                    ExcalToolButton(
                        icon = Icons.Default.HighlightAlt,
                        label = "Select",
                        active = tools.tool == Tool.LASSO,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.LASSO)) }
                    )
                    // All shape types: Rectangle, Diamond, Ellipse, Arrow, Line
                    ExcalToolButton(
                        icon = RectIcon,
                        label = "Rectangle",
                        active = tools.tool == Tool.SHAPE && tools.shapeKind == ShapeKind.RECT,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.SHAPE, shapeKind = ShapeKind.RECT)) }
                    )
                    ExcalToolButton(
                        icon = DiamondIcon,
                        label = "Diamond",
                        active = tools.tool == Tool.SHAPE && tools.shapeKind == ShapeKind.DIAMOND,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.SHAPE, shapeKind = ShapeKind.DIAMOND)) }
                    )
                    ExcalToolButton(
                        icon = EllipseIcon,
                        label = "Ellipse",
                        active = tools.tool == Tool.SHAPE && tools.shapeKind == ShapeKind.ELLIPSE,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.SHAPE, shapeKind = ShapeKind.ELLIPSE)) }
                    )
                    ExcalToolButton(
                        icon = ArrowIcon,
                        label = "Arrow",
                        active = tools.tool == Tool.SHAPE && tools.shapeKind == ShapeKind.ARROW,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.SHAPE, shapeKind = ShapeKind.ARROW)) }
                    )
                    ExcalToolButton(
                        icon = LineIcon,
                        label = "Line",
                        active = tools.tool == Tool.SHAPE && tools.shapeKind == ShapeKind.LINE,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.SHAPE, shapeKind = ShapeKind.LINE)) }
                    )
                    ExcalToolButton(
                        icon = Icons.Default.Edit,
                        label = "Draw",
                        active = tools.tool == Tool.PEN,
                        accentColor = tools.penColor,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.PEN)) }
                    )
                    ExcalToolButton(
                        icon = Icons.Default.Highlight,
                        label = "Highlighter",
                        active = tools.tool == Tool.HIGHLIGHTER,
                        accentColor = tools.highlighterColor,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.HIGHLIGHTER)) }
                    )
                    ExcalToolButton(
                        icon = Icons.Default.TextFields,
                        label = "Text",
                        active = tools.tool == Tool.TEXT,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.TEXT)) }
                    )
                    ExcalToolButton(
                        icon = Icons.Default.Image,
                        label = "Image",
                        active = false,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = onImage
                    )
                    ExcalToolButton(
                        icon = EraserIcon,
                        label = "Eraser",
                        active = tools.tool == Tool.ERASER,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onTools(tools.copy(tool = Tool.ERASER)) }
                    )
                    ExcalToolButton(
                        icon = Icons.Default.Straighten,
                        label = "Ruler",
                        active = tools.rulerEnabled,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = onToggleRuler
                    )
                }
            }

            // Right Group: Audio record + AI Assistant + Collab/More
            Capsule {
                Row(
                    Modifier.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onToggleAudioRecord, modifier = Modifier.size(if (isPortrait) 34.dp else 38.dp)) {
                        Icon(
                            if (audioState.isRecording) Icons.Default.MicOff else Icons.Default.Mic,
                            "Record audio",
                            tint = if (audioState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onAi, modifier = Modifier.size(if (isPortrait) 34.dp else 38.dp)) {
                        Icon(Icons.Default.AutoAwesome, "AI assistant", tint = Color(0xFF6965DB), modifier = Modifier.size(18.dp))
                    }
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
    val isPortrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isPortrait) 8.dp else 16.dp, vertical = 4.dp),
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
                        modifier = Modifier.width(if (isPortrait) 100.dp else 180.dp)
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
            Modifier.size(40.dp).clip(CircleShape)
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

@Composable
fun ExcalToolButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    accentColor: Int? = null,
    size: Dp = 38.dp,
    iconSize: Dp = 20.dp,
    onClick: () -> Unit
) {
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    val activeBg = if (isDark) Color(0xFF363654) else Color(0xFFECECFC)
    val activeTint = if (isDark) Color(0xFFA5A1F2) else Color(0xFF6965DB)
    val inactiveTint = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) activeBg else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            label,
            tint = if (active) activeTint else inactiveTint,
            modifier = Modifier.size(iconSize)
        )
        if (active && accentColor != null) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 3.dp)
                    .size(width = 14.dp, height = 3.dp)
                    .clip(CircleShape)
                    .background(Color(accentColor))
            )
        }
    }
}

val EXCAL_STROKE_COLORS = listOf(
    0xFF1E1E1E.toInt(), 0xFFE03131.toInt(), 0xFF2F9E44.toInt(),
    0xFF1971C2.toInt(), 0xFFF08C00.toInt(), 0xFFCED4DA.toInt(),
)
val EXCAL_FILL_COLORS = listOf(
    0x00000000, 0xFFFFC9C9.toInt(), 0xFFB2F2BB.toInt(),
    0xFFA5D8FF.toInt(), 0xFFFFEC99.toInt(), 0xFFE9ECEF.toInt(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExcalidrawPropertiesPanel(
    tools: ToolState,
    customColors: List<Int>,
    onTools: (ToolState) -> Unit,
    onPenKind: (PenKind) -> Unit,
    onCustomColor: () -> Unit,
    modifier: Modifier = Modifier
) {
    val config = LocalConfiguration.current
    val isPortrait = config.orientation == Configuration.ORIENTATION_PORTRAIT
    var collapsed by remember(isPortrait) { mutableStateOf(isPortrait) }

    Surface(
        modifier = modifier.widthIn(max = if (collapsed) 48.dp else if (isPortrait) 206.dp else 220.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        shadowElevation = 6.dp
    ) {
        if (collapsed) {
            Column(
                Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 1. Current stroke color swatch (screenshot 4)
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(tools.penColor))
                        .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                        .clickable { collapsed = false }
                )
                // 2. Background fill swatch
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFFA5D8FF))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                        .clickable { collapsed = false }
                )
                // 3. Stroke width squiggle
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { collapsed = false },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .width(18.dp)
                            .height((tools.penSize / 1.5f).coerceIn(2f, 6f).dp)
                            .clip(CircleShape)
                            .background(Color(0xFF6965DB))
                    )
                }
                Spacer(Modifier.height(4.dp))
                // 4. Purple active toggle button to expand
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFFECECFC))
                        .clickable { collapsed = false },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(ChevronRightIcon, "Expand properties", modifier = Modifier.size(18.dp), tint = Color(0xFF6965DB))
                }
            }
        } else {
            Column(
                Modifier
                    .width(if (isPortrait) 206.dp else 220.dp)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "PROPERTIES",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(onClick = { collapsed = true }, modifier = Modifier.size(24.dp)) {
                        Icon(ChevronLeftIcon, "Collapse", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                if (tools.tool == Tool.ERASER) {
                    Text("Eraser size", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sizes = listOf(14f to 4.dp, 28f to 8.dp, 48f to 14.dp)
                        sizes.forEach { (sz, dotSize) ->
                            val active = kotlin.math.abs(tools.eraserSize - sz) < 6f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable { onTools(tools.copy(eraserSize = sz)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    Modifier
                                        .size(dotSize)
                                        .clip(CircleShape)
                                        .background(if (active) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                            }
                        }
                    }
                    Slider(
                        value = tools.eraserSize,
                        onValueChange = { onTools(tools.copy(eraserSize = it)) },
                        valueRange = 8f..90f,
                        modifier = Modifier.fillMaxWidth().height(28.dp)
                    )
                } else {
                    // Stroke section
                    Text("Stroke", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        EXCAL_STROKE_COLORS.forEach { c ->
                            val isSel = c == tools.penColor
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(c))
                                    .border(
                                        width = if (isSel) 2.5.dp else 1.dp,
                                        color = if (isSel) Color(0xFF6965DB) else MaterialTheme.colorScheme.outlineVariant,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable { onTools(tools.copy(penColor = c)) }
                            )
                        }
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                                .clickable(onClick = onCustomColor),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Palette, "Custom color", modifier = Modifier.size(15.dp))
                        }
                    }

                    // Background section
                    Text("Background", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        EXCAL_FILL_COLORS.forEach { c ->
                            val isTrans = c == 0
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isTrans) Color.Transparent else Color(c))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                            ) {
                                if (isTrans) {
                                    Text(
                                        "/",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.align(Alignment.Center)
                                    )
                                }
                            }
                        }
                    }

                    // Stroke width section
                    Text("Stroke width", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val widths = listOf(2f to 2.dp, 4f to 3.5.dp, 7f to 6.dp)
                        widths.forEach { (sz, barH) ->
                            val active = kotlin.math.abs(tools.penSize - sz) < 1.5f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable { onTools(tools.copy(penSize = sz)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    Modifier
                                        .width(20.dp)
                                        .height(barH)
                                        .clip(CircleShape)
                                        .background(if (active) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                            }
                        }
                    }

                    // Pressure section
                    Text("Pressure", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val isDynamic = tools.penKind == PenKind.FOUNTAIN
                        Box(
                            Modifier
                                .weight(1f)
                                .height(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (!isDynamic) MaterialTheme.colorScheme.surface else Color.Transparent)
                                .clickable { onPenKind(PenKind.BALLPOINT) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Uniform",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (!isDynamic) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .height(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isDynamic) MaterialTheme.colorScheme.surface else Color.Transparent)
                                .clickable { onPenKind(PenKind.FOUNTAIN) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Pressure",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isDynamic) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BottomHistoryZoomDock(
    zoomPercent: Int,
    minimapOpen: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    onZoomClick: () -> Unit,
    onToggleMinimap: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        shadowElevation = 4.dp
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onZoomClick)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    "$zoomPercent%",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            val isDark = androidx.compose.foundation.isSystemInDarkTheme()
            val minimapActiveBg = if (isDark) Color(0xFF363654) else Color(0xFFECECFC)
            val minimapActiveTint = if (isDark) Color(0xFFA5A1F2) else Color(0xFF6965DB)

            IconButton(
                onClick = onToggleMinimap,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (minimapOpen) minimapActiveBg else Color.Transparent)
            ) {
                Icon(
                    MinimapIcon,
                    "Toggle minimap",
                    modifier = Modifier.size(18.dp),
                    tint = if (minimapOpen) minimapActiveTint else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            VerticalDivider(Modifier.height(18.dp).padding(horizontal = 2.dp))
            IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(34.dp)) {
                Icon(Icons.AutoMirrored.Filled.Undo, "Undo", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(34.dp)) {
                Icon(Icons.AutoMirrored.Filled.Redo, "Redo", modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Floating Excalidraw-style Canvas Minimap preview card */
@Composable
fun CanvasMinimap(
    viewport: NoteCanvasView.ViewportInfo?,
    items: List<PageItem>,
    pageLabel: String,
    onNavigate: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.width(184.dp),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        shadowElevation = 6.dp
    ) {
        Column(Modifier.padding(6.dp)) {
            val mapW = 172.dp
            val mapH = 108.dp
            Box(
                Modifier
                    .size(mapW, mapH)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .pointerInput(viewport) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val vp = viewport ?: return@detectDragGestures
                                val fracX = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val fracY = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                onNavigate(fracX * vp.pageWidth, fracY * vp.pageHeight)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val vp = viewport ?: return@detectDragGestures
                                val fracX = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val fracY = (change.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                                onNavigate(fracX * vp.pageWidth, fracY * vp.pageHeight)
                            }
                        )
                    }
            ) {
                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                    val vp = viewport ?: return@Canvas
                    val scaleX = size.width / vp.pageWidth
                    val scaleY = size.height / vp.pageHeight

                    // Render mini items
                    for (item in items) {
                        val b = item.bounds
                        val x = b.left * scaleX
                        val y = b.top * scaleY
                        val w = (b.width() * scaleX).coerceAtLeast(1.5f)
                        val h = (b.height() * scaleY).coerceAtLeast(1.5f)
                        when (item) {
                            is InkItem -> {
                                drawRoundRect(
                                    color = Color(item.color).copy(alpha = 0.75f),
                                    topLeft = androidx.compose.ui.geometry.Offset(x, y),
                                    size = androidx.compose.ui.geometry.Size(w, h),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f, 2f)
                                )
                            }
                            is StickyItem -> {
                                drawRoundRect(
                                    color = Color(item.color),
                                    topLeft = androidx.compose.ui.geometry.Offset(x, y),
                                    size = androidx.compose.ui.geometry.Size(w, h),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f, 2f)
                                )
                            }
                            is TextItem -> {
                                drawRoundRect(
                                    color = Color(item.color).copy(alpha = 0.5f),
                                    topLeft = androidx.compose.ui.geometry.Offset(x, y),
                                    size = androidx.compose.ui.geometry.Size(w, h),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(1f, 1f)
                                )
                            }
                            is ImageItem -> {
                                drawRoundRect(
                                    color = Color.LightGray.copy(alpha = 0.8f),
                                    topLeft = androidx.compose.ui.geometry.Offset(x, y),
                                    size = androidx.compose.ui.geometry.Size(w, h),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f, 2f)
                                )
                            }
                            else -> {}
                        }
                    }

                    // Render active viewport rectangle
                    val vpLeft = (vp.viewLeft * scaleX).coerceIn(0f, size.width)
                    val vpTop = (vp.viewTop * scaleY).coerceIn(0f, size.height)
                    val vpW = ((vp.viewRight - vp.viewLeft) * scaleX).coerceIn(4f, size.width - vpLeft)
                    val vpH = ((vp.viewBottom - vp.viewTop) * scaleY).coerceIn(4f, size.height - vpTop)

                    drawRoundRect(
                        color = Color(0x336965DB),
                        topLeft = androidx.compose.ui.geometry.Offset(vpLeft, vpTop),
                        size = androidx.compose.ui.geometry.Size(vpW, vpH),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3f, 3f)
                    )
                    drawRoundRect(
                        color = Color(0xFF6965DB),
                        topLeft = androidx.compose.ui.geometry.Offset(vpLeft, vpTop),
                        size = androidx.compose.ui.geometry.Size(vpW, vpH),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3f, 3f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx())
                    )
                }
            }
            if (pageLabel.isNotBlank()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, start = 2.dp, end = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        pageLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

val MenuIcon: ImageVector by lazy {
    ImageVector.Builder("Menu", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M3,6h18v2H3V6z M3,11h18v2H3v-2z M3,16h18v2H3v-2z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ChevronLeftIcon: ImageVector by lazy {
    ImageVector.Builder("ChevronLeft", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M15.41,7.41L14,6l-6,6l6,6l1.41,-1.41L10.83,12z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ChevronRightIcon: ImageVector by lazy {
    ImageVector.Builder("ChevronRight", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M10,6L8.59,7.41L13.17,12l-4.58,4.59L10,18l6,-6z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val HandIcon: ImageVector by lazy {
    ImageVector.Builder("Hand", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M18,11V6c0,-1.1 -0.9,-2 -2,-2s-2,0.9 -2,2v4M14,10V4c0,-1.1 -0.9,-2 -2,-2s-2,0.9 -2,2v6M10,10.5V6c0,-1.1 -0.9,-2 -2,-2s-2,0.9 -2,2v8c0,5.52 4.48,10 10,10v-3c0,-1.1 -0.9,-2 -2,-2h-2"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val RectIcon: ImageVector by lazy {
    ImageVector.Builder("Rect", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M3,4h18c1.1,0 2,0.9 2,2v12c0,1.1 -0.9,2 -2,2H3c-1.1,0 -2,-0.9 -2,-2V6c0,-1.1 0.9,-2 2,-2z M5,6v12h14V6H5z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val DiamondIcon: ImageVector by lazy {
    ImageVector.Builder("Diamond", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12,2L22,12L12,22L2,12Z M12,4.83L4.83,12L12,19.17L19.17,12Z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val EllipseIcon: ImageVector by lazy {
    ImageVector.Builder("Ellipse", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12,2A10,10 0 1,0 12,22A10,10 0 1,0 12,2Z M12,4.2A7.8,7.8 0 1,1 12,19.8A7.8,7.8 0 1,1 12,4.2Z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ArrowIcon: ImageVector by lazy {
    ImageVector.Builder("Arrow", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M5,13h10.17l-4.58,4.59L12,19l7,-7l-7,-7l-1.41,1.41L15.17,11H5V13z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val LineIcon: ImageVector by lazy {
    ImageVector.Builder("Line", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M4.22,19.78l15.56,-15.56l1.41,1.41L5.64,21.2z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val LockIcon: ImageVector by lazy {
    ImageVector.Builder("Lock", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zM9,6c0,-1.66 1.34,-3 3,-3s3,1.34 3,3v2H9V6z M18,20H6V10h12V20z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val MinimapIcon: ImageVector by lazy {
    ImageVector.Builder("Minimap", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M3,4h18c1.1,0 2,0.9 2,2v12c0,1.1 -0.9,2 -2,2H3c-1.1,0 -2,-0.9 -2,-2V6c0,-1.1 0.9,-2 2,-2z M3,6v12h18V6H3z M5,8h6v7H5V8z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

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
