package com.anik.notetaker.ui.settings

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.anik.notetaker.BuildConfig
import com.anik.notetaker.MainActivity
import com.anik.notetaker.NoteApp
import com.anik.notetaker.data.AutoBackup
import com.anik.notetaker.data.Exporter
import com.anik.notetaker.ink.PenButtonAction
import com.anik.notetaker.recognition.HandwritingRecognizer
import com.anik.notetaker.ui.ConfirmDialog
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onBack: () -> Unit, onThemeChanged: (Int) -> Unit) {
    val app = NoteApp.instance
    val prefs = app.prefs
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)

    var tools by remember { mutableStateOf(prefs.loadTools()) }
    fun setTools(t: ToolStateUpdate) { tools = t(prefs.loadTools()); prefs.saveTools(tools) }

    var lang by remember { mutableStateOf(prefs.recognitionLang) }
    var recEnabled by remember { mutableStateOf(prefs.recognitionEnabled) }
    var modelStatus by remember { mutableStateOf("Checking…") }
    var keepOn by remember { mutableStateOf(prefs.keepScreenOn) }
    var theme by remember { mutableStateOf(prefs.darkUi) }
    var apiKey by remember { mutableStateOf(prefs.aiApiKey) }
    var model by remember { mutableStateOf(prefs.aiModel) }
    var busy by remember { mutableStateOf<String?>(null) }
    var confirmRestore by remember { mutableStateOf<android.net.Uri?>(null) }

    LaunchedEffect(lang) {
        modelStatus = if (HandwritingRecognizer.isModelReady(lang)) "Downloaded — works offline" else "Not downloaded yet"
    }

    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        busy = "Backing up…"
        scope.launch {
            runCatching { Exporter.backup(context, app.repo, uri) }
                .onSuccess { Toast.makeText(context, "Backup saved", Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(context, "Backup failed: ${it.message}", Toast.LENGTH_LONG).show() }
            busy = null
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> confirmRestore = uri }
    val backupStatus by AutoBackup.status.collectAsState()
    var autoOn by remember { mutableStateOf(prefs.autoBackup) }
    var folderName by remember { mutableStateOf(AutoBackup.folderName(context, prefs)) }
    LaunchedEffect(Unit) { AutoBackup.refresh(prefs) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            runCatching { AutoBackup.setFolder(context, prefs, tree) }
                .onSuccess {
                    autoOn = true
                    folderName = AutoBackup.folderName(context, prefs)
                    scope.launch { AutoBackup.runNow(context, app.repo, prefs) }
                }
                .onFailure { Toast.makeText(context, "Can't use that folder: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 760.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
            }
            busy?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

            if (com.anik.notetaker.collab.Account.available) Section("Account (live collaboration)") {
                val account = com.anik.notetaker.collab.Account
                val user by account.user.collectAsState()
                val activity = androidx.activity.compose.LocalActivity.current
                var signing by remember { mutableStateOf(false) }
                val u = user
                if (u == null) {
                    Text("Sign in with Google to see your shared notebooks (also the ones made on the website) and show your name to collaborators.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Button(enabled = !signing && activity != null, onClick = {
                            signing = true
                            scope.launch {
                                runCatching { account.signIn(activity!!) }
                                    .onSuccess { res ->
                                        if (res == com.anik.notetaker.collab.Account.SignInResult.SIGNED_IN) {
                                            Toast.makeText(context, "Signed in as ${account.user.value?.name}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .onFailure { e ->
                                        if (e !is androidx.credentials.exceptions.GetCredentialCancellationException)
                                            Toast.makeText(context, "Sign-in failed: ${e.message}", Toast.LENGTH_LONG).show()
                                    }
                                signing = false
                            }
                        }) { Text(if (signing) "Signing in…" else "Sign in with Google") }
                        androidx.compose.material3.TextButton(enabled = !signing && activity != null, onClick = {
                            runCatching { account.openBrowserSignIn(activity!!) }
                                .onFailure { Toast.makeText(context, "Sign-in failed: ${it.message}", Toast.LENGTH_LONG).show() }
                        }) { Text("Use browser") }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(u.name, style = MaterialTheme.typography.bodyLarge)
                            Text(u.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        androidx.compose.material3.TextButton(onClick = { account.signOut() }) { Text("Sign out") }
                    }
                }
            }

            Section("Pen & touch") {
                Toggle("Draw with finger", "Off = palm rejection: fingers only scroll and zoom, the pen writes.", tools.fingerDrawing) {
                    setTools { t -> t.copy(fingerDrawing = it) }
                }
                Toggle("Erase with finger", "Rub with one finger to erase while the pen writes. Two fingers scroll and zoom.", tools.fingerErase) {
                    setTools { t -> t.copy(fingerErase = it) }
                }
                Toggle("Hold to make shapes", "Pause at the end of a stroke to snap it into a clean line, circle, rectangle…", tools.holdToShape) {
                    setTools { t -> t.copy(holdToShape = it) }
                }
                Toggle("Two-finger tap = undo, three-finger tap = redo", null, tools.tapGestures) {
                    setTools { t -> t.copy(tapGestures = it) }
                }
                Text("Pen side button: click = switch to this tool and back · hold while writing = use it temporarily",
                    style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    PenButtonAction.entries.forEachIndexed { i, a ->
                        SegmentedButton(tools.buttonAction == a, { setTools { t -> t.copy(buttonAction = a) } },
                            SegmentedButtonDefaults.itemShape(i, PenButtonAction.entries.size)) { Text(a.label) }
                    }
                }
                Text("Note: HyperOS keeps the Xiaomi Focus Pen's buttons for its own Mi Canvas, Screenshot and Spotlight " +
                    "shortcuts, so apps can't receive them. This setting applies to pens whose side button Android reports " +
                    "to apps. With the Focus Pen, turn on “Erase with finger” above for instant erasing.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Section("Handwriting recognition (search & convert to text)") {
                Toggle("Index handwriting for search", "Runs on-device a few seconds after you write.", recEnabled) {
                    recEnabled = it; prefs.recognitionEnabled = it
                }
                var langMenu by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Language: ", style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { langMenu = true }) {
                        Text(HandwritingRecognizer.languages.firstOrNull { it.first == lang }?.second ?: lang)
                    }
                    DropdownMenu(langMenu, { langMenu = false }) {
                        HandwritingRecognizer.languages.forEach { (tag, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { langMenu = false; lang = tag; prefs.recognitionLang = tag })
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(modelStatus, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        modelStatus = "Downloading (~20 MB)…"
                        scope.launch {
                            modelStatus = if (runCatching { HandwritingRecognizer.ensureModel(lang) }.getOrDefault(false))
                                "Downloaded — works offline" else "Download failed (check internet)"
                        }
                    }) { Text("Download model") }
                }
            }

            Section("Display") {
                Toggle("Keep screen on while writing", null, keepOn) { keepOn = it; prefs.keepScreenOn = it }
                Text("App theme", style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("System", "Light", "Dark").forEachIndexed { i, label ->
                        SegmentedButton(theme == i, { theme = i; prefs.darkUi = i; onThemeChanged(i) },
                            SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
                    }
                }
            }

            Section("AI study assistant") {
                Text("Uses Claude through your own Anthropic API key (console.anthropic.com). Page text is sent only when you tap an AI action.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(apiKey, { apiKey = it; prefs.aiApiKey = it }, label = { Text("Anthropic API key") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(model, { model = it; prefs.aiModel = it }, label = { Text("Model") },
                    supportingText = { Text("Default claude-opus-5-5. claude-haiku-5-5 is much cheaper for quick summaries.") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            }

            Section("Automatic backup") {
                Toggle("Back up every day", "Saves a full copy into a folder you choose (keeps the latest 5). " +
                    "Pick a Google Drive folder to keep it off the tablet.", autoOn && prefs.backupFolder.isNotBlank()) { on ->
                    if (on && prefs.backupFolder.isBlank()) pickFolder.launch(null)
                    else { autoOn = on; prefs.autoBackup = on }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Folder: " + (folderName ?: "not chosen"), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            when (val st = backupStatus) {
                                AutoBackup.Status.NotSetUp -> "No backup yet"
                                AutoBackup.Status.Running -> "Backing up now…"
                                is AutoBackup.Status.Done -> "Last backup: " + com.anik.notetaker.ui.relativeTime(st.time)
                                is AutoBackup.Status.Failed -> "Last attempt failed: ${st.message}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (backupStatus is AutoBackup.Status.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = { pickFolder.launch(null) }) { Text(if (folderName == null) "Choose folder" else "Change") }
                    Button(onClick = { scope.launch { AutoBackup.runNow(context, app.repo, prefs) } },
                        enabled = prefs.backupFolder.isNotBlank() && backupStatus !is AutoBackup.Status.Running) { Text("Back up now") }
                }
            }

            Section("Manual backup & restore") {
                Text("Saves every notebook, PDF, image and setting into one .zip. Choose Google Drive in the save dialog for an off-device copy.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                        backup.launch("NoteTaker-backup-$date.zip")
                    }) { Text("Back up now") }
                    OutlinedButton(onClick = { restore.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text("Restore from backup…") }
                }
            }

            Text("NoteTaker ${BuildConfig.VERSION_NAME} · made for Xiaomi Pad 7 + Focus Pen",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
        }
    }

    confirmRestore?.let { uri ->
        ConfirmDialog(
            "Restore backup?",
            "This replaces ALL current notebooks with the backup. A safety copy of the current library is kept inside the app.",
            confirm = "Restore",
            onDismiss = { confirmRestore = null },
        ) {
            busy = "Restoring…"
            scope.launch {
                runCatching { Exporter.restore(context, app.repo, uri) }
                    .onSuccess {
                        // Restart so the database reopens with the restored data.
                        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        context.startActivity(intent)
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                    .onFailure {
                        busy = null
                        Toast.makeText(context, "Restore failed: ${it.message}", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }
}

private typealias ToolStateUpdate = (com.anik.notetaker.ink.ToolState) -> com.anik.notetaker.ink.ToolState

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 18.dp, top = 6.dp))
    androidx.compose.material3.Surface(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content()
        }
    }
}

@Composable
private fun Toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked, onChange)
    }
}
