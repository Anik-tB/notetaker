package com.anik.notetaker.ui.editor

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import com.anik.notetaker.ui.Hyper
import com.anik.notetaker.ui.isAppDark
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.ink.strokes.StrokeInput
import com.anik.notetaker.data.PaperColors
import kotlin.math.max
import kotlin.math.min
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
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
import androidx.compose.material.icons.filled.Star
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
import com.anik.notetaker.ink.Fonts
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
import kotlin.math.roundToInt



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
 * Modern aesthetic full-width dual-tier tablet toolbar for digital notebook creation.
 * Row 1: System, document info, collab, audio recording, reading mode, stylus mode, pages, properties, and menu.
 * Row 2: Inking tools, shapes, text, sticky notes, eraser, color palette swatches, and stroke width selectors.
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
    readOnly: Boolean = false,
    stylusOnly: Boolean = false,
    curPageBookmarked: Boolean = false,
    toolbarCollapsed: Boolean = false,
    dualPageMode: Boolean = false,
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onRename: () -> Unit,
    onTools: (ToolState) -> Unit,
    onPenKind: (PenKind) -> Unit,
    onCustomColor: () -> Unit,
    onPreset: (Int) -> Unit = {},
    onSavePreset: (Int) -> Unit = {},
    onPaste: () -> Unit = {},
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onImage: () -> Unit,
    onScan: () -> Unit = onImage,
    onToggleRuler: () -> Unit,
    audioState: AudioState,
    onToggleAudioRecord: () -> Unit,
    onPages: () -> Unit,
    onSearch: () -> Unit = {},
    onAi: () -> Unit = {},
    onToggleProps: () -> Unit,
    onToggleReadOnly: () -> Unit = {},
    onToggleStylusOnly: () -> Unit = {},
    onToggleBookmark: () -> Unit = {},
    onPageStyle: () -> Unit = {},
    onInsertSticky: () -> Unit = {},
    onInsertSticker: (String) -> Unit = {},
    onSplitScreen: () -> Unit = {},
    onToggleCollapse: () -> Unit = {},
    onToggleMinimap: () -> Unit = {},
) {
    val isDark = isAppDark
    val barBg = if (isDark) Color(0xFF222326) else Color(0xFFFFFFFF)
    val barBorder = if (isDark) Color(0x28FFFFFF) else Color(0x18000000)
    val textPrimary = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val textMuted = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val iconNormal = if (isDark) Color(0xFFCBD5E1) else Color(0xFF334155)
    val iconDisabled = if (isDark) Color(0xFF475569) else Color(0xFF94A3B8)
    val accentBlue = if (isDark) Color(0xFF38BDF8) else Hyper.Blue
    val activePillBg = if (isDark) Color(0xFF263344) else Color(0xFFE0F2FE)

    if (toolbarCollapsed) {
        // Collapsed toolbar handle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = barBg,
                border = androidx.compose.foundation.BorderStroke(1.dp, barBorder),
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", modifier = Modifier.size(17.dp), tint = iconNormal)
                    }
                    Text(
                        title.ifBlank { "Notebook" },
                        style = MaterialTheme.typography.titleSmall,
                        color = textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClick = onRename)
                    )
                    IconButton(onClick = onToggleCollapse, modifier = Modifier.size(32.dp)) {
                        Icon(ChevronDownIcon, "Expand toolbar", modifier = Modifier.size(18.dp), tint = accentBlue)
                    }
                }
            }
        }
    } else {
        // Full-width dual-tier toolbar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = barBg,
            shadowElevation = 4.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(width = 0.5.dp, color = barBorder)
            ) {
                // Tier 1: Utility & Navigation Row (Height: 44dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left Group
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        IconButton(onClick = onBack, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", modifier = Modifier.size(18.dp), tint = iconNormal)
                        }
                        IconButton(onClick = onScan, modifier = Modifier.size(34.dp)) {
                            Icon(CameraScanIcon, "Scan document / Camera", modifier = Modifier.size(18.dp), tint = iconNormal)
                        }
                        IconButton(onClick = onToggleAudioRecord, modifier = Modifier.size(34.dp)) {
                            Icon(
                                if (audioState.isRecording) Icons.Default.MicOff else Icons.Default.Mic,
                                "Audio record",
                                modifier = Modifier.size(18.dp),
                                tint = if (audioState.isRecording) Color(0xFFEF4444) else iconNormal
                            )
                        }
                    }

                    // Center Group: Document Title & Page Info
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onRename)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            title.ifBlank { "Notebook" },
                            style = MaterialTheme.typography.titleSmall,
                            color = textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (pageLabel.isNotBlank()) {
                            Text(
                                pageLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = textMuted,
                                maxLines = 1
                            )
                        }
                    }

                    // Right Group
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        IconButton(onClick = onToggleReadOnly, modifier = Modifier.size(34.dp)) {
                            Icon(
                                ReadingBookIcon,
                                "Reading mode",
                                modifier = Modifier.size(18.dp),
                                tint = if (readOnly) accentBlue else iconNormal
                            )
                        }
                        IconButton(onClick = onToggleStylusOnly, modifier = Modifier.size(34.dp)) {
                            Icon(
                                StylusPenIcon,
                                "Stylus only mode",
                                modifier = Modifier.size(18.dp),
                                tint = if (stylusOnly) accentBlue else iconNormal
                            )
                        }
                        IconButton(onClick = onPages, modifier = Modifier.size(34.dp)) {
                            Icon(LayersGridIcon, "Pages overview", modifier = Modifier.size(18.dp), tint = iconNormal)
                        }
                        IconButton(
                            onClick = onSplitScreen,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (dualPageMode) activePillBg else Color.Transparent)
                        ) {
                            Icon(
                                DualSplitIcon,
                                "Split screen (2-page spread)",
                                modifier = Modifier.size(18.dp),
                                tint = if (dualPageMode) accentBlue else iconNormal
                            )
                        }
                        IconButton(
                            onClick = onToggleProps,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (propsOpen) activePillBg else Color.Transparent)
                        ) {
                            Icon(
                                TuneIcon,
                                "Tool properties",
                                modifier = Modifier.size(18.dp),
                                tint = if (propsOpen) accentBlue else iconNormal
                            )
                        }
                        IconButton(onClick = onMenu, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.MoreVert, "More options", modifier = Modifier.size(18.dp), tint = iconNormal)
                        }
                        IconButton(onClick = onToggleCollapse, modifier = Modifier.size(34.dp)) {
                            Icon(ChevronUpIcon, "Collapse toolbar", modifier = Modifier.size(18.dp), tint = iconNormal)
                        }
                    }
                }

                // Tier 2: Inking Tools & Attribute Row (Height: 46dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    // Undo & Redo
                    IconButton(
                        onClick = onUndo,
                        enabled = canUndo,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Undo,
                            "Undo",
                            modifier = Modifier.size(17.dp),
                            tint = if (canUndo) iconNormal else iconDisabled
                        )
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = canRedo,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Redo,
                            "Redo",
                            modifier = Modifier.size(17.dp),
                            tint = if (canRedo) iconNormal else iconDisabled
                        )
                    }
                    IconButton(
                        onClick = onPaste,
                        enabled = canPaste,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.ContentPaste,
                            "Paste",
                            modifier = Modifier.size(17.dp),
                            tint = if (canPaste) iconNormal else iconDisabled
                        )
                    }

                    // Divider
                    Box(modifier = Modifier.height(18.dp).width(1.dp).background(barBorder))

                    // Fountain Pen
                    val isFountain = tools.tool == Tool.PEN && tools.penKind == PenKind.FOUNTAIN
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isFountain) activePillBg else Color.Transparent)
                            .clickable {
                                onTools(tools.copy(tool = Tool.PEN))
                                onPenKind(PenKind.FOUNTAIN)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            FountainNibIcon,
                            "Fountain Pen",
                            modifier = Modifier.size(18.dp),
                            tint = if (isFountain) accentBlue else iconNormal
                        )
                    }

                    // Ballpoint Pen
                    val isBallpoint = tools.tool == Tool.PEN && tools.penKind == PenKind.BALLPOINT
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isBallpoint) activePillBg else Color.Transparent)
                            .clickable {
                                onTools(tools.copy(tool = Tool.PEN))
                                onPenKind(PenKind.BALLPOINT)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            BallpointTipIcon,
                            "Ballpoint Pen",
                            modifier = Modifier.size(18.dp),
                            tint = if (isBallpoint) accentBlue else iconNormal
                        )
                    }

                    // Highlighter
                    val isHl = tools.tool == Tool.HIGHLIGHTER
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isHl) activePillBg else Color.Transparent)
                            .clickable { onTools(tools.copy(tool = Tool.HIGHLIGHTER)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            HighlighterChiselIcon,
                            "Highlighter",
                            modifier = Modifier.size(18.dp),
                            tint = if (isHl) accentBlue else iconNormal
                        )
                    }

                    // Eraser
                    val isEraser = tools.tool == Tool.ERASER
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isEraser) activePillBg else Color.Transparent)
                            .clickable { onTools(tools.copy(tool = Tool.ERASER)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            EraserIcon,
                            "Eraser",
                            modifier = Modifier.size(18.dp),
                            tint = if (isEraser) accentBlue else iconNormal
                        )
                    }

                    // Lasso
                    val isLasso = tools.tool == Tool.LASSO
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isLasso) activePillBg else Color.Transparent)
                            .clickable { onTools(tools.copy(tool = Tool.LASSO)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            LassoToolIcon,
                            "Lasso Select",
                            modifier = Modifier.size(18.dp),
                            tint = if (isLasso) accentBlue else iconNormal
                        )
                    }

                    // Image
                    IconButton(onClick = onImage, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Image, "Insert picture", modifier = Modifier.size(18.dp), tint = iconNormal)
                    }

                    // Text
                    val isText = tools.tool == Tool.TEXT
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isText) activePillBg else Color.Transparent)
                            .clickable { onTools(tools.copy(tool = Tool.TEXT)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.TextFields,
                            "Text box",
                            modifier = Modifier.size(18.dp),
                            tint = if (isText) accentBlue else iconNormal
                        )
                    }

                    // Sticky Memo
                    IconButton(onClick = onInsertSticky, modifier = Modifier.size(34.dp)) {
                        Icon(StickyMemoIcon, "Sticky note", modifier = Modifier.size(18.dp), tint = iconNormal)
                    }

                    // Grid / Template
                    IconButton(onClick = onPageStyle, modifier = Modifier.size(34.dp)) {
                        Icon(GridTemplateIcon, "Page template", modifier = Modifier.size(18.dp), tint = iconNormal)
                    }

                    // Shapes with flyout selector (Rect, Diamond, Ellipse, Arrow, Line)
                    var shapeFlyoutOpen by remember { mutableStateOf(false) }
                    val currentShapeIcon = when (tools.shapeKind) {
                        ShapeKind.RECT -> RectIcon
                        ShapeKind.DIAMOND -> DiamondIcon
                        ShapeKind.ELLIPSE -> EllipseIcon
                        ShapeKind.ARROW -> ArrowIcon
                        ShapeKind.LINE -> LineIcon
                        ShapeKind.AUTO -> ShapesComboIcon
                    }
                    val isShape = tools.tool == Tool.SHAPE

                    Box {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (isShape) activePillBg else Color.Transparent)
                                .clickable {
                                    if (tools.tool == Tool.SHAPE) {
                                        shapeFlyoutOpen = !shapeFlyoutOpen
                                    } else {
                                        onTools(tools.copy(tool = Tool.SHAPE))
                                        shapeFlyoutOpen = true
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isShape) currentShapeIcon else ShapesComboIcon,
                                "Geometric shapes",
                                modifier = Modifier.size(18.dp),
                                tint = if (isShape) accentBlue else iconNormal
                            )
                        }

                        DropdownMenu(
                            expanded = shapeFlyoutOpen,
                            onDismissRequest = { shapeFlyoutOpen = false },
                            modifier = Modifier
                                .background(barBg)
                                .border(1.dp, barBorder, RoundedCornerShape(12.dp))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf(
                                    Triple(ShapeKind.RECT, RectIcon, "Rectangle"),
                                    Triple(ShapeKind.DIAMOND, DiamondIcon, "Diamond"),
                                    Triple(ShapeKind.ELLIPSE, EllipseIcon, "Circle / Ellipse"),
                                    Triple(ShapeKind.ARROW, ArrowIcon, "Arrow"),
                                    Triple(ShapeKind.LINE, LineIcon, "Line")
                                ).forEach { (kind, icon, label) ->
                                    val isSelected = tools.tool == Tool.SHAPE && tools.shapeKind == kind
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) activePillBg else Color.Transparent)
                                            .clickable {
                                                onTools(tools.copy(tool = Tool.SHAPE, shapeKind = kind))
                                                shapeFlyoutOpen = false
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            icon,
                                            label,
                                            modifier = Modifier.size(20.dp),
                                            tint = if (isSelected) accentBlue else iconNormal
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Emoji / Stickers flyout
                    var emojiPickerOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { emojiPickerOpen = true }, modifier = Modifier.size(34.dp)) {
                            Icon(
                                EmojiSmileyIcon,
                                "Stickers & Stamps",
                                modifier = Modifier.size(18.dp),
                                tint = iconNormal
                            )
                        }

                        DropdownMenu(
                            expanded = emojiPickerOpen,
                            onDismissRequest = { emojiPickerOpen = false },
                            modifier = Modifier
                                .background(barBg)
                                .border(1.dp, barBorder, RoundedCornerShape(14.dp))
                        ) {
                            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "Stickers & Stamps",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                                    color = textPrimary,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                                val stickerRows = listOf(
                                    listOf("⭐", "❤️", "👍", "👎", "✅", "❌"),
                                    listOf("📌", "💡", "🎯", "🔥", "🎉", "🚀"),
                                    listOf("⚠️", "❓", "💯", "✨", "🏆", "🎨"),
                                    listOf("📅", "⏰", "🔔", "📝", "📚", "🎓")
                                )
                                stickerRows.forEach { rowEmojis ->
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        rowEmojis.forEach { emoji ->
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        onInsertSticker(emoji)
                                                        emojiPickerOpen = false
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(emoji, fontSize = 20.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bookmark
                    IconButton(onClick = onToggleBookmark, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (curPageBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            "Bookmark page",
                            modifier = Modifier.size(18.dp),
                            tint = if (curPageBookmarked) Color(0xFFF59E0B) else iconNormal
                        )
                    }

                    // Laser pointer
                    val isLaser = tools.tool == Tool.LASER
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isLaser) activePillBg else Color.Transparent)
                            .clickable { onTools(tools.copy(tool = Tool.LASER)) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            LaserWandIcon,
                            "Laser pointer",
                            modifier = Modifier.size(18.dp),
                            tint = if (isLaser) accentBlue else iconNormal
                        )
                    }

                    // Ruler
                    val isRuler = tools.rulerEnabled
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isRuler) activePillBg else Color.Transparent)
                            .clickable(onClick = onToggleRuler),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Straighten,
                            "Ruler",
                            modifier = Modifier.size(18.dp),
                            tint = if (isRuler) accentBlue else iconNormal
                        )
                    }

                    // Zoom Loupe / Minimap
                    IconButton(onClick = onToggleMinimap, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Search, "Zoom / Map", modifier = Modifier.size(18.dp), tint = iconNormal)
                    }

                    // Divider
                    Box(modifier = Modifier.height(18.dp).width(1.dp).background(barBorder))

                    // Active Color Swatch with chevron & blue ring + quick palette dropdown
                    val curColor = if (tools.tool == Tool.HIGHLIGHTER) tools.highlighterColor else tools.penColor
                    val isBright = (Color(curColor).red * 0.299f + Color(curColor).green * 0.587f + Color(curColor).blue * 0.114f) > 0.5f
                    var colorFlyoutOpen by remember { mutableStateOf(false) }

                    Box {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(curColor))
                                .border(2.dp, accentBlue, CircleShape)
                                .clickable { colorFlyoutOpen = !colorFlyoutOpen },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                ChevronDownIcon,
                                "Pick color",
                                modifier = Modifier.size(12.dp),
                                tint = if (isBright) Color.Black else Color.White
                            )
                        }

                        DropdownMenu(
                            expanded = colorFlyoutOpen,
                            onDismissRequest = { colorFlyoutOpen = false },
                            modifier = Modifier
                                .background(barBg)
                                .border(1.dp, barBorder, RoundedCornerShape(12.dp))
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "PALETTE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = textMuted
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    maxItemsInEachRow = 6
                                ) {
                                    DEFAULT_PALETTE.forEach { c ->
                                        val isSel = curColor == c
                                        Box(
                                            modifier = Modifier
                                                .size(26.dp)
                                                .clip(CircleShape)
                                                .background(Color(c))
                                                .border(if (isSel) 2.dp else 1.dp, if (isSel) accentBlue else Color(0x33FFFFFF), CircleShape)
                                                .clickable {
                                                    if (tools.tool == Tool.HIGHLIGHTER) {
                                                        onTools(tools.copy(highlighterColor = c))
                                                    } else {
                                                        onTools(tools.copy(tool = Tool.PEN, penColor = c))
                                                    }
                                                    colorFlyoutOpen = false
                                                }
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        colorFlyoutOpen = false
                                        onCustomColor()
                                    },
                                    modifier = Modifier.fillMaxWidth().height(32.dp),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Icon(Icons.Default.Star, null, Modifier.size(14.dp), tint = accentBlue)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Custom Color…", style = MaterialTheme.typography.labelMedium, color = accentBlue)
                                }
                            }
                        }
                    }

                    // 4 Quick Color Swatches
                    val quickColors = listOf(
                        0xFFD32F2F.toInt(), // Red
                        0xFF1976D2.toInt(), // Blue
                        0xFF388E3C.toInt(), // Green
                        0xFFFBC02D.toInt()  // Yellow
                    )
                    quickColors.forEach { qc ->
                        val isSelected = curColor == qc
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color(qc))
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) accentBlue else Color(0x33FFFFFF),
                                    shape = CircleShape
                                )
                                .clickable {
                                    if (tools.tool == Tool.HIGHLIGHTER) {
                                        onTools(tools.copy(highlighterColor = qc))
                                    } else {
                                        onTools(tools.copy(tool = Tool.PEN, penColor = qc))
                                    }
                                }
                        )
                    }

                    // Star / Custom Color button
                    IconButton(onClick = onCustomColor, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Star, "Custom palette", modifier = Modifier.size(18.dp), tint = Color(0xFFF1F5F9))
                    }

                    // Divider
                    Box(modifier = Modifier.height(18.dp).width(1.dp).background(barBorder))

                    // 3 Stroke Width Dots
                    val curSize = if (tools.tool == Tool.HIGHLIGHTER) tools.highlighterSize else tools.penSize
                    val isThin = if (tools.tool == Tool.HIGHLIGHTER) curSize <= 16f else curSize <= 3.5f
                    val isMed = if (tools.tool == Tool.HIGHLIGHTER) curSize in 17f..32f else curSize in 3.6f..7f
                    val isThick = if (tools.tool == Tool.HIGHLIGHTER) curSize > 32f else curSize > 7f

                    // Dot 1 (Thin)
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .border(if (isThin) 2.dp else 0.dp, if (isThin) accentBlue else Color.Transparent, CircleShape)
                            .clickable {
                                if (tools.tool == Tool.HIGHLIGHTER) onTools(tools.copy(highlighterSize = 14f))
                                else onTools(tools.copy(tool = Tool.PEN, penSize = 3f))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(Color(curColor))
                        )
                    }

                    // Dot 2 (Medium)
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .border(if (isMed) 2.dp else 0.dp, if (isMed) accentBlue else Color.Transparent, CircleShape)
                            .clickable {
                                if (tools.tool == Tool.HIGHLIGHTER) onTools(tools.copy(highlighterSize = 28f))
                                else onTools(tools.copy(tool = Tool.PEN, penSize = 5f))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(curColor))
                        )
                    }

                    // Dot 3 (Thick)
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .border(if (isThick) 2.dp else 0.dp, if (isThick) accentBlue else Color.Transparent, CircleShape)
                            .clickable {
                                if (tools.tool == Tool.HIGHLIGHTER) onTools(tools.copy(highlighterSize = 42f))
                                else onTools(tools.copy(tool = Tool.PEN, penSize = 8f))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(Color(curColor))
                        )
                    }
                }
            }
        }
    }
}

/** Floating pill docked at top-right of canvas for quick page flipping and fitting view. */
@Composable
fun FloatingPageNavDock(
    pageIndex: Int,
    pageCount: Int,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onFitPage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isAppDark
    val navBg = if (isDark) Color(0xF0222326) else Color(0xF8FFFFFF)
    val navBorder = if (isDark) Color(0x33FFFFFF) else Color(0x18000000)
    val iconTint = if (isDark) Color(0xFFE2E8F0) else Color(0xFF334155)
    val iconDisabledTint = if (isDark) Color(0xFF475569) else Color(0xFF94A3B8)

    Surface(
        modifier = modifier.height(34.dp),
        shape = RoundedCornerShape(999.dp),
        color = navBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, navBorder),
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = onPrevPage,
                enabled = pageIndex > 0,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Previous page",
                    modifier = Modifier.size(15.dp),
                    tint = if (pageIndex > 0) iconTint else iconDisabledTint
                )
            }
            IconButton(
                onClick = onFitPage,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    TargetFitIcon,
                    contentDescription = "Fit page to screen",
                    modifier = Modifier.size(15.dp),
                    tint = iconTint
                )
            }
            IconButton(
                onClick = onNextPage,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "Next page",
                    modifier = Modifier.size(15.dp),
                    tint = if (pageIndex < pageCount - 1) iconTint else iconDisabledTint
                )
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
    val isDark = isAppDark
    val barBg = if (isDark) Color(0xF0222326) else Color(0xF8FFFFFF)
    val barBorder = if (isDark) Color(0x33FFFFFF) else Color(0x18000000)

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isPortrait) 8.dp else 16.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = barBg,
            border = androidx.compose.foundation.BorderStroke(1.dp, barBorder),
            shadowElevation = 8.dp,
            modifier = Modifier.height(48.dp)
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (audioState.isRecording) {
                    Box(
                        Modifier
                            .size(12.dp)
                            .background(Color(0xFFEF4444), CircleShape)
                    )
                    Text(
                        "Recording: ${formatAudioTime(audioState.recordDurationMs)}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                        color = Color(0xFFEF4444)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onStopRecord,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Default.Stop, "Stop", Modifier.size(16.dp), tint = Color.White)
                        Spacer(Modifier.width(4.dp))
                        Text("Stop & Save", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    }
                } else {
                    IconButton(onClick = onTogglePlay, modifier = Modifier.size(36.dp)) {
                        Icon(
                            if (audioState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            "Play/Pause",
                            tint = Color(0xFF38BDF8)
                        )
                    }
                    Text(
                        formatAudioTime(audioState.playPositionMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFF1F5F9)
                    )
                    val maxDur = maxOf(1f, audioState.playDurationMs.toFloat())
                    Slider(
                        value = audioState.playPositionMs.toFloat().coerceIn(0f, maxDur),
                        onValueChange = { onSeek(it.toLong()) },
                        valueRange = 0f..maxDur,
                        modifier = Modifier.width(if (isPortrait) 120.dp else 220.dp)
                    )
                    Text(
                        formatAudioTime(audioState.playDurationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF94A3B8)
                    )
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, "Close audio bar", Modifier.size(16.dp), tint = Color(0xFFCBD5E1))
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

/** Liquid Frosted Glass floating pill used for every toolbar group. */
@Composable
fun Capsule(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = CircleShape,
    content: @Composable () -> Unit
) {
    val isDark = isAppDark
    Surface(
        modifier = modifier,
        shape = shape,
        color = if (isDark) Color(0xF01E2026) else Color(0xF8FFFFFF),
        shadowElevation = if (isDark) 4.dp else 6.dp,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (isDark) Color(0x2EFFFFFF) else Color(0x18000000)
        )
    ) { content() }
}

private data class ToolDef(val tool: Tool, val icon: ImageVector, val label: String)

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
                                RoundedCornerShape(12.dp)
                            )
                            .border(
                                if (isSel) 2.dp else 1.dp,
                                if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(12.dp)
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
    textItem: TextItem? = null,
    onDelete: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onDuplicate: () -> Unit,
    onColor: (Int) -> Unit,
    onToText: () -> Unit,
    onClose: () -> Unit,
    onSizeDown: (() -> Unit)? = null,
    onSizeUp: (() -> Unit)? = null,
    onBold: (() -> Unit)? = null,
    onFont: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
) {
    var colors by remember { mutableStateOf(false) }
    val isDark = isAppDark
    Surface(
        shape = CircleShape,
        color = if (isDark) Color(0xF01E2026) else Color(0xF8FFFFFF),
        shadowElevation = if (isDark) 4.dp else 6.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isDark) Color(0x2EFFFFFF) else Color(0x18000000))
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
            if (textItem != null) {
                Box(Modifier.width(1.dp).height(18.dp).background(if (isDark) Color(0x2EFFFFFF) else Color(0x18000000)))
                IconButton(onClick = { onEdit?.invoke() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Edit, "Edit text", modifier = Modifier.size(18.dp))
                }
                TextButton(
                    onClick = { onSizeDown?.invoke() },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(36.dp)
                ) {
                    Text("A−", style = MaterialTheme.typography.labelLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                }
                Text(
                    text = "${textItem.fontSize.roundToInt()}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
                TextButton(
                    onClick = { onSizeUp?.invoke() },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(36.dp)
                ) {
                    Text("A+", style = MaterialTheme.typography.labelLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
                }
                IconButton(
                    onClick = { onBold?.invoke() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Text(
                        "B",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Black),
                        color = if (textItem.bold) MaterialTheme.colorScheme.primary else androidx.compose.material3.LocalContentColor.current
                    )
                }
                TextButton(
                    onClick = { onFont?.invoke() },
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(
                        if (textItem.font == Fonts.HAND) "Hand" else "Clean",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                Box(Modifier.width(1.dp).height(18.dp).background(if (isDark) Color(0x2EFFFFFF) else Color(0x18000000)))
            }
            Box {
                IconButton(onClick = { colors = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Palette, "Color", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(colors, { colors = false }, shape = RoundedCornerShape(20.dp)) {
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
    val isDark = isAppDark
    val activeBg = if (isDark) Color(0xFF2E3248) else Color(0xFFEEF2FF)
    val activeTint = if (isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)
    val inactiveTint = if (isDark) Color(0xFF9CA3AF) else Color(0xFF4B5563)

    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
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
    val isDark = isAppDark
    val cardBg = if (isDark) Color(0xF41E2026) else Color(0xFDFFFFFF)
    val cardBorder = if (isDark) Color(0x33FFFFFF) else Color(0x18000000)
    val sectionBg = if (isDark) Color(0xFF282B33) else Color(0xFFF1F4F9)
    val textPrimary = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val textSecondary = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val accentBlue = if (isDark) Color(0xFF38BDF8) else Hyper.Blue
    val activePillBg = if (isDark) Color(0xFF1E3A5F) else Color(0xFFDCEBFE)

    val (toolTitle, toolIcon) = when (tools.tool) {
        Tool.PEN -> when (tools.penKind) {
            PenKind.FOUNTAIN -> "Fountain Pen" to FountainNibIcon
            PenKind.BALLPOINT -> "Ballpoint Pen" to BallpointTipIcon
            PenKind.PENCIL -> "Pencil" to Icons.Default.Edit
            PenKind.MARKER -> "Marker" to HighlighterChiselIcon
            else -> "Pen Properties" to Icons.Default.Edit
        }
        Tool.HIGHLIGHTER -> "Highlighter" to HighlighterChiselIcon
        Tool.ERASER -> "Eraser" to EraserIcon
        Tool.SHAPE -> "Geometric Shape" to ShapesComboIcon
        Tool.LASSO -> "Lasso Selection" to LassoToolIcon
        Tool.TEXT -> "Text Tool" to Icons.Default.TextFields
        else -> "Tool Settings" to TuneIcon
    }

    Surface(
        modifier = modifier
            .width(286.dp)
            .fillMaxHeight(0.78f),
        shape = RoundedCornerShape(20.dp),
        color = cardBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, cardBorder),
        shadowElevation = 10.dp
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(activePillBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            toolIcon,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = accentBlue
                        )
                    }
                    Column {
                        Text(
                            toolTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = textPrimary
                        )
                        Text(
                            "Properties",
                            style = MaterialTheme.typography.labelSmall,
                            color = textSecondary
                        )
                    }
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (isDark) Color(0x1FFFFFFF) else Color(0x0C000000))
                ) {
                    Icon(
                        Icons.Default.Close,
                        "Close",
                        modifier = Modifier.size(15.dp),
                        tint = textSecondary
                    )
                }
            }

            // Eraser options
            if (tools.tool == Tool.ERASER) {
                // Mode
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "ERASER MODE",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                        color = textSecondary
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(sectionBg, RoundedCornerShape(12.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        EraserMode.entries.forEach { m ->
                            val active = tools.eraserMode == m
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) activePillBg else Color.Transparent)
                                    .clickable { onTools(tools.copy(eraserMode = m)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    m.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) accentBlue else textSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }

                // Size
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "SIZE",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                            color = textSecondary
                        )
                        Text(
                            "${tools.eraserSize.toInt()} px",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = accentBlue
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(sectionBg, RoundedCornerShape(12.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sizes = listOf(16f to "Fine", 32f to "Medium", 56f to "Large")
                        sizes.forEach { (sz, label) ->
                            val active = kotlin.math.abs(tools.eraserSize - sz) < 7f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) activePillBg else Color.Transparent)
                                    .clickable { onTools(tools.copy(eraserSize = sz)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) accentBlue else textSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                    Slider(
                        value = tools.eraserSize,
                        onValueChange = { onTools(tools.copy(eraserSize = it)) },
                        valueRange = 8f..90f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Highlighter-only toggle
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(sectionBg)
                        .clickable { onTools(tools.copy(eraseHighlighterOnly = !tools.eraseHighlighterOnly)) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Erase highlighter only",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = textPrimary
                    )
                    Checkbox(
                        checked = tools.eraseHighlighterOnly,
                        onCheckedChange = { onTools(tools.copy(eraseHighlighterOnly = it)) },
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else if (tools.tool == Tool.HIGHLIGHTER) {
                // Color section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "HIGHLIGHTER COLOR",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                        color = textSecondary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        (HIGHLIGHTER_PALETTE + customColors.takeLast(4)).distinct().forEach { c ->
                            val isSel = c == tools.highlighterColor
                            Box(
                                Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(c))
                                    .border(
                                        width = if (isSel) 2.5.dp else 1.dp,
                                        color = if (isSel) accentBlue else Color(0x33000000),
                                        shape = CircleShape
                                    )
                                    .clickable { onTools(tools.copy(highlighterColor = c)) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSel) {
                                    Icon(
                                        Icons.Default.Check,
                                        "Selected",
                                        tint = if (PaperColors.isDark(c)) Color.White else Color.Black,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Size
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "THICKNESS",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                            color = textSecondary
                        )
                        Text(
                            "${tools.highlighterSize.toInt()} px",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = accentBlue
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(sectionBg, RoundedCornerShape(12.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sizes = listOf(16f to "Fine", 28f to "Medium", 44f to "Broad")
                        sizes.forEach { (sz, label) ->
                            val active = kotlin.math.abs(tools.highlighterSize - sz) < 5f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) activePillBg else Color.Transparent)
                                    .clickable { onTools(tools.copy(highlighterSize = sz)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) accentBlue else textSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                    Slider(
                        value = tools.highlighterSize,
                        onValueChange = { onTools(tools.copy(highlighterSize = it)) },
                        valueRange = 8f..80f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                // Pen / Shape / Draw
                if (tools.tool == Tool.SHAPE) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "SHAPE TYPE",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                            color = textSecondary
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(sectionBg, RoundedCornerShape(12.dp))
                                .padding(3.dp),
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
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) activePillBg else Color.Transparent)
                                        .clickable { onTools(tools.copy(shapeKind = kind)) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        icon,
                                        label,
                                        tint = if (active) accentBlue else textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Pen Style Selector
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "PEN STYLE",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                            color = textSecondary
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(sectionBg, RoundedCornerShape(12.dp))
                                .padding(3.dp),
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
                                        .height(30.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) activePillBg else Color.Transparent)
                                        .clickable { onPenKind(k) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) accentBlue else textSecondary,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }

                // Stroke Width Section
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "STROKE WIDTH",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                            color = textSecondary
                        )
                        Text(
                            String.format("%.1f px", tools.penSize),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = accentBlue
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(sectionBg, RoundedCornerShape(12.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val widths = listOf(2.5f to "Fine", 5.0f to "Medium", 8.0f to "Bold")
                        widths.forEach { (sz, label) ->
                            val active = kotlin.math.abs(tools.penSize - sz) < 1.3f
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) activePillBg else Color.Transparent)
                                    .clickable { onTools(tools.copy(penSize = sz)) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) accentBlue else textSecondary,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                    Slider(
                        value = tools.penSize,
                        onValueChange = { onTools(tools.copy(penSize = it)) },
                        valueRange = 1f..30f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Stroke Color Section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "STROKE COLOR",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                        color = textSecondary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val colors = (DEFAULT_PALETTE + customColors.takeLast(4)).distinct()
                        colors.forEach { c ->
                            val isSel = c == tools.penColor
                            Box(
                                Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(c))
                                    .border(
                                        width = if (isSel) 2.5.dp else 1.dp,
                                        color = if (isSel) accentBlue else Color(0x33000000),
                                        shape = CircleShape
                                    )
                                    .clickable { onTools(tools.copy(penColor = c)) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSel) {
                                    Icon(
                                        Icons.Default.Check,
                                        "Selected",
                                        tint = if (PaperColors.isDark(c)) Color.White else Color.Black,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(sectionBg)
                                .border(1.dp, Color(0x28000000), CircleShape)
                                .clickable(onClick = onCustomColor),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Palette, "Custom color", modifier = Modifier.size(16.dp), tint = textSecondary)
                        }
                    }
                }

                // Pen hold-to-shape option
                if (tools.tool == Tool.PEN) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(sectionBg)
                            .clickable { onTools(tools.copy(holdToShape = !tools.holdToShape)) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Hold stroke to snap shape",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = textPrimary
                        )
                        Checkbox(
                            checked = tools.holdToShape,
                            onCheckedChange = { onTools(tools.copy(holdToShape = it)) },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Canvas Background Section (Paper Color)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "CANVAS BACKGROUND",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                    color = textSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PaperColors.all.forEach { c ->
                        val isSel = c == currentPaperColor
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(c))
                                .border(
                                    width = if (isSel) 2.5.dp else 1.dp,
                                    color = if (isSel) accentBlue else Color(0x28000000),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onPaperColor(c) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSel) {
                                Icon(
                                    Icons.Default.Check,
                                    "Selected",
                                    tint = if (PaperColors.isDark(c)) Color.White else Color.Black,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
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
    onZoomClick: () -> Unit,
    onToggleMinimap: () -> Unit,
    canUndo: Boolean = false,
    canRedo: Boolean = false,
    onUndo: () -> Unit = {},
    onRedo: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isDark = isAppDark
    Surface(
        modifier = modifier.height(38.dp),
        shape = CircleShape,
        color = if (isDark) Color(0xF01E2026) else Color(0xF8FFFFFF),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isDark) Color(0x2EFFFFFF) else Color(0x18000000)),
        shadowElevation = if (isDark) 4.dp else 6.dp
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onZoomClick)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    "$zoomPercent%",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        fontSize = 13.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            val minimapActiveBg = if (isDark) Color(0xFF2E3248) else Color(0xFFEEF2FF)
            val minimapActiveTint = if (isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)

            IconButton(
                onClick = onToggleMinimap,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(if (minimapOpen) minimapActiveBg else Color.Transparent)
            ) {
                Icon(
                    MinimapIcon,
                    "Toggle minimap",
                    modifier = Modifier.size(17.dp),
                    tint = if (minimapOpen) minimapActiveTint else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Floating Excalidraw / Miro style Canvas Minimap preview card */
@Composable
fun CanvasMinimap(
    viewport: NoteCanvasView.ViewportInfo?,
    items: List<PageItem>,
    pageIndex: Int,
    pageCount: Int,
    zoomPercent: Int,
    bgBitmap: Bitmap? = null,
    onNavigate: (Float, Float) -> Unit,
    onNavigateEnd: () -> Unit = {},
    onFit: () -> Unit = {},
    onCenter: () -> Unit = {},
    onClose: () -> Unit = {},
    onPrevPage: () -> Unit = {},
    onNextPage: () -> Unit = {},
    onToggleZoom: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isDark = isAppDark
    val cardBg = if (isDark) Color(0xF21E2026) else Color(0xFAFFFFFF)
    val cardBorder = if (isDark) Color(0x2EFFFFFF) else Color(0x18000000)
    val textSecondary = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    Surface(
        modifier = modifier.width(224.dp),
        shape = RoundedCornerShape(20.dp),
        color = cardBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, cardBorder),
        shadowElevation = if (isDark) 8.dp else 12.dp
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        MinimapIcon,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = Color(0xFF6366F1)
                    )
                    Text(
                        "MAP",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        ),
                        color = if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = onFit,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            FitContentIcon,
                            contentDescription = "Fit page width",
                            modifier = Modifier.size(14.dp),
                            tint = textSecondary
                        )
                    }
                    IconButton(
                        onClick = onCenter,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            CenterViewIcon,
                            contentDescription = "Center page",
                            modifier = Modifier.size(14.dp),
                            tint = textSecondary
                        )
                    }
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Close map",
                            modifier = Modifier.size(14.dp),
                            tint = textSecondary
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // Canvas Map Preview
            val mapH = 126.dp
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(mapH)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isDark) Color(0xFF141519) else Color(0xFFF1F5F9))
                    .border(0.5.dp, if (isDark) Color(0x1FFFFFFF) else Color(0x0F000000), RoundedCornerShape(12.dp))
                    .pointerInput(viewport) {
                        detectTapGestures { tapOffset ->
                            val vp = viewport ?: return@detectTapGestures
                            val scale = min((size.width - 16.dp.toPx()) / vp.pageWidth, (size.height - 16.dp.toPx()) / vp.pageHeight)
                            val ox = (size.width - vp.pageWidth * scale) / 2f
                            val oy = (size.height - vp.pageHeight * scale) / 2f
                            val pageX = ((tapOffset.x - ox) / scale).coerceIn(0f, vp.pageWidth)
                            val pageY = ((tapOffset.y - oy) / scale).coerceIn(0f, vp.pageHeight)
                            onNavigate(pageX, pageY)
                            onNavigateEnd()
                        }
                    }
                    .pointerInput(viewport) {
                        var dragOffset = Offset.Zero
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                val vp = viewport ?: return@detectDragGestures
                                val scale = min((size.width - 16.dp.toPx()) / vp.pageWidth, (size.height - 16.dp.toPx()) / vp.pageHeight)
                                val ox = (size.width - vp.pageWidth * scale) / 2f
                                val oy = (size.height - vp.pageHeight * scale) / 2f
                                val vpBoxLeft = ox + (vp.viewLeft * scale).coerceIn(0f, vp.pageWidth * scale)
                                val vpBoxTop = oy + (vp.viewTop * scale).coerceIn(0f, vp.pageHeight * scale)
                                val vpBoxW = ((vp.viewRight - vp.viewLeft) * scale).coerceIn(6f, vp.pageWidth * scale)
                                val vpBoxH = ((vp.viewBottom - vp.viewTop) * scale).coerceIn(6f, vp.pageHeight * scale)
                                val vpBoxCenter = Offset(vpBoxLeft + vpBoxW / 2f, vpBoxTop + vpBoxH / 2f)
                                val insideVp = startOffset.x in vpBoxLeft..(vpBoxLeft + vpBoxW) &&
                                               startOffset.y in vpBoxTop..(vpBoxTop + vpBoxH)
                                dragOffset = if (insideVp) {
                                    Offset(startOffset.x - vpBoxCenter.x, startOffset.y - vpBoxCenter.y)
                                } else {
                                    val pageX = ((startOffset.x - ox) / scale).coerceIn(0f, vp.pageWidth)
                                    val pageY = ((startOffset.y - oy) / scale).coerceIn(0f, vp.pageHeight)
                                    onNavigate(pageX, pageY)
                                    Offset.Zero
                                }
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val vp = viewport ?: return@detectDragGestures
                                val scale = min((size.width - 16.dp.toPx()) / vp.pageWidth, (size.height - 16.dp.toPx()) / vp.pageHeight)
                                val ox = (size.width - vp.pageWidth * scale) / 2f
                                val oy = (size.height - vp.pageHeight * scale) / 2f
                                val targetX = change.position.x - dragOffset.x
                                val targetY = change.position.y - dragOffset.y
                                val pageX = ((targetX - ox) / scale).coerceIn(0f, vp.pageWidth)
                                val pageY = ((targetY - oy) / scale).coerceIn(0f, vp.pageHeight)
                                onNavigate(pageX, pageY)
                            },
                            onDragEnd = { onNavigateEnd() },
                            onDragCancel = { onNavigateEnd() }
                        )
                    }
            ) {
                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                    val vp = viewport ?: return@Canvas
                    val pw = vp.pageWidth
                    val ph = vp.pageHeight
                    val scale = min((size.width - 16.dp.toPx()) / pw, (size.height - 16.dp.toPx()) / ph)
                    val ox = (size.width - pw * scale) / 2f
                    val oy = (size.height - ph * scale) / 2f
                    val pageW = pw * scale
                    val pageH = ph * scale

                    // Paper shadow & base
                    drawRoundRect(
                        color = if (isDark) Color(0x33000000) else Color(0x140F172A),
                        topLeft = Offset(ox - 1f, oy + 2f),
                        size = Size(pageW + 2f, pageH + 2f),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawRoundRect(
                        color = if (isDark) Color(0xFF1E2026) else Color.White,
                        topLeft = Offset(ox, oy),
                        size = Size(pageW, pageH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )

                    // Optional PDF background thumbnail
                    if (bgBitmap != null && !bgBitmap.isRecycled) {
                        drawImage(
                            image = bgBitmap.asImageBitmap(),
                            dstOffset = androidx.compose.ui.unit.IntOffset(ox.toInt(), oy.toInt()),
                            dstSize = androidx.compose.ui.unit.IntSize(pageW.toInt(), pageH.toInt())
                        )
                    }

                    drawRoundRect(
                        color = if (isDark) Color(0x22FFFFFF) else Color(0x18000000),
                        topLeft = Offset(ox, oy),
                        size = Size(pageW, pageH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(0.8.dp.toPx())
                    )

                    // Render page items within page bounds
                    clipRect(ox, oy, ox + pageW, oy + pageH) {
                        val input = StrokeInput()
                        for (item in items) {
                            when (item) {
                                is InkItem -> {
                                    val batch = item.stroke.inputs
                                    val n = batch.size
                                    if (n > 1) {
                                        val path = androidx.compose.ui.graphics.Path()
                                        batch.populate(0, input)
                                        path.moveTo(ox + input.x * scale, oy + input.y * scale)
                                        val step = if (n > 50) 2 else 1
                                        var i = step
                                        while (i < n) {
                                            batch.populate(i, input)
                                            path.lineTo(ox + input.x * scale, oy + input.y * scale)
                                            i += step
                                        }
                                        if ((n - 1) % step != 0) {
                                            batch.populate(n - 1, input)
                                            path.lineTo(ox + input.x * scale, oy + input.y * scale)
                                        }
                                        val isHighlighter = item.kind == PenKind.HIGHLIGHTER
                                        val strokeColor = Color(item.color).copy(alpha = if (isHighlighter) 0.35f else 0.85f)
                                        val strokeW = max(1f, item.size * scale * (if (isHighlighter) 2.2f else 0.9f))
                                        drawPath(
                                            path = path,
                                            color = strokeColor,
                                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                                width = strokeW,
                                                cap = StrokeCap.Round,
                                                join = StrokeJoin.Round
                                            )
                                        )
                                    } else if (n == 1) {
                                        batch.populate(0, input)
                                        drawCircle(
                                            color = Color(item.color),
                                            radius = max(1f, item.size * scale * 0.5f),
                                            center = Offset(ox + input.x * scale, oy + input.y * scale)
                                        )
                                    }
                                }
                                is StickyItem -> {
                                    val sx = ox + item.x * scale
                                    val sy = oy + item.y * scale
                                    val sw = max(4f, item.w * scale)
                                    val sh = max(4f, item.h * scale)
                                    drawRoundRect(
                                        color = Color(item.color),
                                        topLeft = Offset(sx, sy),
                                        size = Size(sw, sh),
                                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                                    )
                                }
                                is TextItem -> {
                                    val sx = ox + item.x * scale
                                    val sy = oy + item.y * scale
                                    val sw = max(6f, item.width * scale)
                                    val sh = max(2f, item.fontSize * scale * 0.9f)
                                    drawRoundRect(
                                        color = Color(item.color).copy(alpha = 0.6f),
                                        topLeft = Offset(sx, sy),
                                        size = Size(sw, sh),
                                        cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
                                    )
                                }
                                is ImageItem -> {
                                    val sx = ox + item.rect.left * scale
                                    val sy = oy + item.rect.top * scale
                                    val sw = max(6f, item.rect.width() * scale)
                                    val sh = max(6f, item.rect.height() * scale)
                                    drawRoundRect(
                                        color = Color(0x33818CF8),
                                        topLeft = Offset(sx, sy),
                                        size = Size(sw, sh),
                                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                                    )
                                    drawRoundRect(
                                        color = Color(0x66818CF8),
                                        topLeft = Offset(sx, sy),
                                        size = Size(sw, sh),
                                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx())
                                    )
                                }
                                else -> {}
                            }
                        }
                    }

                    // Render active viewport box
                    val vpLeft = ox + (vp.viewLeft * scale).coerceIn(0f, pw * scale)
                    val vpTop = oy + (vp.viewTop * scale).coerceIn(0f, ph * scale)
                    val vpW = ((vp.viewRight - vp.viewLeft) * scale).coerceIn(6f, (pw * scale - (vpLeft - ox)).coerceAtLeast(6f))
                    val vpH = ((vp.viewBottom - vp.viewTop) * scale).coerceIn(6f, (ph * scale - (vpTop - oy)).coerceAtLeast(6f))

                    // Viewport tint fill
                    drawRoundRect(
                        color = Color(0x286366F1),
                        topLeft = Offset(vpLeft, vpTop),
                        size = Size(vpW, vpH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    // Viewport crisp stroke
                    drawRoundRect(
                        color = Color(0xFF6366F1),
                        topLeft = Offset(vpLeft, vpTop),
                        size = Size(vpW, vpH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6.dp.toPx())
                    )
                }
            }

            Spacer(Modifier.height(5.dp))

            // Footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Page navigation pill
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isDark) Color(0x1FFFFFFF) else Color(0x0F000000)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp)
                    ) {
                        IconButton(
                            onClick = onPrevPage,
                            enabled = pageIndex > 0,
                            modifier = Modifier.size(22.dp)
                        ) {
                            Icon(
                                ChevronLeftIcon,
                                contentDescription = "Previous page",
                                modifier = Modifier.size(13.dp),
                                tint = if (pageIndex > 0) (if (isDark) Color.White else Color.Black) else Color.Gray.copy(alpha = 0.4f)
                            )
                        }
                        Text(
                            "${pageIndex + 1} / ${pageCount.coerceAtLeast(1)}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            ),
                            color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF334155),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        IconButton(
                            onClick = onNextPage,
                            enabled = pageIndex < pageCount - 1,
                            modifier = Modifier.size(22.dp)
                        ) {
                            Icon(
                                ChevronRightIcon,
                                contentDescription = "Next page",
                                modifier = Modifier.size(13.dp),
                                tint = if (pageIndex < pageCount - 1) (if (isDark) Color.White else Color.Black) else Color.Gray.copy(alpha = 0.4f)
                            )
                        }
                    }
                }

                // Zoom badge
                Surface(
                    onClick = onToggleZoom,
                    shape = RoundedCornerShape(10.dp),
                    color = if (isDark) Color(0x286366F1) else Color(0x184F46E5)
                ) {
                    Text(
                        "$zoomPercent%",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = Color(0xFF6366F1)
                        ),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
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

val FitContentIcon: ImageVector by lazy {
    ImageVector.Builder("FitContent", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M3,5v4h2V7h2V5H3z M3,19h4v-2H5v-2H3V19z M19,5h-4v2h2v2h2V5z M19,15h-2v2h-2v2h4V15z M8,8h8v8H8V8z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val CenterViewIcon: ImageVector by lazy {
    ImageVector.Builder("CenterView", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4s4,-1.79 4,-4S14.21,8 12,8z " +
            "M20.94,11c-0.46,-4.17 -3.77,-7.48 -7.94,-7.94V1h-2v2.06C6.83,3.52 3.52,6.83 3.06,11H1v2h2.06c0.46,4.17 3.77,7.48 7.94,7.94V23h2v-2.06c4.17,-0.46 7.48,-3.77 7.94,-7.94H23v-2H20.94z " +
            "M12,19c-3.87,0 -7,-3.13 -7,-7s3.13,-7 7,-7s7,3.13 7,7S15.87,19 12,19z"
        ).toNodes(),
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

val TargetFitIcon: ImageVector by lazy {
    ImageVector.Builder("TargetFit", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zm0,6c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2z M5,15H3v4c0,1.1 0.9,2 2,2h4v-2H5v-4zM5,5h4V3H5c-1.1,0 -2,0.9 -2,2v4h2V5zm14,-2h-4v2h4v4h2V5c0,-1.1 -0.9,-2 -2,-2zm0,16h-4v2h4c1.1,0 2,-0.9 2,-2v-4h-2v4z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ReadingBookIcon: ImageVector by lazy {
    ImageVector.Builder("ReadingBook", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M18,2H6c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM6,4h5v8l-2.5,-1.5L6,12V4z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val StylusPenIcon: ImageVector by lazy {
    ImageVector.Builder("StylusPen", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zm-1,14.5v-2.28l6.19,-6.18 2.28,2.28L13.28,16.5H11zm7.42,-7.42l-1.42,-1.42 1,-1c0.39,-0.39 1.02,-0.39 1.41,0l1,1c0.39,0.39 0.39,1.02 0,1.41l-0.99,1.01z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val LayersGridIcon: ImageVector by lazy {
    ImageVector.Builder("LayersGrid", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M11.99,18.54l-7.37,-5.73L3,14.07l9,7 9,-7 -1.63,-1.27 -7.38,5.74zM12,16l7.36,-5.73L21,9.07l-9,-7 -9,7 1.63,1.27L12,16z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val DualSplitIcon: ImageVector by lazy {
    ImageVector.Builder("DualSplit", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M19,3H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm-8,16H5V5h6v14zm8,0h-6V5h6v14z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val CameraScanIcon: ImageVector by lazy {
    ImageVector.Builder("CameraScan", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12,12m-3.2,0a3.2,3.2 0 1,0 6.4,0a3.2,3.2 0 1,0 -6.4,0 M9,2L7.17,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2h-3.17L15,2H9z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val LassoToolIcon: ImageVector by lazy {
    ImageVector.Builder("LassoTool", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M14.5,2.5C9.25,2.5 5,6.53 5,11.5c0,2.15 0.79,4.12 2.11,5.65L3.3,20.95c-0.39,0.39 -0.39,1.02 0,1.41 0.39,0.39 1.02,0.39 1.41,0l3.8,-3.8C9.91,19.55 12.09,20.5 14.5,20.5c5.25,0 9.5,-4.03 9.5,-9s-4.25,-9 -9.5,-9z M14.5,18.5c-4.14,0 -7.5,-3.13 -7.5,-7s3.36,-7 7.5,-7 7.5,3.13 7.5,7 -3.36,7 -7.5,7z"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val LiveCollabIcon: ImageVector by lazy {
    ImageVector.Builder("LiveCollab", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M16,11c1.66,0 2.99,-1.34 2.99,-3S17.66,5 16,5s-3,1.34 -3,3 1.34,3 3,3zm-8,0c1.66,0 2.99,-1.34 2.99,-3S9.66,5 8,5 5,6.34 5,8s1.34,3 3,3zm0,2c-2.33,0 -7,1.17 -7,3.5V19h14v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5zm8,0c-0.29,0 -0.62,0.02 -0.97,0.05 1.16,0.84 1.97,1.97 1.97,3.45V19h6v-2.5c0,-2.33 -4.67,-3.5 -7,-3.5z"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val FountainNibIcon: ImageVector by lazy {
    ImageVector.Builder("FountainNib", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M14.06,2.94c-0.39,-0.39 -1.02,-0.39 -1.41,0L3.13,12.46c-0.19,0.19 -0.29,0.44 -0.29,0.71V17c0,0.55 0.45,1 1,1h3.83c0.27,0 0.52,-0.11 0.71,-0.29l9.52,-9.52c0.39,-0.39 0.39,-1.02 0,-1.41L14.06,2.94z M7.41,16H5v-2.41l8.59,-8.59 2.41,2.41L7.41,16z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val BallpointTipIcon: ImageVector by lazy {
    ImageVector.Builder("BallpointTip", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val HighlighterChiselIcon: ImageVector by lazy {
    ImageVector.Builder("HighlighterChisel", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(
            "M19.71,5.29l-1,-1c-0.78,-0.78 -2.05,-0.78 -2.83,0L13.1,7.07l3.83,3.83 2.78,-2.78c0.78,-0.78 0.78,-2.05 0,-2.83z M11.69,8.48L4.25,15.92c-0.16,0.16 -0.25,0.37 -0.25,0.59v2.24c0,0.41 0.34,0.75 0.75,0.75h2.24c0.22,0 0.43,-0.09 0.59,-0.25l7.44,-7.44 -3.33,-3.33z M2,21.5c0,-0.41 0.34,-0.75 0.75,-0.75h9.5c0.41,0 0.75,0.34 0.75,0.75s-0.34,0.75 -0.75,0.75H2.75c-0.41,0 -0.75,-0.34 -0.75,-0.75z"
        ).toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val StickyMemoIcon: ImageVector by lazy {
    ImageVector.Builder("StickyMemo", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M19,3H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h10l6,-6V5c0,-1.1 -0.9,-2 -2,-2zm-5,16H5V5h14v9h-5v5z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val GridTemplateIcon: ImageVector by lazy {
    ImageVector.Builder("GridTemplate", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M20,10V8h-4V4h-2v4h-4V4H8v4H4v2h4v4H4v2h4v4h2v-4h4v4h2v-4h4v-2h-4v-4H20zM14,14h-4v-4h4V14z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ShapesComboIcon: ImageVector by lazy {
    ImageVector.Builder("ShapesCombo", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12,2l-5.5,9h11L12,2zm0,3.84L13.93,9h-3.86L12,5.84zM17.5,13c-2.49,0 -4.5,2.01 -4.5,4.5s2.01,4.5 4.5,4.5 4.5,-2.01 4.5,-4.5 -2.01,-4.5 -4.5,-4.5zm0,7c-1.38,0 -2.5,-1.12 -2.5,-2.5s1.12,-2.5 2.5,-2.5 2.5,1.12 2.5,2.5 -1.12,2.5 -2.5,2.5zM3,21.5h8v-8H3v8zm2,-6h4v4H5v-4z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val EmojiSmileyIcon: ImageVector by lazy {
    ImageVector.Builder("EmojiSmiley", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM12,20c-4.42,0 -8,-3.58 -8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8zm3.5,-9c0.83,0 1.5,-0.67 1.5,-1.5S16.33,8 15.5,8 14,8.67 14,9.5s0.67,1.5 1.5,1.5zm-7,0c0.83,0 1.5,-0.67 1.5,-1.5S9.33,8 8.5,8 7,8.67 7,9.5 7.67,11 8.5,11zm3.5,6.5c2.33,0 4.31,-1.46 5.11,-3.5H6.89c0.8,2.04 2.78,3.5 5.11,3.5z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val LaserWandIcon: ImageVector by lazy {
    ImageVector.Builder("LaserWand", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M19,10.5V6h-4.5L12,3.5 9.5,6H5v4.5L2.5,13 5,15.5V20h4.5l2.5,2.5 2.5,-2.5H19v-4.5l2.5,-2.5L19,10.5z M12,16.5c-2.49,0 -4.5,-2.01 -4.5,-4.5s2.01,-4.5 4.5,-4.5 4.5,2.01 4.5,4.5 -2.01,4.5 -4.5,4.5z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ChevronDownIcon: ImageVector by lazy {
    ImageVector.Builder("ChevronDown", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M7.41,8.59L12,13.17l4.59,-4.58L18,10l-6,6l-6,-6l1.41,-1.41z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

val ChevronUpIcon: ImageVector by lazy {
    ImageVector.Builder("ChevronUp", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M7.41,15.41L12,10.83l4.59,4.58L18,14l-6,-6l-6,6z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}
