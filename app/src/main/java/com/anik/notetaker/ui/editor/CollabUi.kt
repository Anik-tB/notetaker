package com.anik.notetaker.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.VerticalDivider
import com.anik.notetaker.collab.CollabSession
import com.anik.notetaker.collab.Supabase
import com.anik.notetaker.ui.isAppDark
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.json.JSONTokener

/** Avatars and status of everyone in the notebook, positioned bottom-right of the screen. Tap one to follow them. */
@Composable
fun CollabPresence(collab: CollabSession?, onOpen: () -> Unit) {
    val isDark = isAppDark
    val status = collab?.status?.collectAsState()?.value
    val peers = collab?.peers?.collectAsState()?.value.orEmpty()
    val following = collab?.following?.collectAsState()?.value

    Surface(
        shape = CircleShape,
        color = if (isDark) Color(0xF01E2026) else Color(0xF8FFFFFF),
        shadowElevation = if (isDark) 4.dp else 6.dp,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, if (isDark) Color(0x2EFFFFFF) else Color(0x18000000))
    ) {
        Row(
            Modifier
                .height(38.dp)
                .clickable(onClick = onOpen)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (collab != null && status != null) {
                val (dotColor, label) = when (status) {
                    CollabSession.Status.LIVE -> Color(0xFF10B981) to "Live Collab"
                    CollabSession.Status.CONNECTING -> Color(0xFFF59E0B) to "Connecting"
                    CollabSession.Status.OFFLINE -> Color(0xFF9CA3AF) to "Offline"
                    CollabSession.Status.MISSING -> Color(0xFFEF4444) to "Not found"
                }

                // Glowing pulse indicator for LIVE
                Box(contentAlignment = Alignment.Center) {
                    if (status == CollabSession.Status.LIVE) {
                        Box(
                            Modifier
                                .size(14.dp)
                                .background(dotColor.copy(alpha = 0.25f), CircleShape)
                        )
                    }
                    Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                }

                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (peers.isNotEmpty()) {
                    VerticalDivider(Modifier.height(18.dp).padding(horizontal = 2.dp))
                    for (p in peers.take(5)) {
                        val sel = following == p.id
                        Box(
                            Modifier
                                .size(24.dp)
                                .border(if (sel) 2.dp else 0.dp, if (sel) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
                                .padding(if (sel) 2.dp else 0.dp)
                                .background(Color(p.color), CircleShape)
                                .clickable { collab.follow(if (sel) null else p.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                p.name.trim().take(1).uppercase().ifBlank { "?" },
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                following?.let { id ->
                    val name = peers.firstOrNull { it.id == id }?.name ?: return@let
                    Text(
                        "Following $name",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { collab.follow(null) }.padding(start = 2.dp)
                    )
                }
            } else {
                // Inactive / Start Collaboration pill
                Icon(
                    LiveCollabIcon,
                    contentDescription = "Live collaboration",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    "Collaborate",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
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
                    ViewLink(collab)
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

/** A second link that shows everything live but can't change anything, for a class for example. */
@Composable
private fun ViewLink(collab: CollabSession) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember(collab) { mutableStateOf<String?>(null) }
    var busy by remember(collab) { mutableStateOf(true) }
    var error by remember(collab) { mutableStateOf<String?>(null) }

    /** [on] null only asks for the link, true makes one, false turns it off. */
    suspend fun update(on: Boolean?) {
        busy = true
        runCatching {
            val args = JSONObject().put("p_code", collab.code).put("p_on", on ?: JSONObject.NULL)
            val code = JSONTokener(Supabase.rpc("nt_view_link", args)).nextValue() as? String
            code?.let(CollabSession::shareLink)
        }.onSuccess { link = it; error = null }
            .onFailure { error = "Couldn't reach the server for the view-only link." }
        busy = false
    }
    LaunchedEffect(collab) { update(null) }

    Text("View-only link", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(error ?: if (link == null) "Let people watch in their browser without being able to change anything."
        else "People with this link see everything live but can't change it.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val current = link
        if (current == null) {
            TextButton(enabled = !busy, onClick = { scope.launch { update(true) } }) { Text("Create view-only link") }
        } else {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, current)
                context.startActivity(Intent.createChooser(send, "Share view-only link"))
            }) { Text("Share…") }
            TextButton(onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("NoteTaker view-only link", current))
            }) { Text("Copy") }
            TextButton(enabled = !busy, onClick = { scope.launch { update(false) } }) {
                Text("Turn off", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
