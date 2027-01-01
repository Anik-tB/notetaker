package com.anik.notetaker.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.LocalActivity
import com.anik.notetaker.ui.openInBrowser
import com.anik.notetaker.collab.Account
import com.anik.notetaker.collab.CollabStore
import com.anik.notetaker.collab.Supabase
import kotlinx.coroutines.launch
import org.json.JSONArray

private data class SharedBoard(val code: String, val title: String, val pages: Int, val people: List<String>)

/** "Shared notebooks": the signed-in account's notebooks (from the web or other devices) + join by code. */
@Composable
fun SharedNotebooksDialog(onDismiss: () -> Unit, onOpen: (code: String) -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val user by Account.user.collectAsState()
    var code by remember { mutableStateOf("") }
    var boards by remember { mutableStateOf<List<SharedBoard>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var signing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runCatching {
            val clipMgr = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clipText = clipMgr?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            val parsed = clipText?.let { CollabStore.parseCode(it) }
            if (parsed != null && code.isBlank()) {
                code = parsed
            }
        }
    }

    LaunchedEffect(user) {
        if (user == null) return@LaunchedEffect
        error = null
        runCatching {
            val a = JSONArray(Supabase.rpc("nt_my_boards", org.json.JSONObject()))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val people = o.optJSONArray("people")?.let { p -> (0 until p.length()).mapNotNull { p.getJSONObject(it).optString("name").ifBlank { null } } } ?: emptyList()
                SharedBoard(o.getString("code"), o.optString("title", "Untitled"), o.optInt("pages"), people)
            }
        }.onSuccess { boards = it }.onFailure { error = it.message }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Shared notebooks") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(code, { code = it }, label = { Text("Code or link") }, singleLine = true, modifier = Modifier.weight(1f))
                    val viewCode = CollabStore.parseViewCode(code)
                    TextButton(enabled = viewCode != null || CollabStore.parseCode(code) != null, onClick = {
                        if (viewCode != null) {
                            runCatching { context.openInBrowser(com.anik.notetaker.collab.CollabSession.shareLink(viewCode)) }
                                .onFailure { error = "Open this view-only link in a browser" }
                        } else CollabStore.parseCode(code)?.let(onOpen)
                    }) { Text(if (viewCode != null) "View" else "Join") }
                }
                if (user == null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text("Sign in with Google to automatically see all your web live notebooks here.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(
                            enabled = !signing && activity != null,
                            onClick = {
                                signing = true
                                error = null
                                scope.launch {
                                    runCatching { Account.signIn(activity!!) }
                                        .onFailure { e ->
                                            if (e !is androidx.credentials.exceptions.GetCredentialCancellationException) {
                                                error = e.message
                                            }
                                        }
                                    signing = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (signing) "Signing in…" else "Sign in with Google")
                        }
                        TextButton(
                            enabled = !signing && activity != null,
                            onClick = {
                                error = null
                                runCatching { Account.openBrowserSignIn(activity!!) }
                                    .onFailure { error = it.message }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Sign in via browser")
                        }
                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } else {
                    Text("Your notebooks · ${user?.email}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    val list = boards
                    when {
                        error != null -> Text("Couldn't load: $error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        list == null -> CircularProgressIndicator(Modifier.padding(8.dp))
                        list.isEmpty() -> Text("Nothing yet. Notebooks you create or open (here or on the website) appear here.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(list, key = { it.code }) { b ->
                                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth().clickable { onOpen(b.code) }) {
                                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                        Text(b.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val with = if (b.people.isEmpty()) "" else " · with " + b.people.take(3).joinToString(", ") { it.substringBefore(' ') }
                                        Text("${b.pages} page${if (b.pages == 1) "" else "s"}$with", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
