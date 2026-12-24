package com.anik.notetaker.ui

import android.graphics.Bitmap
import android.graphics.PointF
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anik.notetaker.scan.ScanAdjustments
import com.anik.notetaker.scan.ScanEngine
import com.anik.notetaker.scan.ScanPreset
import com.anik.notetaker.scan.ScannedPageState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * CamScanner-grade multi-page review studio:
 * - Live OpenCV Magic Color / Lighten / Grayscale / B&W / Original presets
 * - Interactive 4-corner perspective cropper + 90-degree rotation per page
 * - Brightness / Contrast / Detail tuning sliders & press-to-compare original
 * - Multi-page thumbnail switcher & gallery page append
 */
@Composable
fun ScanReviewDialog(
    uris: List<Uri>,
    saveLabel: String,
    allowPdf: Boolean,
    autoDetectQuad: Boolean = false,
    onDismiss: () -> Unit,
    onDone: (List<Uri>, pdf: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val pages = remember(uris) {
        mutableStateListOf<ScannedPageState>().apply {
            addAll(uris.map { ScannedPageState(sourceUri = it) })
        }
    }
    var pageIdx by remember { mutableIntStateOf(0) }
    var preset by remember { mutableStateOf(ScanPreset.MAGIC) }
    var brightness by remember { mutableFloatStateOf(0f) }
    var contrast by remember { mutableFloatStateOf(0f) }
    var sharpness by remember { mutableFloatStateOf(0.5f) }
    var showTune by remember { mutableStateOf(false) }
    var comparing by remember { mutableStateOf(false) }
    var cropping by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf<String?>(null) }

    // Cache decoded source bitmaps (~1100px) and thumbnail bitmaps (~180px) per URI.
    val rawSources = remember { mutableStateMapOf<Uri, Bitmap>() }
    val thumbs = remember { mutableStateMapOf<Uri, Bitmap>() }

    // Auto-detect quad if pages came directly from a raw photo picker rather than ML Kit cropper.
    LaunchedEffect(uris, autoDetectQuad) {
        withContext(Dispatchers.Default) { ScanEngine.ensureInitialized() }
        if (autoDetectQuad) {
            for (i in pages.indices) {
                val p = pages[i]
                if (p.quad == null) {
                    val bmp = rawSources[p.sourceUri] ?: withContext(Dispatchers.IO) {
                        ScanEngine.decodeBitmap(context, p.sourceUri, 1100)
                    }
                    if (bmp != null) {
                        rawSources[p.sourceUri] = bmp
                        val q = withContext(Dispatchers.Default) { ScanEngine.detectDocumentQuad(bmp) }
                        if (i < pages.size && pages[i].sourceUri == p.sourceUri) {
                            pages[i] = pages[i].copy(quad = q)
                        }
                    }
                }
            }
        }
    }

    var saveLabelDynamic = saveLabel
    if (saveLabel.startsWith("Add ")) {
        saveLabelDynamic = "Add ${pages.size} page" + if (pages.size == 1) "" else "s"
    }

    val safeIndex = pageIdx.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val currentPage = pages.getOrNull(safeIndex)

    // Decode thumbnails lazily for all pages.
    LaunchedEffect(pages.size) {
        pages.forEach { p ->
            if (!thumbs.containsKey(p.sourceUri)) {
                val tb = withContext(Dispatchers.IO) { ScanEngine.decodeBitmap(context, p.sourceUri, 200) }
                if (tb != null) thumbs[p.sourceUri] = tb
            }
        }
    }

    // Decode current page's raw source bitmap once.
    var rawCurrent by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(currentPage?.sourceUri) {
        val uri = currentPage?.sourceUri ?: return@LaunchedEffect
        val cached = rawSources[uri]
        if (cached != null) {
            rawCurrent = cached
        } else {
            rawCurrent = null
            val decoded = withContext(Dispatchers.IO) { ScanEngine.decodeBitmap(context, uri, 1100) }
            if (decoded != null) {
                rawSources[uri] = decoded
                if (pages.getOrNull(safeIndex)?.sourceUri == uri) rawCurrent = decoded
            }
        }
    }

    // Geometry-applied preview base (crop + rotation) for current page.
    var geomCurrent by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(rawCurrent, currentPage?.quad, currentPage?.rotationDeg) {
        val raw = rawCurrent ?: run { geomCurrent = null; return@LaunchedEffect }
        val p = currentPage ?: return@LaunchedEffect
        geomCurrent = withContext(Dispatchers.Default) {
            ScanEngine.applyGeometry(raw, p.quad, p.rotationDeg, 1100)
        }
    }

    // Enhanced live preview bitmap.
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var renderingPreview by remember { mutableStateOf(false) }
    val adjustments = ScanAdjustments(preset, brightness, contrast, sharpness)

    LaunchedEffect(geomCurrent, adjustments) {
        val geom = geomCurrent ?: run { previewBmp = null; return@LaunchedEffect }
        renderingPreview = true
        // Tiny debounce so slider drags remain butter-smooth.
        delay(25)
        val out = withContext(Dispatchers.Default) { ScanEngine.enhance(geom, adjustments) }
        previewBmp = out
        renderingPreview = false
    }

    // Draft corners while interactive Crop mode is open.
    var draftQuad by remember { mutableStateOf<List<PointF>>(defaultInsetQuad()) }
    LaunchedEffect(cropping, safeIndex) {
        if (cropping && currentPage != null) {
            draftQuad = currentPage.quad ?: listOf(
                PointF(0f, 0f), PointF(1f, 0f), PointF(1f, 1f), PointF(0f, 1f),
            )
        }
    }

    val addPhotosLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(50),
    ) { picked ->
        if (picked.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val startIdx = pages.size
            picked.forEach { uri ->
                val bmp = withContext(Dispatchers.IO) { ScanEngine.decodeBitmap(context, uri, 1100) }
                val q = if (bmp != null) {
                    rawSources[uri] = bmp
                    withContext(Dispatchers.Default) { ScanEngine.detectDocumentQuad(bmp) }
                } else null
                pages.add(ScannedPageState(sourceUri = uri, quad = q))
            }
            pageIdx = startIdx.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        }
    }

    fun finish(pdf: Boolean) {
        if (pages.isEmpty() || working != null) return
        working = "Enhancing page 1 of ${pages.size}…"
        scope.launch {
            val result = runCatching {
                ScanEngine.processPages(context, pages.toList(), adjustments, maxDim = 2800) { i, n ->
                    working = "Enhancing page $i of $n…"
                }
            }
            working = null
            result.onSuccess { outUris ->
                if (outUris.isNotEmpty()) onDone(outUris, pdf)
            }
        }
    }

    Dialog(
        onDismissRequest = { if (working == null) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 940.dp)
                .heightIn(max = 780.dp)
                .padding(vertical = 12.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Header row
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            "Scan Studio · ${pages.size} page" + if (pages.size == 1) "" else "s",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            if (cropping) "Drag corners to fit the paper" else "CamScanner OpenCV engine · low & high light optimized",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!cropping && currentPage != null) {
                            // Press-and-hold Compare Original
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = if (comparing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.pointerInput(Unit) {
                                    detectTapGestures(onPress = {
                                        comparing = true
                                        tryAwaitRelease()
                                        comparing = false
                                    })
                                },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Default.Compare, null, Modifier.size(16.dp))
                                    Text(if (comparing) "Original" else "Compare", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            IconButton(
                                onClick = {
                                    pages[safeIndex] = currentPage.copy(rotationDeg = (currentPage.rotationDeg + 90) % 360)
                                },
                                enabled = working == null,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.RotateRight, "Rotate 90°")
                            }
                            IconButton(
                                onClick = { cropping = true },
                                enabled = working == null && rawCurrent != null,
                            ) {
                                Icon(Icons.Default.Crop, "Crop corners")
                            }
                            IconButton(
                                onClick = { showTune = !showTune },
                                enabled = working == null,
                            ) {
                                Icon(
                                    Icons.Default.Tune,
                                    "Tune image",
                                    tint = if (showTune) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            IconButton(
                                onClick = {
                                    addPhotosLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                                enabled = working == null,
                            ) {
                                Icon(Icons.Default.AddPhotoAlternate, "Add photos")
                            }
                            if (pages.size > 1) {
                                IconButton(
                                    onClick = {
                                        pages.removeAt(safeIndex)
                                        pageIdx = safeIndex.coerceAtMost(pages.size - 1)
                                    },
                                    enabled = working == null,
                                ) {
                                    Icon(Icons.Default.DeleteOutline, "Remove page", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }

                // Main Preview / Interactive Crop Stage
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 280.dp, max = 430.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    if (cropping && rawCurrent != null) {
                        QuadCropStage(
                            bitmap = rawCurrent!!,
                            quad = draftQuad,
                            onQuadChange = { draftQuad = it },
                            modifier = Modifier.fillMaxSize().padding(12.dp),
                        )
                    } else {
                        val shown = if (comparing) geomCurrent else (previewBmp ?: geomCurrent)
                        if (shown != null) {
                            Image(
                                bitmap = shown.asImageBitmap(),
                                contentDescription = "Scan preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().padding(8.dp),
                            )
                        } else {
                            CircularProgressIndicator()
                        }

                        if (renderingPreview && shown != null) {
                            Surface(
                                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            ) {
                                CircularProgressIndicator(Modifier.size(24.dp).padding(5.dp), strokeWidth = 2.dp)
                            }
                        }

                        if (pages.size > 1) {
                            Row(
                                Modifier.align(Alignment.BottomCenter).padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { if (safeIndex > 0) pageIdx = safeIndex - 1 },
                                            enabled = safeIndex > 0,
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page")
                                        }
                                        Text(
                                            "${safeIndex + 1} / ${pages.size}",
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.padding(horizontal = 6.dp),
                                        )
                                        IconButton(
                                            onClick = { if (safeIndex < pages.lastIndex) pageIdx = safeIndex + 1 },
                                            enabled = safeIndex < pages.lastIndex,
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (cropping && currentPage != null && rawCurrent != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    val detected = withContext(Dispatchers.Default) {
                                        ScanEngine.detectDocumentQuad(rawCurrent!!)
                                    }
                                    draftQuad = detected
                                }
                            }) {
                                Icon(Icons.Default.AutoFixHigh, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Auto-detect")
                            }
                            OutlinedButton(onClick = {
                                draftQuad = listOf(PointF(0f, 0f), PointF(1f, 0f), PointF(1f, 1f), PointF(0f, 1f))
                            }) {
                                Text("Full frame")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { cropping = false }) { Text("Cancel") }
                            Button(onClick = {
                                pages[safeIndex] = currentPage.copy(quad = draftQuad)
                                cropping = false
                            }) {
                                Text("Apply crop")
                            }
                        }
                    }
                } else {
                    // Thumbnail strip for multi-page batches
                    if (pages.size > 1) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(horizontal = 2.dp),
                        ) {
                            itemsIndexed(pages) { i, page ->
                                val selected = i == safeIndex
                                val tb = thumbs[page.sourceUri]
                                Box(
                                    Modifier
                                        .size(width = 48.dp, height = 62.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .border(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(8.dp),
                                        )
                                        .background(MaterialTheme.colorScheme.surfaceContainer)
                                        .clickable { pageIdx = i },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (tb != null) {
                                        Image(tb.asImageBitmap(), "Page ${i + 1}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    }
                                    Surface(
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp),
                                        shape = RoundedCornerShape(4.dp),
                                        color = (if (selected) MaterialTheme.colorScheme.primary else Color.Black).copy(alpha = 0.72f),
                                    ) {
                                        Text(
                                            "${i + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // CamScanner Preset Strip
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ScanPreset.entries.forEach { p ->
                            FilterChip(
                                selected = preset == p,
                                onClick = { preset = p },
                                label = { Text(p.label) },
                            )
                        }
                    }

                    // Optional Brightness / Contrast / Detail Sliders
                    if (showTune) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Fine-tune enhancement", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(
                                    onClick = { brightness = 0f; contrast = 0f; sharpness = 0.5f },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) { Text("Reset") }
                            }
                            TuneSlider("Brightness", brightness, -0.5f..0.5f, "${(brightness * 100).roundToInt()}") { brightness = it }
                            TuneSlider("Contrast", contrast, -0.5f..0.5f, "${(contrast * 100).roundToInt()}") { contrast = it }
                            TuneSlider("Sharpness", sharpness, 0f..1f, "${(sharpness * 100).roundToInt()}%") { sharpness = it }
                        }
                    }

                    HorizontalDivider()

                    // Status + Save Actions
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val msg = working
                        if (msg != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        } else {
                            Text(
                                "Applied to all ${pages.size} page" + if (pages.size == 1) "" else "s",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onDismiss, enabled = working == null) { Text("Cancel") }
                            if (allowPdf) {
                                OutlinedButton(onClick = { finish(true) }, enabled = working == null) {
                                    Text("Save + share PDF")
                                }
                            }
                            Button(onClick = { finish(false) }, enabled = working == null) {
                                Text(saveLabelDynamic)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TuneSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onChange: (Float) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(74.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(valueLabel, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(38.dp))
    }
}

@Composable
private fun QuadCropStage(
    bitmap: Bitmap,
    quad: List<PointF>,
    onQuadChange: (List<PointF>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val handleRadiusPx = with(density) { 14.dp.toPx() }
    val hitRadiusPx = with(density) { 38.dp.toPx() }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val boxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val boxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val scale = min(boxW / bitmap.width.toFloat(), boxH / bitmap.height.toFloat())
        val imgW = bitmap.width * scale
        val imgH = bitmap.height * scale
        val offX = (boxW - imgW) / 2f
        val offY = (boxH - imgH) / 2f

        var activeHandle by remember { mutableIntStateOf(-1) }
        var currentQuad by remember { mutableStateOf(quad) }
        LaunchedEffect(quad) { currentQuad = quad }

        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Crop source",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(imgW, imgH, offX, offY) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            var best = -1
                            var bestD = hitRadiusPx
                            currentQuad.forEachIndexed { idx, p ->
                                val px = offX + p.x * imgW
                                val py = offY + p.y * imgH
                                val d = hypot(pos.x - px, pos.y - py)
                                if (d < bestD) {
                                    bestD = d
                                    best = idx
                                }
                            }
                            activeHandle = best
                        },
                        onDrag = { change, drag ->
                            val idx = activeHandle
                            if (idx !in 0..3) return@detectDragGestures
                            change.consume()
                            val nx = (currentQuad[idx].x + drag.x / imgW).coerceIn(0f, 1f)
                            val ny = (currentQuad[idx].y + drag.y / imgH).coerceIn(0f, 1f)
                            val next = currentQuad.toMutableList()
                            next[idx] = PointF(nx, ny)
                            currentQuad = next
                            onQuadChange(next)
                        },
                        onDragEnd = { activeHandle = -1 },
                        onDragCancel = { activeHandle = -1 },
                    )
                },
        ) {
            if (currentQuad.size != 4) return@Canvas
            val pts = currentQuad.map { Offset(offX + it.x * imgW, offY + it.y * imgH) }
            val path = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                lineTo(pts[1].x, pts[1].y)
                lineTo(pts[2].x, pts[2].y)
                lineTo(pts[3].x, pts[3].y)
                close()
            }
            val accent = Color(0xFF3B6CFF)
            drawPath(path, color = accent.copy(alpha = 0.16f))
            drawPath(
                path,
                color = accent,
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            pts.forEachIndexed { idx, pt ->
                val isActive = idx == activeHandle
                drawCircle(
                    color = Color.White,
                    radius = if (isActive) handleRadiusPx * 1.2f else handleRadiusPx,
                    center = pt,
                )
                drawCircle(
                    color = accent,
                    radius = if (isActive) handleRadiusPx * 1.2f else handleRadiusPx,
                    center = pt,
                    style = Stroke(width = 3.dp.toPx()),
                )
            }
            // Dim outside area softly by drawing frame border around image bounds
            drawRect(
                color = Color.White.copy(alpha = 0.2f),
                topLeft = Offset(offX, offY),
                size = Size(imgW, imgH),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

private fun defaultInsetQuad(): List<PointF> = listOf(
    PointF(0.03f, 0.03f),
    PointF(0.97f, 0.03f),
    PointF(0.97f, 0.97f),
    PointF(0.03f, 0.97f),
)
