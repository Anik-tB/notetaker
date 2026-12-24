package com.anik.notetaker

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.launch
import com.anik.notetaker.data.NoteDatabase
import com.anik.notetaker.data.Repository
import com.anik.notetaker.ink.EraserMode
import com.anik.notetaker.ink.PenButtonAction
import com.anik.notetaker.ink.PenKind
import com.anik.notetaker.ink.Tool
import com.anik.notetaker.ink.ToolState

class NoteApp : Application() {
    lateinit var repo: Repository
        private set
    lateinit var prefs: Prefs
        private set

    /** Outlives screens: used to finish saving after the editor closes. */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        instance = this
        repo = Repository(this, NoteDatabase.create(this))
        prefs = Prefs(getSharedPreferences("settings", Context.MODE_PRIVATE))
        com.anik.notetaker.collab.CollabConfig.init(this)
        com.anik.notetaker.collab.Account.init(this)
        com.anik.notetaker.collab.RealtimeSync.init()
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (com.anik.notetaker.collab.CollabConfig.refreshRemote()) {
                com.anik.notetaker.collab.RealtimeSync.reconnect()
            }
        }
        // Daily automatic backup, a few seconds after start so it never slows the launch.
        appScope.launch {
            kotlinx.coroutines.delay(8000)
            com.anik.notetaker.data.AutoBackup.runIfDue(this@NoteApp, repo, prefs)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::repo.isInitialized) repo.trimMemory(level)
        com.anik.notetaker.ink.EditorSession.trimAll(level)
        com.anik.notetaker.ui.library.trimLibraryThumbCache(level)
        com.anik.notetaker.data.PdfSource.trimCache(level)
        if (isSevereMemoryTrim(level)) {
            appScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                com.anik.notetaker.data.PdfSource.trimMemory(level)
                com.anik.notetaker.recognition.HandwritingRecognizer.trimMemory(
                    clearCache = isCriticalMemoryEviction(level),
                )
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        @Suppress("DEPRECATION")
        onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }

    companion object {
        lateinit var instance: NoteApp
            private set
    }
}

/** App settings + last used tools, so the pen is exactly as you left it. */
class Prefs(private val sp: SharedPreferences) {

    fun loadTools(): ToolState {
        val d = ToolState()
        return ToolState(
            tool = Tool.entries.getOrElse(sp.getInt("tool", d.tool.ordinal)) { d.tool }
                .let { if (it == Tool.LASER || it == Tool.TEXT) Tool.PEN else it },
            penKind = PenKind.of(sp.getInt("penKind", d.penKind.ordinal)),
            penColor = sp.getInt("penColor", d.penColor),
            penSize = sp.getFloat("penSize", d.penSize),
            highlighterColor = sp.getInt("hlColor", d.highlighterColor),
            highlighterSize = sp.getFloat("hlSize", d.highlighterSize),
            eraserMode = EraserMode.entries.getOrElse(sp.getInt("eraserMode", 0)) { d.eraserMode },
            eraserSize = sp.getFloat("eraserSize", d.eraserSize),
            eraseHighlighterOnly = sp.getBoolean("eraseHlOnly", false),
            holdToShape = sp.getBoolean("holdToShape", true),
            fingerDrawing = sp.getBoolean("fingerDrawing", false),
            buttonAction = PenButtonAction.entries.getOrElse(sp.getInt("buttonAction", 0)) { d.buttonAction },
            tapGestures = sp.getBoolean("tapGestures", true),
            fingerErase = sp.getBoolean("fingerErase", false),
            scribbleEnabled = sp.getBoolean("scribbleEnabled", false),
        )
    }

    fun saveTools(t: ToolState) = sp.edit {
        putInt("tool", t.tool.ordinal)
        putInt("penKind", t.penKind.ordinal)
        putInt("penColor", t.penColor)
        putFloat("penSize", t.penSize)
        putInt("hlColor", t.highlighterColor)
        putFloat("hlSize", t.highlighterSize)
        putInt("eraserMode", t.eraserMode.ordinal)
        putFloat("eraserSize", t.eraserSize)
        putBoolean("eraseHlOnly", t.eraseHighlighterOnly)
        putBoolean("holdToShape", t.holdToShape)
        putBoolean("fingerDrawing", t.fingerDrawing)
        putInt("buttonAction", t.buttonAction.ordinal)
        putBoolean("tapGestures", t.tapGestures)
        putBoolean("fingerErase", t.fingerErase)
        putBoolean("scribbleEnabled", t.scribbleEnabled)
    }

    /** Remembered pen sizes per pen type. */
    fun penSize(kind: PenKind): Float = sp.getFloat("size_${kind.name}", kind.defaultSize)
    fun setPenSize(kind: PenKind, size: Float) = sp.edit { putFloat("size_${kind.name}", size) }

    var customColors: List<Int>
        get() = sp.getString("customColors", "")!!.split(',').mapNotNull { it.toLongOrNull()?.toInt() }
        set(v) = sp.edit { putString("customColors", v.takeLast(12).joinToString(",") { (it.toLong() and 0xFFFFFFFFL).toString() }) }

    var recognitionLang: String
        get() = sp.getString("recLang", "en-US")!!
        set(v) = sp.edit { putString("recLang", v) }

    var recognitionEnabled: Boolean
        get() = sp.getBoolean("recEnabled", true)
        set(v) = sp.edit { putBoolean("recEnabled", v) }

    /** Font for new text and sticky notes: 1 = hand-drawn (Excalifont), 0 = clean. */
    var textFont: Int
        get() = sp.getInt("textFont", 1)
        set(v) = sp.edit { putInt("textFont", v) }

    var keepScreenOn: Boolean
        get() = sp.getBoolean("keepScreenOn", true)
        set(v) = sp.edit { putBoolean("keepScreenOn", v) }

    var darkUi: Int // 0 = system, 1 = light, 2 = dark
        get() = sp.getInt("darkUi", 0)
        set(v) = sp.edit { putInt("darkUi", v) }

    var sortOrder: Int // 0 = recently edited, 1 = title, 2 = created
        get() = sp.getInt("sortOrder", 0)
        set(v) = sp.edit { putInt("sortOrder", v) }

    var aiApiKey: String
        get() = sp.getString("aiKey", "")!!
        set(v) = sp.edit { putString("aiKey", v.trim()) }

    var aiModel: String
        get() = sp.getString("aiModel", "claude-sonnet-5-5")!!
        set(v) = sp.edit { putString("aiModel", v.trim()) }

    /** One-tap pen presets in the toolbar (long-press a preset to overwrite it). */
    var presets: List<PenPreset>
        get() = sp.getString("presets", null)?.split(';')?.mapNotNull { PenPreset.decode(it) }?.takeIf { it.size == 5 }
            ?: PenPreset.DEFAULTS
        set(v) = sp.edit { putString("presets", v.joinToString(";") { it.encode() }) }

    /** Folder (SAF tree uri) for automatic daily backups; blank = not set up. */
    var backupFolder: String
        get() = sp.getString("backupFolder", "")!!
        set(v) = sp.edit { putString("backupFolder", v) }

    var autoBackup: Boolean
        get() = sp.getBoolean("autoBackup", false)
        set(v) = sp.edit { putBoolean("autoBackup", v) }

    var lastBackup: Long
        get() = sp.getLong("lastBackup", 0L)
        set(v) = sp.edit { putLong("lastBackup", v) }

    var lastBackupError: String
        get() = sp.getString("lastBackupError", "")!!
        set(v) = sp.edit { putString("lastBackupError", v) }

    var libraryList: Boolean
        get() = sp.getBoolean("libraryList", false)
        set(v) = sp.edit { putBoolean("libraryList", v) }

    var toolbarOnLeft: Boolean
        get() = sp.getBoolean("toolbarLeft", false)
        set(v) = sp.edit { putBoolean("toolbarLeft", v) }

    /** Stable random id for this device in live collaboration. */
    val collabId: String
        get() = sp.getString("collabId", null) ?: com.anik.notetaker.collab.CollabStore.randomKey(10).also { id -> sp.edit { putString("collabId", id) } }

    /** Name shown to collaborators next to your cursor. */
    var collabName: String
        get() = sp.getString("collabName", "")!!.ifBlank { "Pad" }
        set(v) = sp.edit { putString("collabName", v.trim().take(24)) }
}

data class PenPreset(val kind: Int, val color: Int, val size: Float) {
    private val isHighlighter get() = PenKind.of(kind).isHighlighter

    fun matches(t: ToolState): Boolean = if (isHighlighter) {
        t.tool == Tool.HIGHLIGHTER && t.highlighterColor == color && kotlin.math.abs(t.highlighterSize - size) < 0.05f
    } else {
        (t.tool == Tool.PEN || t.tool == Tool.SHAPE) && t.penKind.ordinal == kind && t.penColor == color &&
            kotlin.math.abs(t.penSize - size) < 0.05f
    }

    fun applyTo(t: ToolState): ToolState = if (isHighlighter) {
        t.copy(tool = Tool.HIGHLIGHTER, highlighterColor = color, highlighterSize = size)
    } else {
        t.copy(tool = if (t.tool == Tool.SHAPE) Tool.SHAPE else Tool.PEN, penKind = PenKind.of(kind), penColor = color, penSize = size)
    }

    fun encode() = "$kind:${color.toLong() and 0xFFFFFFFFL}:$size"

    companion object {
        fun decode(s: String): PenPreset? = s.split(':').takeIf { it.size == 3 }?.let {
            runCatching { PenPreset(it[0].toInt(), it[1].toLong().toInt(), it[2].toFloat()) }.getOrNull()
        }

        /** Captures the current pen (or highlighter, if that's the active tool). */
        fun from(t: ToolState) = if (t.tool == Tool.HIGHLIGHTER) PenPreset(PenKind.HIGHLIGHTER.ordinal, t.highlighterColor, t.highlighterSize)
        else PenPreset(t.penKind.ordinal, t.penColor, t.penSize)

        val DEFAULTS = listOf(
            PenPreset(PenKind.FOUNTAIN.ordinal, 0xFF111111.toInt(), 5f),
            PenPreset(PenKind.BALLPOINT.ordinal, 0xFF1F4FD8.toInt(), 4f),
            PenPreset(PenKind.BALLPOINT.ordinal, 0xFFD93025.toInt(), 4f),
            PenPreset(PenKind.HIGHLIGHTER.ordinal, 0xFFFFE135.toInt(), 28f),
            PenPreset(PenKind.HIGHLIGHTER.ordinal, 0xFF7CFC9A.toInt(), 28f),
        )
    }
}

/** Hardware keys (Focus Pen button, keyboard shortcuts) are routed to the open editor. */
object KeyBus {
    var handler: ((android.view.KeyEvent) -> Boolean)? = null
}
