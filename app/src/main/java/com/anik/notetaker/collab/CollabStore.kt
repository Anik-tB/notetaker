package com.anik.notetaker.collab

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Sync bookkeeping for one shared notebook, kept in `notebooks/<id>/collab.json`:
 * the board code, which local page is which shared page, the last server time we caught up to,
 * and an outbox of item changes not yet confirmed by the server (survives restarts/offline).
 */
class CollabStore private constructor(private val file: File, val code: String) {
    /** local page id → shared page key */
    val pageKeys = ConcurrentHashMap<Long, String>()
    /** shared page key → last row we pushed/received (to detect changes) */
    val pageRows = ConcurrentHashMap<String, String>()
    /** item id → (page key, deleted) still to be sent */
    val outbox: MutableMap<Long, Pair<String, Boolean>> = Collections.synchronizedMap(LinkedHashMap())
    /** Local source ("img:<file>", "bg:<file>", "pdf:<file>:<page>") → uploaded URL, and back. */
    val files = ConcurrentHashMap<String, String>()
    fun urlOf(source: String) = files[source]
    fun sourceOf(url: String): String? = files.entries.firstOrNull { it.value == url }?.key

    /** Server timestamp of the last completed sync (null = never). */
    var since: String? = null
    /** All local content was uploaded once (first share). */
    var uploaded = false

    fun keyOf(pageId: Long) = pageKeys[pageId]
    fun pageOf(key: String): Long? = pageKeys.entries.firstOrNull { it.value == key }?.key

    @Synchronized
    fun save() {
        val o = JSONObject()
        o.put("code", code)
        o.put("since", since ?: JSONObject.NULL)
        o.put("uploaded", uploaded)
        o.put("pages", JSONObject().apply { pageKeys.forEach { (k, v) -> put(k.toString(), v) } })
        o.put("rows", JSONObject().apply { pageRows.forEach { (k, v) -> put(k, v) } })
        o.put("files", JSONObject().apply { files.forEach { (k, v) -> put(k, v) } })
        val outboxSnapshot = synchronized(outbox) { outbox.entries.map { it.key to it.value } }
        o.put("outbox", JSONArray().apply {
            outboxSnapshot.forEach { (id, v) -> put(JSONArray().put(id.toString()).put(v.first).put(v.second)) }
        })
        val tmp = File(file.parentFile, file.name + ".tmp")
        file.parentFile?.mkdirs()
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
        private val rnd = SecureRandom()

        fun randomKey(len: Int) = buildString { repeat(len) { append(ALPHABET[rnd.nextInt(ALPHABET.length)]) } }

        /** ~59 bits: unguessable, still easy to read out loud. */
        fun newCode() = randomKey(12)

        fun file(notebookDir: File) = File(notebookDir, "collab.json")

        fun load(notebookDir: File): CollabStore? {
            val f = file(notebookDir)
            if (!f.exists()) return null
            return runCatching {
                val o = JSONObject(f.readText())
                CollabStore(f, o.getString("code")).apply {
                    since = o.optString("since").takeIf { it.isNotBlank() && it != "null" }
                    uploaded = o.optBoolean("uploaded")
                    o.optJSONObject("pages")?.let { p -> p.keys().forEach { k -> pageKeys[k.toLong()] = p.getString(k) } }
                    o.optJSONObject("rows")?.let { r -> r.keys().forEach { k -> pageRows[k] = r.getString(k) } }
                    o.optJSONObject("files")?.let { r -> r.keys().forEach { k -> files[k] = r.getString(k) } }
                    o.optJSONArray("outbox")?.let { a ->
                        for (i in 0 until a.length()) {
                            val e = a.getJSONArray(i)
                            outbox[e.getString(0).toLong()] = e.getString(1) to e.getBoolean(2)
                        }
                    }
                }
            }.getOrNull()
        }

        fun create(notebookDir: File, code: String) = CollabStore(file(notebookDir), code).also { it.save() }

        fun remove(notebookDir: File) { file(notebookDir).delete() }

        /** Accepts a bare code or a share link ("…/#code"). */
        fun parseCode(input: String): String? {
            val t = input.trim().substringAfterLast('#').substringAfterLast('/').substringAfterLast('=').lowercase()
            return t.takeIf { it.length in 10..32 && it.all { c -> c.isLetterOrDigit() } }
        }

        /** The code of a view-only link ("v-…"). Those open in the browser, which has the read-only view. */
        fun parseViewCode(input: String): String? =
            Regex("""(?:^|[#/=])(v-[a-z0-9]{10,32})$""").find(input.trim().lowercase())?.groupValues?.get(1)
    }
}
