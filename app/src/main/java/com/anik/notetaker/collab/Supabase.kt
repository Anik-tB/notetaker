package com.anik.notetaker.collab

import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal Supabase client: database functions over REST (PostgREST `rpc`) and one Realtime
 * broadcast channel over a WebSocket (Phoenix protocol, the same one supabase-js speaks).
 */
object Supabase {
    val configured get() = (CollabConfig.SUPABASE_URL.startsWith("https://") || CollabConfig.SUPABASE_URL.startsWith("http://")) && CollabConfig.SUPABASE_KEY.length > 20

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .socketFactory(object : javax.net.SocketFactory() {
                private val base = getDefault()
                override fun createSocket() = base.createSocket().apply { tcpNoDelay = true }
                override fun createSocket(host: String, port: Int) = base.createSocket(host, port).apply { tcpNoDelay = true }
                override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int) =
                    base.createSocket(host, port, localHost, localPort).apply { tcpNoDelay = true }
                override fun createSocket(host: java.net.InetAddress, port: Int) = base.createSocket(host, port).apply { tcpNoDelay = true }
                override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int) =
                    base.createSocket(address, port, localAddress, localPort).apply { tcpNoDelay = true }
            })
            .build()
    }

    private val JSON = "application/json".toMediaType()

    val legacyJwt get() = CollabConfig.SUPABASE_KEY.startsWith("eyJ")

    private val tunnelMediaRe = Regex("""^https://[^/]+\.trycloudflare\.com(/storage/v1/object/public/nt-files/.+)$""")

    fun rewriteTunnelMediaUrl(url: String): String {
        val m = tunnelMediaRe.matchEntire(url) ?: return url
        val base = CollabConfig.SUPABASE_URL.trimEnd('/')
        return if (base.startsWith("https://") || base.startsWith("http://")) base + m.groupValues[1] else url
    }

    internal suspend fun callWithRemoteRefresh(buildRequest: (baseUrl: String) -> Request): Response {
        val used = CollabConfig.SUPABASE_URL
        // Another request may have picked up the new address first: compare with the one used here.
        suspend fun moved() = CollabConfig.refreshRemote(force = true) || CollabConfig.SUPABASE_URL != used
        val firstResp = try {
            http.newCall(buildRequest(used.trimEnd('/'))).execute()
        } catch (e: IOException) {
            if (moved()) {
                return http.newCall(buildRequest(CollabConfig.SUPABASE_URL.trimEnd('/'))).execute()
            }
            throw e
        }
        if (firstResp.code in intArrayOf(502, 503, 530)) {
            if (moved()) {
                firstResp.close()
                return http.newCall(buildRequest(CollabConfig.SUPABASE_URL.trimEnd('/'))).execute()
            }
        }
        return firstResp
    }

    private suspend fun executeWithAuthRetry(buildRequest: (baseUrl: String, token: String?) -> Request): Pair<Int, String> {
        val t1 = Account.accessToken() ?: if (legacyJwt) CollabConfig.SUPABASE_KEY else null
        callWithRemoteRefresh { base -> buildRequest(base, t1) }.use { r ->
            val body = r.body?.string().orEmpty()
            if (r.isSuccessful) return r.code to body
            if (r.code != 401 || Account.user.value == null) return r.code to body
        }
        val t2 = Account.accessToken(forceRefresh = true) ?: if (legacyJwt) CollabConfig.SUPABASE_KEY else null
        callWithRemoteRefresh { base -> buildRequest(base, t2) }.use { r ->
            return r.code to r.body?.string().orEmpty()
        }
    }

    const val BUCKET = "nt-files"

    /** Uploads a file to the public nt-files bucket; returns its public URL. */
    suspend fun upload(path: String, bytes: ByteArray, contentType: String): String = withContext(Dispatchers.IO) {
        val media = contentType.toMediaType()
        val (code, body) = executeWithAuthRetry { base, t ->
            Request.Builder().url("$base/storage/v1/object/$BUCKET/$path")
                .header("apikey", CollabConfig.SUPABASE_KEY).header("x-upsert", "false")
                .apply { if (t != null) header("Authorization", "Bearer $t") }
                .post(bytes.toRequestBody(media))
                .build()
        }
        if (code !in 200..299) throw IOException("upload: HTTP $code $body")
        "${CollabConfig.SUPABASE_URL.trimEnd('/')}/storage/v1/object/public/$BUCKET/$path"
    }

    suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        val resolved = rewriteTunnelMediaUrl(url)
        val req = Request.Builder().url(resolved).build()
        val resp = try {
            http.newCall(req).execute()
        } catch (e: IOException) {
            if (tunnelMediaRe.containsMatchIn(url) && CollabConfig.refreshRemote(force = true)) {
                http.newCall(Request.Builder().url(rewriteTunnelMediaUrl(url)).build()).execute()
            } else {
                throw e
            }
        }
        resp.use { r ->
            if (!r.isSuccessful) throw IOException("download: HTTP ${r.code}")
            r.body!!.bytes()
        }
    }

    /**
     * Calls a database function; returns its JSON result as text ("null" when it returned nothing).
     * [clientId] is our collaborator id: the server tells the others about the change, but not us.
     */
    suspend fun rpc(fn: String, args: JSONObject, clientId: String? = null): String = withContext(Dispatchers.IO) {
        val payload = args.toString()
        val (code, body) = executeWithAuthRetry { base, t ->
            // Signed in: user's token; new "sb_publishable_…" keys go only in `apikey`.
            Request.Builder().url("$base/rest/v1/rpc/$fn")
                .header("apikey", CollabConfig.SUPABASE_KEY)
                .apply { if (clientId != null) header("x-client-info", "nt/$clientId") }
                .apply { if (t != null) header("Authorization", "Bearer $t") }
                .post(payload.toRequestBody(JSON))
                .build()
        }
        if (code !in 200..299) throw IOException("$fn: HTTP $code $body")
        body.ifBlank { "null" }
    }
}

/**
 * One Realtime broadcast channel. Reconnects by itself (with backoff) until [close].
 * Callbacks run on the main thread.
 */
class RealtimeChannel(
    private val topic: String,
    private val onBroadcast: (event: String, payload: JSONObject) -> Unit,
    private val onStatus: (connected: Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    @Volatile private var opening = false
    @Volatile private var ws: WebSocket? = null
    private val ref = AtomicInteger(0)
    @Volatile private var joinRef = ""
    @Volatile private var joined = false
    @Volatile private var joinedWithAuth = false
    @Volatile private var skipAuthToken = false
    @Volatile private var closed = false
    private var attempts = 0
    @Volatile private var lastReply = 0L
    private val fullTopic get() = "realtime:$topic"

    val isConnected get() = joined

    /** Too much still waiting to go out: live updates should wait and be sent together. */
    val isBusy get() = (ws?.queueSize() ?: 0L) > LIVE_BACKLOG

    fun connect() {
        if (closed || ws != null || opening) return
        // A login token that expired while the app was in the background makes the server refuse
        // the join (and the channel would sit there "connecting" forever): refresh it first.
        opening = true
        scope.launch {
            try {
                if (attempts > 0) runCatching { CollabConfig.refreshRemote(force = attempts >= 2) }
                if (!skipAuthToken) runCatching { Account.accessToken() }
            } finally {
                opening = false
            }
            open()
        }
    }

    private fun open() {
        if (closed || ws != null) return
        val base = CollabConfig.SUPABASE_URL.trimEnd('/').replaceFirst(Regex("^http"), "ws")
        val url = "$base/realtime/v1/websocket?apikey=${CollabConfig.SUPABASE_KEY}&vsn=1.0.0"
        ws = Supabase.http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = main.post { if (webSocket === ws) join() }.let { }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== ws) return
                // Parse JSON on OkHttp's worker thread to avoid blocking the main UI thread during pen drawing
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                main.post { if (webSocket === ws) handle(msg) }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = main.post { if (webSocket === ws) dropped() }.let { }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w("NoteTaker", "realtime: ${t.message}")
                main.post { if (webSocket === ws) dropped() }
            }
        })
    }

    private val joinTimeout = Runnable {
        if (!closed && ws != null && !joined) {
            Log.w("NoteTaker", "realtime: phx_join timed out")
            restart()
        }
    }

    private fun join() {
        val jRef = ref.incrementAndGet().toString()
        joinRef = jRef
        val config = JSONObject()
            .put("broadcast", JSONObject().put("self", false).put("ack", false))
            .put("presence", JSONObject().put("key", ""))
            .put("postgres_changes", org.json.JSONArray())
            .put("private", false)
        val join = JSONObject().put("config", config)
        val token = if (skipAuthToken) null else (Account.cachedToken() ?: CollabConfig.SUPABASE_KEY.takeIf { Supabase.legacyJwt })
        joinedWithAuth = token != null
        if (token != null) join.put("access_token", token)
        rawSend(fullTopic, "phx_join", join, jRef, ref = jRef)
        lastReply = System.currentTimeMillis()
        main.removeCallbacks(joinTimeout)
        main.postDelayed(joinTimeout, 10_000L)
        main.removeCallbacks(heartbeat)
        beatAt = 0L
        main.postDelayed(heartbeat, HEARTBEAT_MS)
    }

    private var beatAt = 0L

    /** A beat without an answer by the next one means the socket is dead (it can look open for minutes). */
    private val heartbeat = object : Runnable {
        override fun run() {
            if (ws == null) return
            val now = System.currentTimeMillis()
            if (beatAt > 0 && lastReply < beatAt && now - beatAt > 8_000) {
                Log.w("NoteTaker", "realtime: heartbeat timeout")
                ws?.cancel()
                dropped()
                return
            }
            beatAt = now
            rawSend("phoenix", "heartbeat", JSONObject(), null)
            main.postDelayed(this, HEARTBEAT_MS)
        }
    }

    private fun handle(msg: JSONObject) {
        val event = msg.optString("event")
        val payload = msg.optJSONObject("payload") ?: JSONObject()
        when (event) {
            "phx_reply" -> {
                lastReply = System.currentTimeMillis()
                if (msg.optString("topic") == fullTopic && msg.optString("ref") == joinRef) {
                    main.removeCallbacks(joinTimeout)
                    if (payload.optString("status") == "ok") {
                        joined = true
                        skipAuthToken = false
                        attempts = 0
                        onStatus(true)
                    } else {
                        Log.w("NoteTaker", "realtime join refused: $payload")
                        val dead = ws
                        val prevToken = Account.cachedToken()
                        val usedAuth = joinedWithAuth
                        scope.launch {
                            val fresh = runCatching { Account.accessToken(forceRefresh = true) }.getOrNull()
                            if (usedAuth && (fresh == null || fresh == prevToken)) {
                                skipAuthToken = true
                            }
                            if (ws === dead) { dead?.cancel(); dropped() }
                        }
                    }
                }
            }
            "broadcast" -> {
                lastReply = System.currentTimeMillis()
                val inner = payload.optJSONObject("payload") ?: return
                runCatching { onBroadcast(payload.optString("event"), inner) }
                    .onFailure { Log.e("NoteTaker", "realtime handler", it) }
            }
            "phx_error", "phx_close" -> if (msg.optString("topic") == fullTopic) {
                ws?.cancel()
                dropped()
            }
        }
    }

    /** Sends a broadcast immediately when joined; returns false if disconnected or socket enqueue failed. */
    fun send(event: String, payload: JSONObject): Boolean {
        val w = ws
        if (!joined || w == null) return false
        val joinRefSnap = joinRef
        val nextRef = ref.incrementAndGet().toString()
        val p = JSONObject().put("type", "broadcast").put("event", event).put("payload", payload)
        val m = JSONObject().put("topic", fullTopic).put("event", "broadcast").put("payload", p).put("ref", nextRef)
        if (joinRefSnap.isNotEmpty()) m.put("join_ref", joinRefSnap)
        val ok = w.send(m.toString())
        if (!ok) main.post { if (ws === w) check() }
        return ok
    }

    private fun rawSend(topic: String, event: String, payload: JSONObject, joinRef: String?, ref: String = this.ref.incrementAndGet().toString()): Boolean {
        val m = JSONObject().put("topic", topic).put("event", event).put("payload", payload).put("ref", ref)
        if (joinRef != null) m.put("join_ref", joinRef)
        return ws?.send(m.toString()) ?: false
    }

    private fun dropped() {
        val was = joined
        ws = null
        joined = false
        main.removeCallbacks(joinTimeout)
        main.removeCallbacks(heartbeat)
        if (was) onStatus(false)
        if (closed) return
        attempts++
        val delay = minOf(8_000L, 300L * (1L shl minOf(attempts - 1, 5)))
        main.postDelayed({ connect() }, delay)
    }

    /**
     * Back in the foreground / network changed: a socket that looks open may be dead (the OS
     * drops them in the background). Reconnect now if so, instead of waiting for timeouts.
     */
    fun check() {
        if (closed) return
        val w = ws
        val now = System.currentTimeMillis()
        when {
            w == null -> { if (!opening) { main.removeCallbacksAndMessages(null); attempts = 0; connect() } }
            joined && now - lastReply > 30_000 -> restart()
            !joined && now - lastReply > 8_000 -> restart()
            else -> {
                // Ping; no answer within 5 s = dead socket.
                val before = lastReply
                rawSend("phoenix", "heartbeat", JSONObject(), null)
                main.postDelayed({ if (ws === w && lastReply == before) restart() }, 5_000)
            }
        }
    }

    private fun restart() {
        if (closed) return
        Log.w("NoteTaker", "realtime: reconnecting")
        val w = ws
        ws = null
        w?.cancel()
        val was = joined
        joined = false
        main.removeCallbacksAndMessages(null)
        if (was) onStatus(false)
        attempts = 0
        connect()
    }

    fun close() {
        closed = true
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        if (joined) rawSend(fullTopic, "phx_leave", JSONObject(), joinRef)
        ws?.close(1000, "bye")
        ws = null
        joined = false
    }

    /** Called when the network comes back: reconnect now instead of waiting for the backoff. */
    fun nudge() = check()

    companion object {
        const val HEARTBEAT_MS = 10_000L
        const val LIVE_BACKLOG = 8_192L
    }
}
