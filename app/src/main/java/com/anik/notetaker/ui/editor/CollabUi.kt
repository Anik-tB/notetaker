package com.anik.notetaker.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anik.notetaker.collab.CollabSession
import com.anik.notetaker.collab.Supabase

/** Avatars and status of everyone in the notebook, positioned bottom-right of the screen. Tap one to follow them. */
@Composable
fun CollabPresence(collab: CollabSession, onOpen: () -> Unit) {
    val status by collab.status.collectAsState()
    val peers by collab.peers.collectAsState()
    val following by collab.following.collectAsState()
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    Surface(
        shape = CircleShape,
        color = if (isDark) Color(0xD81A1D24) else Color(0xEBFFFFFF),
        shadowElevation = 8.dp,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (isDark) Color(0x28FFFFFF) else Color(0x66FFFFFF))
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val (dot, label) = when (status) {
                CollabSession.Status.LIVE -> Color(0xFF2BA36B) to "Live"
                CollabSession.Status.CONNECTING -> Color(0xFFF29D38) to "Connecting"
                CollabSession.Status.OFFLINE -> Color(0xFF9AA0A6) to "Offline"
                CollabSession.Status.MISSING -> Color(0xFFE0504D) to "Not found"
            }
            Row(Modifier.clickable(onClick = onOpen).padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(dot, CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
            }
            for (p in peers.take(6)) {
                val sel = following == p.id
                Box(
                    Modifier.size(26.dp)
                        .border(if (sel) 2.dp else 0.dp, if (sel) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
                        .padding(if (sel) 2.dp else 0.dp)
                        .background(Color(p.color), CircleShape)
                        .clickable { collab.follow(if (sel) null else p.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(p.name.trim().take(1).uppercase().ifBlank { "?" }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
            following?.let { id ->
                val name = peers.firstOrNull { it.id == id }?.name ?: return@let
                Text("Following $name", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { collab.follow(null) }.padding(end = 4.dp))
            }
        }
    }
}

/** Start sharing, or show the code/link of a notebook that's already shared. */
@Composable
fun CollabDialog(
    collab: CollabSession?,
    name: String,
    starting: Boolean,
    onStart: (name: String) -> Unit,
    onRename: (String) -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var myName by remember { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (collab == null) "Collaborate live" else "Shared notebook") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!Supabase.configured) {
                    Text("Live collaboration isn't set up in this build yet: add the Supabase URL and key to collab/CollabConfig.kt.")
                    return@Column
                }
                OutlinedTextField(myName, { myName = it.take(24) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (collab == null) {
                    Text("Anyone with the link can see and write in this notebook in real time: from a browser, or from this app with the code.",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("Ink, text, images and PDF/scan pages are all shared. Handwriting search and AI stay on this device.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (starting) LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    val progress by collab.progress.collectAsState()
                    progress?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Text("Code", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SelectionContainer {
                        Text(collab.code.chunked(4).joinToString(" "), fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.headlineSmall)
                    }
                    if (collab.link != collab.code) {
                        Text("Link", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SelectionContainer { Text(collab.link, style = MaterialTheme.typography.bodyMedium) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("NoteTaker link", collab.link))
                        }) { Text("Copy link") }
                        TextButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, "Write with me live: ${collab.link}")
                            context.startActivity(Intent.createChooser(send, "Share link"))
                        }) { Text("Share…") }
                    }
                    Spacer(Modifier.height(2.dp))
                    TextButton(onClick = onStop) { Text("Stop sharing on this device", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            if (Supabase.configured && collab == null) {
                TextButton(enabled = !starting && myName.isNotBlank(), onClick = { onStart(myName) }) { Text("Start sharing") }
            } else {
                TextButton(onClick = { if (myName.isNotBlank() && myName != name) onRename(myName); onDismiss() }) { Text("Done") }
            }
        },
        dismissButton = { if (collab == null) TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
