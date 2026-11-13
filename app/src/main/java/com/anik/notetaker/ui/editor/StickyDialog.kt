package com.anik.notetaker.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anik.notetaker.data.PaperColors
import com.anik.notetaker.ink.StickyItem

/** Edit a sticky note: text and colour. Same colours as the web app. */
@Composable
fun StickyDialog(item: StickyItem, onSave: (text: String, color: Int) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(item.text) }
    var color by remember { mutableIntStateOf(item.color) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val ink = if (PaperColors.isDark(color)) Color.White else Color(0xFF1D1F24)
    AlertDialog(
        onDismissRequest = { onSave(text, color) },
        title = { Text("Sticky note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TextField(
                    text, { text = it.take(2000) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp).focusRequester(focus),
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = ink, textAlign = TextAlign.Center,
                        fontSize = if (item.font == com.anik.notetaker.ink.Fonts.HAND) 24.sp else 20.sp,
                        fontFamily = if (item.font == com.anik.notetaker.ink.Fonts.HAND) com.anik.notetaker.ui.HandFont else null),
                    placeholder = { Text("Write something…", color = ink.copy(alpha = 0.5f)) },
                    shape = RoundedCornerShape(10.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color(color), unfocusedContainerColor = Color(color),
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = ink,
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in StickyItem.COLORS) {
                        Box(
                            Modifier.size(30.dp).background(Color(c), RoundedCornerShape(7.dp))
                                .border(if (c == color) 2.5.dp else 1.dp, if (c == color) MaterialTheme.colorScheme.primary else Color(0x33000000), RoundedCornerShape(7.dp))
                                .clickable { color = c },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text, color) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
    )
}
