package com.anik.notetaker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.anik.notetaker.data.CoverColors
import com.anik.notetaker.data.PageSizes
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.data.Template
import com.anik.notetaker.ink.Templates

@Composable
fun ColorDot(color: Int, selected: Boolean, size: Dp = 30.dp, onClick: () -> Unit) {
    val c = Color(color)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(c)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            val light = (0.299 * c.red + 0.587 * c.green + 0.114 * c.blue) > 0.6
            Icon(Icons.Default.Check, null, tint = if (light) Color.Black else Color.White, modifier = Modifier.size(size * 0.5f))
        }
    }
}

/** Mini page preview of a template on a paper colour. */
@Composable
fun TemplatePreview(template: Template, paper: Int, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit = {}) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.clickable(onClick = onClick)) {
        Canvas(
            Modifier
                .width(74.dp)
                .aspectRatio(PageSizes.A4_W / PageSizes.A4_H)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(paper))
                .border(
                    if (selected) 2.5.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(6.dp),
                )
        ) {
            val s = size.width / PageSizes.A4_W
            drawContext.canvas.nativeCanvas.apply {
                save()
                scale(s, s)
                Templates.draw(this, template, paper, PageSizes.A4_W, PageSizes.A4_H)
                restore()
            }
        }
        Text(template.label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TemplatePicker(template: Template, paper: Int, onTemplate: (Template) -> Unit, onPaper: (Int) -> Unit) {
    Text("Paper", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(6.dp))
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PaperColors.all.forEach { ColorDot(it, it == paper) { onPaper(it) } }
        }
    }
    Spacer(Modifier.height(14.dp))
    Text("Template", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Template.entries.forEach { t -> TemplatePreview(t, paper, selected = t == template) { onTemplate(t) } }
    }
}

data class NewNotebookSpec(
    val title: String,
    val template: Template,
    val paper: Int,
    val size: PageSizes.Size,
    val cover: Int,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewNotebookDialog(onDismiss: () -> Unit, onCreate: (NewNotebookSpec) -> Unit) {
    var title by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(Template.LINED) }
    var paper by remember { mutableIntStateOf(PaperColors.WHITE) }
    var size by remember { mutableStateOf(PageSizes.all.first()) }
    var cover by remember { mutableIntStateOf(CoverColors.all.first()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New notebook") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    title, { title = it }, label = { Text("Title") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Spacer(Modifier.height(14.dp))
                Text("Cover", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                @OptIn(ExperimentalMaterial3Api::class)
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CoverColors.all.forEach { ColorDot(it, it == cover) { cover = it } }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text("Page size", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageSizes.all.forEach { s -> FilterChip(s == size, { size = s }, label = { Text(s.label) }) }
                }
                Spacer(Modifier.height(10.dp))
                TemplatePicker(template, paper, { template = it }, { paper = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(NewNotebookSpec(title.trim(), template, paper, size, cover)) }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun TextPromptDialog(title: String, initial: String, label: String = "Name", onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmDialog(title: String, message: String, confirm: String = "Delete", onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** HSV colour picker with hex entry. */
@Composable
fun ColorPickerDialog(initial: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial, it) } }
    var h by remember { mutableFloatStateOf(hsv[0]) }
    var s by remember { mutableFloatStateOf(hsv[1]) }
    var v by remember { mutableFloatStateOf(hsv[2]) }
    val color = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))
    var hex by remember(color) { mutableStateOf(String.format("%06X", color and 0xFFFFFF)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom colour") },
        text = {
            Column {
                Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(Color(color)))
                Spacer(Modifier.height(12.dp))
                Text("Hue", style = MaterialTheme.typography.labelMedium)
                Box(
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(
                        Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) })
                    )
                )
                Slider(h, { h = it }, valueRange = 0f..359f)
                Text("Saturation", style = MaterialTheme.typography.labelMedium)
                Slider(s, { s = it })
                Text("Brightness", style = MaterialTheme.typography.labelMedium)
                Slider(v, { v = it })
                OutlinedTextField(
                    hex,
                    { t ->
                        hex = t.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                        if (hex.length == 6) {
                            val c = (0xFF000000 or hex.toLong(16)).toInt()
                            val out = FloatArray(3)
                            android.graphics.Color.colorToHSV(c, out)
                            h = out[0]; s = out[1]; v = out[2]
                        }
                    },
                    label = { Text("Hex") }, prefix = { Text("#") }, singleLine = true,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(Color(color).toArgb()) }) { Text("Use colour") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

fun relativeTime(ms: Long): String {
    val d = System.currentTimeMillis() - ms
    return when {
        d < 60_000 -> "just now"
        d < 3_600_000 -> "${d / 60_000} min ago"
        d < 86_400_000 -> "${d / 3_600_000} h ago"
        d < 7 * 86_400_000L -> "${d / 86_400_000} d ago"
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(ms))
    }
}
