package com.anik.notetaker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.anik.notetaker.ui.openInBrowser
import com.anik.notetaker.collab.CollabSession
import com.anik.notetaker.collab.CollabStore
import com.anik.notetaker.ui.NoteTheme
import com.anik.notetaker.ui.editor.EditorScreen
import com.anik.notetaker.ui.library.LibraryScreen
import com.anik.notetaker.ui.settings.SettingsScreen
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Library : Screen
    data class Editor(val notebookId: Long, val pageId: Long? = null) : Screen
    data class Settings(val back: Screen) : Screen
}

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.Library)
    private var busy by mutableStateOf(false)
    private var themeMode by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        enforceHighRefreshRate()
        val app = NoteApp.instance
        themeMode = app.prefs.darkUi
        savedInstanceState?.getLong("openNotebook", -1L)?.takeIf { it > 0 }?.let { screen = Screen.Editor(it) }
        handleIntent(intent)

        setContent {
            NoteTheme(themeMode) {
                Surface(Modifier.fillMaxSize()) {
                    when (val s = screen) {
                        Screen.Library -> LibraryScreen(
                            onOpen = { id, page -> screen = Screen.Editor(id, page) },
                            onSettings = { screen = Screen.Settings(Screen.Library) },
                        )
                        is Screen.Editor -> EditorScreen(
                            notebookId = s.notebookId,
                            startPageId = s.pageId,
                            onClose = { screen = Screen.Library },
                            onSettings = { screen = Screen.Settings(Screen.Editor(s.notebookId)) },
                        )
                        is Screen.Settings -> SettingsScreen(
                            onBack = { screen = s.back },
                            onThemeChanged = { themeMode = it },
                        )
                    }
                    if (busy) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        enforceHighRefreshRate()
    }

    private fun enforceHighRefreshRate() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val maxMode = display?.supportedModes?.maxByOrNull { it.refreshRate }
            if (maxMode != null) {
                val lp = window.attributes
                lp.preferredDisplayModeId = maxMode.modeId
                lp.preferredRefreshRate = maxMode.refreshRate
                window.attributes = lp
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (KeyBus.handler?.invoke(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        (screen as? Screen.Editor)?.let { outState.putLong("openNotebook", it.notebookId) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Handle deep links (collab live links) and PDF imports ("Open with NoteTaker"). */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val uri: Uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        } ?: return
        intent.action = null

        val frag = uri.encodedFragment.orEmpty()
        val query = uri.encodedQuery.orEmpty()
        val isOAuth = uri.path == "/auth" ||
            frag.contains("access_token=") || frag.contains("nt_auth=1") ||
            frag.contains("error=") || frag.contains("error_description=") ||
            query.contains("error=") || query.contains("error_description=")
        if (isOAuth) {
            busy = true
            lifecycleScope.launch {
                runCatching { com.anik.notetaker.collab.Account.completeOAuth(uri) }
                    .onSuccess { u ->
                        Toast.makeText(this@MainActivity, "Signed in as ${u.name}", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { e ->
                        Toast.makeText(this@MainActivity, "Sign-in failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                busy = false
            }
            return
        }

        val uriStr = uri.toString()
        val collabCode = CollabStore.parseCode(uriStr) ?: uri.fragment?.let { CollabStore.parseCode(it) }

        val viewCode = CollabStore.parseViewCode(uriStr)
        if (viewCode != null) {
            runCatching { openInBrowser(CollabSession.shareLink(viewCode)) }
                .onFailure { Toast.makeText(this, "Open this view-only link in a browser", Toast.LENGTH_LONG).show() }
            return
        }

        if (collabCode != null && (uri.host?.contains("workers.dev") == true || uri.scheme == "notetaker" || !uriStr.lowercase().endsWith(".pdf"))) {
            busy = true
            lifecycleScope.launch {
                val repo = NoteApp.instance.repo
                runCatching {
                    CollabSession.localNotebook(repo, collabCode) ?: CollabSession.join(repo, collabCode)
                }.onSuccess { id ->
                    screen = Screen.Editor(id)
                    Toast.makeText(this@MainActivity, "Joined live notebook", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this@MainActivity, "Couldn't open live notebook: ${it.message}", Toast.LENGTH_LONG).show()
                }
                busy = false
            }
            return
        }

        busy = true
        lifecycleScope.launch {
            runCatching { NoteApp.instance.repo.importPdf(uri, null) }
                .onSuccess { screen = Screen.Editor(it) }
                .onFailure { Toast.makeText(this@MainActivity, "Couldn't open PDF: ${it.message}", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }
}
