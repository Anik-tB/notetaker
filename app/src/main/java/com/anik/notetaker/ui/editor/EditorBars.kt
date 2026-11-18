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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.anik.notetaker.data.PaperColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.HighlightAlt
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import com.anik.notetaker.audio.AudioState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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

@Composable
private fun WhiteboardToolCluster(
    tools: ToolState,
    toolBtnSize: Dp,
    toolIconSize: Dp,
    onTools: (ToolState) -> Unit,
    onImage: () -> Unit,
    onToggleRuler: () -> Unit,
) {
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        // Group 1: Navigation & Selection
        ExcalToolButton(
            icon = HandIcon,
            label = "Pan / Hand (H)",
            active = tools.tool == Tool.HAND,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = Tool.HAND)) }
        )
        ExcalToolButton(
            icon = Icons.Default.HighlightAlt,
            label = "Select / Lasso (V)",
            active = tools.tool == Tool.LASSO,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = Tool.LASSO)) }
        )

        VerticalDivider(Modifier.height(20.dp).padding(horizontal = 2.dp))

        // Group 2: Inking (Pen, Highlighter, Eraser)
        ExcalToolButton(
            icon = Icons.Default.Edit,
            label = "Draw / Pen (P)",
            active = tools.tool == Tool.PEN,
            accentColor = tools.penColor,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = Tool.PEN)) }
        )
        ExcalToolButton(
            icon = Icons.Default.Highlight,
            label = "Highlighter (H)",
            active = tools.tool == Tool.HIGHLIGHTER,
            accentColor = tools.highlighterColor,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = Tool.HIGHLIGHTER)) }
        )
        ExcalToolButton(
            icon = EraserIcon,
            label = "Eraser (E)",
            active = tools.tool == Tool.ERASER,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = Tool.ERASER)) }
        )

        VerticalDivider(Modifier.height(20.dp).padding(horizontal = 2.dp))

        // Group 3: Unified Shape tool with quick-pick flyout
        var shapeMenuOpen by remember { mutableStateOf(false) }
        val currentShapeIcon = when (tools.shapeKind) {
            ShapeKind.RECT -> RectIcon
            ShapeKind.DIAMOND -> DiamondIcon
            ShapeKind.ELLIPSE -> EllipseIcon
            ShapeKind.ARROW -> ArrowIcon
            ShapeKind.LINE -> LineIcon
            ShapeKind.AUTO -> RectIcon
        }
        val currentShapeLabel = when (tools.shapeKind) {
            ShapeKind.RECT -> "Rectangle (R / 2)"
            ShapeKind.DIAMOND -> "Diamond (D / 3)"
            ShapeKind.ELLIPSE -> "Ellipse (O / 4)"
            ShapeKind.ARROW -> "Arrow (A / 5)"
            ShapeKind.LINE -> "Line (L / 6)"
            ShapeKind.AUTO -> "Shape"
        }

        Box {
            ExcalToolButton(
                icon = currentShapeIcon,
                label = currentShapeLabel,
                active = tools.tool == Tool.SHAPE,
                accentColor = tools.penColor,
                size = toolBtnSize,
                iconSize = toolIconSize,
                onClick = {
                    if (tools.tool == Tool.SHAPE) {
                        shapeMenuOpen = !shapeMenuOpen
                    } else {
                        onTools(tools.copy(tool = Tool.SHAPE))
                    }
                }
            )
            DropdownMenu(
                expanded = shapeMenuOpen,
                onDismissRequest = { shapeMenuOpen = false }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(
                        Triple(ShapeKind.RECT, RectIcon, "Rectangle (R)"),
                        Triple(ShapeKind.DIAMOND, DiamondIcon, "Diamond (D)"),
                        Triple(ShapeKind.ELLIPSE, EllipseIcon, "Ellipse (O)"),
                        Triple(ShapeKind.ARROW, ArrowIcon, "Arrow (A)"),
                        Triple(ShapeKind.LINE, LineIcon, "Line (L)")
                    ).forEach { (kind, icon, label) ->
                        val isCurrent = tools.tool == Tool.SHAPE && tools.shapeKind == kind
                        ExcalToolButton(
                            icon = icon,
                            label = label,
                            active = isCurrent,
                            size = toolBtnSize,
                            iconSize = toolIconSize,
                            onClick = {
                                onTools(tools.copy(tool = Tool.SHAPE, shapeKind = kind))
                                shapeMenuOpen = false
                            }
                        )
                    }
                }
            }
        }

        VerticalDivider(Modifier.height(20.dp).padding(horizontal = 2.dp))

        // Group 4: Content (Text, Image)
        ExcalToolButton(
            icon = Icons.Default.TextFields,
            label = "Text (T)",
            active = tools.tool == Tool.TEXT,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = Tool.TEXT)) }
        )
        ExcalToolButton(
            icon = Icons.Default.Image,
            label = "Insert image",
            active = false,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = onImage
        )

        VerticalDivider(Modifier.height(20.dp).padding(horizontal = 2.dp))

        // Group 5: Utilities (Ruler, Laser pointer)
        ExcalToolButton(
            icon = Icons.Default.Straighten,
            label = "Ruler",
            active = tools.rulerEnabled,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = onToggleRuler
        )
        ExcalToolButton(
            icon = Icons.Default.FlashOn,
            label = "Laser pointer",
            active = tools.tool == Tool.LASER,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(tool = if (tools.tool == Tool.LASER) Tool.PEN else Tool.LASER)) }
        )

        VerticalDivider(Modifier.height(20.dp).padding(horizontal = 2.dp))

        // Group 6: Tool Lock toggle
        ExcalToolButton(
            icon = if (tools.toolLock) Icons.Default.Lock else Icons.Default.LockOpen,
            label = if (tools.toolLock) "Keep tool selected (Locked)" else "Tool lock (Click to lock)",
            active = tools.toolLock,
            size = toolBtnSize,
            iconSize = toolIconSize,
            onClick = { onTools(tools.copy(toolLock = !tools.toolLock)) }
        )
    }
}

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
    propsOpen: Boolean = false,
    collabContent: (@Composable () -> Unit)? = null,
    onBack: () -> Unit,
    onMenu: () -> Unit,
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
    onToggleProps: () -> Unit,
) {
    val config = LocalConfiguration.current
    val isPortrait = config.orientation == Configuration.ORIENTATION_PORTRAIT

    if (isPortrait) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Row 1: Document info (Left) and Utility actions (Right)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left Group: Back to notebooks, Title with page count, & Document Menu
                Capsule {
                    Row(
                        Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to notebooks", modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
                        }
                        VerticalDivider(Modifier.height(18.dp).padding(horizontal = 2.dp))
                        Column(
                            Modifier
                                .widthIn(min = 60.dp, max = 200.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRename)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(title.ifBlank { "Notes" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (pageLabel.isNotBlank()) {
                                Text(pageLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        VerticalDivider(Modifier.height(18.dp).padding(horizontal = 2.dp))
                        IconButton(onClick = onMenu, modifier = Modifier.size(36.dp)) {
                            Icon(MenuIcon, "Notebook menu", modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }

                // Right Group: Collaboration, Pages overview, Search, Audio record, AI Assistant, Properties
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    collabContent?.invoke()
                    Capsule {
                        Row(
                            Modifier.padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                        IconButton(onClick = onPages, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.GridView, "Pages overview", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onSearch, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Search, "Find on canvas", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onToggleAudioRecord, modifier = Modifier.size(36.dp)) {
                            Icon(
                                if (audioState.isRecording) Icons.Default.MicOff else Icons.Default.Mic,
                                "Record audio note",
                                tint = if (audioState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = onAi, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.AutoAwesome, "AI assistant", tint = Color(0xFF6965DB), modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onToggleProps, modifier = Modifier.size(36.dp)) {
                            Icon(
                                TuneIcon,
                                "Tool properties",
                                tint = if (propsOpen) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Row 2: Center Whiteboard Toolset Capsule (full width scrollable & centered)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Capsule {
                    WhiteboardToolCluster(
                        tools = tools,
                        toolBtnSize = 34.dp,
                        toolIconSize = 18.dp,
                        onTools = onTools,
                        onImage = onImage,
                        onToggleRuler = onToggleRuler
                    )
                }
            }
        }
    } else {
        // Landscape Mode: 3 elegant floating capsules in a single row
        Box(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left Group: Back to notebooks, Title with page count, & Document Menu
                Capsule {
                    Row(
                        Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to notebooks", modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
                        }
                        VerticalDivider(Modifier.height(18.dp).padding(horizontal = 2.dp))
                        Column(
                            Modifier
                                .widthIn(min = 40.dp, max = 180.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRename)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(title.ifBlank { "Notes" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (pageLabel.isNotBlank()) {
                                Text(pageLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        VerticalDivider(Modifier.height(18.dp).padding(horizontal = 2.dp))
                        IconButton(onClick = onMenu, modifier = Modifier.size(38.dp)) {
                            Icon(MenuIcon, "Notebook menu", modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }

                // Center Group: Clean, logically grouped whiteboard toolset
                Box(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                    Capsule {
                        WhiteboardToolCluster(
                            tools = tools,
                            toolBtnSize = 38.dp,
                            toolIconSize = 20.dp,
                            onTools = onTools,
                            onImage = onImage,
                            onToggleRuler = onToggleRuler
                        )
                    }
                }

                // Right Group: Collaboration, Pages overview, Search, Audio record, AI Assistant, Properties
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    collabContent?.invoke()
                    Capsule {
                        Row(
                            Modifier.padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                        IconButton(onClick = onPages, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Default.GridView, "Pages overview", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onSearch, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Default.Search, "Find on canvas", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onToggleAudioRecord, modifier = Modifier.size(38.dp)) {
                            Icon(
                                if (audioState.isRecording) Icons.Default.MicOff else Icons.Default.Mic,
                                "Record audio note",
                                tint = if (audioState.isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = onAi, modifier = Modifier.size(38.dp)) {
                            Icon(Icons.Default.AutoAwesome, "AI assistant", tint = Color(0xFF6965DB), modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onToggleProps, modifier = Modifier.size(38.dp)) {
                            Icon(
                                TuneIcon,
                                "Tool properties",
                                tint = if (propsOpen) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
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
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 4.dp,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) { content() }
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
        Tool.SHAPE -> {
            Label("Shape")
            Row(
                modifier = Modifier.padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    Triple(ShapeKind.RECT, RectIcon, "Rectangle"),
                    Triple(ShapeKind.DIAMOND, DiamondIcon, "Diamond"),
                    Triple(ShapeKind.ELLIPSE, EllipseIcon, "Ellipse"),
                    Triple(ShapeKind.ARROW, ArrowIcon, "Arrow"),
                    Triple(ShapeKind.LINE, LineIcon, "Line")
                ).forEach { (kind, icon, label) ->
                    val isSel = tools.shapeKind == kind
                    IconButton(
                        onClick = { onTools(tools.copy(shapeKind = kind)) },
                        modifier = Modifier
                            .size(38.dp)
                            .background(
                                if (isSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent,
                                RoundedCornerShape(8.dp)
                            )
                            .border(
                                if (isSel) 2.dp else 1.dp,
                                if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(8.dp)
                            )
                    ) {
                        Icon(
                            icon,
                            label,
                            tint = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
            Label("Stroke style")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PenKind.entries.filter { !it.isHighlighter }.forEach { k ->
                    FilterChip(k == tools.penKind, { onPenKind(k) }, label = { Text(k.label) })
                }
            }
            Label("Stroke color")
            Palette(DEFAULT_PALETTE + customColors, tools.penColor, onCustomColor) { onTools(tools.copy(penColor = it)) }
            SizeSlider(tools.penKind, tools.penSize, tools.penColor) { onTools(tools.copy(penSize = it)) }
        }
        Tool.PEN -> {
            Label("Pen")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PenKind.entries.filter { !it.isHighlighter }.forEach { k ->
                    FilterChip(k == tools.penKind, { onPenKind(k) }, label = { Text(k.label) })
                }
            }
            Label("Colour")
            Palette(DEFAULT_PALETTE + customColors, tools.penColor, onCustomColor) { onTools(tools.copy(penColor = it)) }
            SizeSlider(tools.penKind, tools.penSize, tools.penColor) { onTools(tools.copy(penSize = it)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(tools.holdToShape, { onTools(tools.copy(holdToShape = it)) })
                Text("Hold at the end of a stroke to make a shape", style = MaterialTheme.typography.bodySmall)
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
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Delete, "Delete", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
            }
            IconButton(onClick = onDuplicate, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.FilterNone, "Duplicate", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.ContentCopy, "Copy", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onCut, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.ContentCut, "Cut", modifier = Modifier.size(18.dp))
            }
            Box {
                IconButton(onClick = { colors = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Palette, "Color", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(colors, { colors = false }) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DEFAULT_PALETTE.forEach { c -> ColorDot(c, false, 26.dp) { colors = false; onColor(c) } }
                    }
                }
            }
            if (inkCount > 0) {
                TextButton(
                    onClick = onToText,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.Title, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("To text", style = MaterialTheme.typography.labelMedium)
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Close, "Deselect", modifier = Modifier.size(18.dp))
            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExcalidrawPropertiesPanel(
    tools: ToolState,
    currentPaperColor: Int,
    customColors: List<Int>,
    onTools: (ToolState) -> Unit,
    onPenKind: (PenKind) -> Unit,
    onPaperColor: (Int) -> Unit,
    onCustomColor: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val config = LocalConfiguration.current
    val isPortrait = config.orientation == Configuration.ORIENTATION_PORTRAIT
    var collapsed by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.widthIn(max = if (collapsed) 44.dp else if (isPortrait) 220.dp else 236.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        shadowElevation = 6.dp
    ) {
        if (collapsed) {
            Column(
                Modifier.padding(vertical = 8.dp, horizontal = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 1. Current stroke color swatch
                val activeStroke = if (tools.tool == Tool.HIGHLIGHTER) tools.highlighterColor else tools.penColor
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(activeStroke))
                        .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                        .clickable { collapsed = false }
                )
                // 2. Current background / paper color swatch
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(currentPaperColor))
                        .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                        .clickable { collapsed = false }
                )
                // 3. Stroke width bar
                val curSize = if (tools.tool == Tool.HIGHLIGHTER) tools.highlighterSize / 6f else (tools.penSize / 1.5f)
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { collapsed = false },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .width(18.dp)
                            .height(curSize.coerceIn(2f, 7f).dp)
                            .clip(CircleShape)
                            .background(Color(0xFF6965DB))
                    )
                }
                // 4. Expand button
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFFECECFC))
                        .clickable { collapsed = false },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(ChevronRightIcon, "Expand properties", modifier = Modifier.size(16.dp), tint = Color(0xFF6965DB))
                }
                // 5. Close button
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, "Close properties", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            Column(
                Modifier
                    .width(if (isPortrait) 220.dp else 236.dp)
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { collapsed = true }, modifier = Modifier.size(24.dp)) {
                            Icon(ChevronLeftIcon, "Collapse", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = onClose, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, "Close", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (tools.tool == Tool.ERASER) {
                    // Eraser mode
                    Text("Eraser mode", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        EraserMode.entries.forEach { m ->
                            val active = tools.eraserMode == m
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable { onTools(tools.copy(eraserMode = m)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    m.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal
                                )
                            }
                        }
                    }

                    // Eraser size
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Eraser size", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${tools.eraserSize.toInt()} dp", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sizes = listOf(14f to 5.dp, 28f to 9.dp, 48f to 15.dp)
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
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = tools.eraseHighlighterOnly,
                            onCheckedChange = { onTools(tools.copy(eraseHighlighterOnly = it)) },
                            modifier = Modifier.size(20.dp).padding(end = 4.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Highlighter only", style = MaterialTheme.typography.bodySmall)
                    }
                } else if (tools.tool == Tool.HIGHLIGHTER) {
                    // Highlighter color
                    Text("Highlighter color", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HIGHLIGHTER_PALETTE.forEach { c ->
                            val isSel = c == tools.highlighterColor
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
                                    .clickable { onTools(tools.copy(highlighterColor = c)) }
                            )
                        }
                    }

                    // Highlighter size
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Highlighter size", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${tools.highlighterSize.toInt()} px", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sizes = listOf(16f to 3.dp, 28f to 5.dp, 48f to 8.dp)
                        sizes.forEach { (sz, barH) ->
                            val active = kotlin.math.abs(tools.highlighterSize - sz) < 5f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable { onTools(tools.copy(highlighterSize = sz)) },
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
                    Slider(
                        value = tools.highlighterSize,
                        onValueChange = { onTools(tools.copy(highlighterSize = it)) },
                        valueRange = 8f..80f,
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    )
                } else {
                    // Pen / Shape / Draw
                    if (tools.tool == Tool.SHAPE) {
                        Text("Shape type", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            listOf(
                                Triple(ShapeKind.RECT, RectIcon, "Rectangle"),
                                Triple(ShapeKind.DIAMOND, DiamondIcon, "Diamond"),
                                Triple(ShapeKind.ELLIPSE, EllipseIcon, "Ellipse"),
                                Triple(ShapeKind.ARROW, ArrowIcon, "Arrow"),
                                Triple(ShapeKind.LINE, LineIcon, "Line")
                            ).forEach { (kind, icon, label) ->
                                val active = tools.shapeKind == kind
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .height(30.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                        .clickable { onTools(tools.copy(shapeKind = kind)) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        icon,
                                        label,
                                        tint = if (active) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Stroke color section
                    Text("Stroke color", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    @OptIn(ExperimentalMaterial3Api::class)
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val colors = (EXCAL_STROKE_COLORS + customColors.takeLast(2)).distinct()
                            colors.forEach { c ->
                                val isSel = c == tools.penColor
                                Box(
                                    Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(Color(c))
                                        .border(
                                            width = if (isSel) 2.5.dp else 1.dp,
                                            color = if (isSel) Color(0xFF6965DB) else MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(7.dp)
                                        )
                                        .clickable { onTools(tools.copy(penColor = c)) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSel) {
                                        val dark = (0.299 * Color(c).red + 0.587 * Color(c).green + 0.114 * Color(c).blue) < 0.5
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = if (dark) Color.White else Color.Black,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            Box(
                                Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(7.dp))
                                    .clickable(onClick = onCustomColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Palette, "Custom color", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    // Background / Paper color section (WORKING ONCLICK!)
                    Text("Canvas background", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    @OptIn(ExperimentalMaterial3Api::class)
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PaperColors.all.forEach { c ->
                                val isSel = c == currentPaperColor
                                Box(
                                    Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(Color(c))
                                        .border(
                                            width = if (isSel) 2.5.dp else 1.dp,
                                            color = if (isSel) Color(0xFF6965DB) else MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(7.dp)
                                        )
                                        .clickable { onPaperColor(c) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSel) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = if (PaperColors.isDark(c)) Color.White else Color.Black,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Stroke width section
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Stroke width", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(String.format("%.1f px", tools.penSize), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val widths = listOf(2f to 2.dp, 4.5f to 3.5.dp, 8f to 6.dp)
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
                    Slider(
                        value = tools.penSize,
                        onValueChange = { onTools(tools.copy(penSize = it)) },
                        valueRange = 1f..30f,
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    )

                    // Pen style / pressure
                    Text("Pen style", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        listOf(
                            PenKind.FOUNTAIN to "Fountain",
                            PenKind.BALLPOINT to "Ballpoint",
                            PenKind.PENCIL to "Pencil",
                            PenKind.MARKER to "Marker"
                        ).forEach { (k, label) ->
                            val active = tools.penKind == k
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable { onPenKind(k) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) Color(0xFF6965DB) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal
                                )
                            }
                        }
                    }

                    if (tools.tool == Tool.PEN) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = tools.holdToShape,
                                onCheckedChange = { onTools(tools.copy(holdToShape = it)) },
                                modifier = Modifier.size(20.dp).padding(end = 4.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Hold stroke to make shape", style = MaterialTheme.typography.bodySmall)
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

val TuneIcon: ImageVector by lazy {
    ImageVector.Builder("Tune", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M3,17v2h6v-2H3z M3,5v2h10V5H3z M13,21v-2h8v-2h-8v-2h-2v6H13z M7,9v2H3v2h4v2h2V9H7z M21,13v-2H11v2H21z M17,9h4V7h-4V5h-2v6H17z"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val HelpIcon: ImageVector by lazy {
    ImageVector.Builder("Help", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10s10,-4.48 10,-10S17.52,2 12,2z M13,19h-2v-2h2V19z M15.07,11.25l-0.9,0.92C13.45,12.9 13,13.5 13,15h-2v-0.5c0,-1.1 0.45,-2.1 1.17,-2.83l1.24,-1.26c0.37,-0.36 0.59,-0.86 0.59,-1.41c0,-1.1 -0.9,-2 -2,-2s-2,0.9 -2,2H7c0,-2.76 2.24,-5 5,-5s5,2.24 5,5c0,0.88 -0.36,1.68 -0.93,2.25z"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}
