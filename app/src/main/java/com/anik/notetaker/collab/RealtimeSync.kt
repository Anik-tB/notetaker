package com.anik.notetaker.collab

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.anik.notetaker.NoteApp
import com.anik.notetaker.data.Notebook
import com.anik.notetaker.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Realtime WebSocket synchronization between Web and Tablet.
 * Connects to Phoenix topic "user-{userId}" over WebSocket so that any notebook
 * created, opened, or renamed on the Web is synced to the Tablet in real time (zero lag).
 */
object RealtimeSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var channel: RealtimeChannel? = null
    private var currentUserId: String? = null

    private val _liveActive = MutableStateFlow(false)
    val liveActive: StateFlow<Boolean> = _liveActive

    fun init() {
        scope.launch {
            Account.user.collect { user ->
                if (user == null) {
                    channel?.close()
                    channel = null
                    currentUserId = null
                    _liveActive.value = false
                } else if (user.id != currentUserId) {
                    currentUserId = user.id
                    startChannel(user.id)
                }
            }
        }
    }

    private fun startChannel(userId: String) {
        channel?.close()
        val topic = "user-$userId"
        val ch = RealtimeChannel(
            topic = topic,
            onBroadcast = { event, payload ->
                handleBroadcast(event, payload)
            },
            onStatus = { connected ->
                _liveActive.value = connected
                Log.d("NoteTaker", "RealtimeSync WebSocket status: connected=$connected")
            }
        )
        channel = ch
        ch.connect()
    }

    private fun handleBroadcast(event: String, payload: JSONObject) {
        val repo = NoteApp.instance.repo
        val context = NoteApp.instance.applicationContext
        scope.launch {
            when (event) {
                "board_added", "board_sync" -> {
                    val code = payload.optString("code")
                    val title = payload.optString("title", "Shared notebook")
                    if (code.isNotBlank()) {
                        val localId = CollabSession.localNotebook(repo, code)
                        if (localId == null) {
                            runCatching {
                                CollabSession.join(repo, code)
                            }.onSuccess {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Live notebook synced from Web: $title", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure {
                                Log.e("NoteTaker", "Failed to join live board $code", it)
                            }
                        } else {
                            val nb = repo.dao.notebook(localId)
                            if (nb != null && title.isNotBlank() && title != "Untitled" && nb.title != title) {
                                repo.renameNotebook(nb, title)
                            }
                            runCatching {
                                val active = CollabSession.activeSession(localId)
                                if (active != null) {
                                    active.requestSync(forceFull = true)
                                } else {
                                    CollabSession.syncBackground(repo, localId, code)
                                }
                            }
                        }
                    }
                }
                "board_renamed" -> {
                    val code = payload.optString("code")
                    val title = payload.optString("title")
                    if (code.isNotBlank() && title.isNotBlank()) {
                        val localId = CollabSession.localNotebook(repo, code)
                        if (localId != null) {
                            val nb = repo.dao.notebook(localId)
                            if (nb != null && nb.title != title) {
                                repo.renameNotebook(nb, title)
                            }
                        }
                    }
                }
                "board_removed" -> {
                    val code = payload.optString("code")
                    if (code.isNotBlank()) {
                        val localId = CollabSession.localNotebook(repo, code)
                        if (localId != null) {
                            val nb = repo.dao.notebook(localId)
                            if (nb != null && !nb.trashed) {
                                repo.trash(nb)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Broadcasts to Web over WebSocket that a notebook was created or joined. */
    fun broadcastBoardAdded(code: String, title: String) {
        scope.launch {
            val payload = JSONObject().put("code", code).put("title", title)
            channel?.send("board_added", payload)
        }
    }

    /** Broadcasts to Web over WebSocket that a notebook was renamed. */
    fun broadcastBoardRenamed(code: String, title: String) {
        scope.launch {
            val payload = JSONObject().put("code", code).put("title", title)
            channel?.send("board_renamed", payload)
        }
    }

    /** Broadcasts to Web over WebSocket that a notebook was removed. */
    fun broadcastBoardRemoved(code: String) {
        scope.launch {
            val payload = JSONObject().put("code", code)
            channel?.send("board_removed", payload)
        }
    }
}
