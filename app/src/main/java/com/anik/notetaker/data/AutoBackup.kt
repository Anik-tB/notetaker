package com.anik.notetaker.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.anik.notetaker.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Daily automatic backup into a folder the user picked once (any folder, including Google
 * Drive through the system picker). Keeps the newest [KEEP] backups and deletes older ones.
 */
object AutoBackup {
    private const val PREFIX = "NoteTaker-auto-"
    private const val KEEP = 5
    private const val DAY = 24 * 60 * 60 * 1000L

    sealed interface Status {
        data object NotSetUp : Status
        data object Running : Status
        data class Done(val time: Long) : Status
        data class Failed(val message: String, val lastGood: Long) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.NotSetUp)
    val status: StateFlow<Status> = _status
    private val mutex = Mutex()

    fun refresh(prefs: Prefs, force: Boolean = false) {
        if (!force && _status.value is Status.Running) return
        _status.value = when {
            prefs.backupFolder.isBlank() && prefs.lastBackup == 0L -> Status.NotSetUp
            prefs.lastBackupError.isNotBlank() -> Status.Failed(prefs.lastBackupError, prefs.lastBackup)
            prefs.lastBackup > 0 -> Status.Done(prefs.lastBackup)
            else -> Status.NotSetUp
        }
    }

    /** Remembers the chosen folder (permission survives reboots). */
    fun setFolder(context: Context, prefs: Prefs, tree: Uri) {
        context.contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        prefs.backupFolder = tree.toString()
        prefs.autoBackup = true
        refresh(prefs)
    }

    fun folderName(context: Context, prefs: Prefs): String? {
        val tree = prefs.backupFolder.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: return null
        return runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }

    suspend fun runIfDue(context: Context, repo: Repository, prefs: Prefs) {
        refresh(prefs)
        if (!prefs.autoBackup || prefs.backupFolder.isBlank()) return
        if (System.currentTimeMillis() - prefs.lastBackup < DAY) return
        runNow(context, repo, prefs)
    }

    /** Writes a backup into the chosen folder now. Returns true on success. */
    suspend fun runNow(context: Context, repo: Repository, prefs: Prefs): Boolean = mutex.withLock {
        val tree = prefs.backupFolder.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: return@withLock false
        _status.value = Status.Running
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val cr = context.contentResolver
                val parentId = DocumentsContract.getTreeDocumentId(tree)
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(java.util.Date())
                val target = DocumentsContract.createDocument(cr, parent, "application/zip", "$PREFIX$stamp.zip")
                    ?: error("Can't create a file in the backup folder")
                Exporter.backup(context, repo, target)
                prune(context, tree, parentId)
            }
        }
        ok.onSuccess {
            prefs.lastBackup = System.currentTimeMillis()
            prefs.lastBackupError = ""
        }.onFailure {
            prefs.lastBackupError = it.message ?: "Backup failed"
        }
        refresh(prefs, force = true)
        ok.isSuccess
    }

    private fun prune(context: Context, tree: Uri, parentId: String) {
        val cr = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val backups = ArrayList<Pair<String, String>>() // id, name
        cr.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.startsWith(PREFIX) && name.endsWith(".zip")) backups += c.getString(0) to name
            }
        }
        backups.sortedByDescending { it.second }.drop(KEEP).forEach { (id, _) ->
            runCatching { DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
    }
}
