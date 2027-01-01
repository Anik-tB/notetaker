package com.anik.notetaker.collab

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Backend configuration used for live collaboration. Both values are public by design
 * (the "anon"/publishable key only allows calling the nt_* functions in schema.sql).
 * Automatically refreshes from `$WEB_URL/config.js` so rotating tunnel URLs work without rebuilding the APK.
 * Keep defaults in sync with web/config.js.
 */
object CollabConfig {
    private const val DEFAULT_SUPABASE_URL = "https://scanners-inspiration-explained-unity.trycloudflare.com"
    private const val DEFAULT_SUPABASE_KEY = "nt_pub_15a2ad56b98a7af32d308d6115204cfb"

    @Volatile
    var SUPABASE_URL: String = DEFAULT_SUPABASE_URL
        private set

    @Volatile
    var SUPABASE_KEY: String = DEFAULT_SUPABASE_KEY
        private set

    /** Where the web app is hosted; share links are "$WEB_URL/#CODE". */
    const val WEB_URL = "https://notetaker-live.ote-aker.workers.dev"

    /** Google OAuth "Web application" client (Google Cloud → Auth → Clients). Public, not a secret. */
    const val GOOGLE_WEB_CLIENT_ID = "659108664306-oo101pbcagjgvaqmfkhaj47pdt6s3gdh.apps.googleusercontent.com"

    /** Colours handed out to collaborators (cursor, name tag). */
    val PEER_COLORS = intArrayOf(
        0xFF2F6BFF.toInt(), 0xFFE0504D.toInt(), 0xFF2BA36B.toInt(), 0xFFF29D38.toInt(),
        0xFF7B4DE0.toInt(), 0xFF18A3B5.toInt(), 0xFFD9578F.toInt(),
    )

    private var sp: SharedPreferences? = null
    private val refreshLock = Mutex()
    @Volatile
    private var lastFetchMs = 0L

    private val urlRe = Regex("""SUPABASE_URL\s*:\s*"([^"]+)"""")
    private val keyRe = Regex("""SUPABASE_KEY\s*:\s*"([^"]+)"""")

    private val configHttp by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences("collab_config", Context.MODE_PRIVATE)
        sp = prefs
        val savedDefUrl = prefs.getString("default_url", null)
        val savedDefKey = prefs.getString("default_key", null)
        if (savedDefUrl != DEFAULT_SUPABASE_URL || savedDefKey != DEFAULT_SUPABASE_KEY) {
            prefs.edit {
                putString("default_url", DEFAULT_SUPABASE_URL)
                putString("default_key", DEFAULT_SUPABASE_KEY)
                remove("remote_url")
                remove("remote_key")
            }
            SUPABASE_URL = DEFAULT_SUPABASE_URL
            SUPABASE_KEY = DEFAULT_SUPABASE_KEY
            return
        }
        val cachedUrl = prefs.getString("remote_url", null)?.trim()?.trimEnd('/')
        val cachedKey = prefs.getString("remote_key", null)?.trim()
        if (!cachedUrl.isNullOrBlank() && isValidUrl(cachedUrl) && !cachedKey.isNullOrBlank() && cachedKey.length > 20) {
            SUPABASE_URL = cachedUrl
            SUPABASE_KEY = cachedKey
        }
    }

    /**
     * Fetches `$WEB_URL/config.js` to pick up rotated tunnel URLs without an APK update.
     * Returns true if `SUPABASE_URL` or `SUPABASE_KEY` changed.
     */
    suspend fun refreshRemote(force: Boolean = false): Boolean = refreshLock.withLock {
        val webBase = WEB_URL.trimEnd('/')
        if (!isValidUrl(webBase)) return false
        val now = System.currentTimeMillis()
        if (!force && now - lastFetchMs < 15_000L) return false
        lastFetchMs = now

        val body = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$webBase/config.js?_t=$now")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()
                configHttp.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else r.body?.string()
                }
            }.getOrNull()
        } ?: return false

        val nextUrl = urlRe.find(body)?.groupValues?.getOrNull(1)?.trim()?.trimEnd('/') ?: return false
        val nextKey = keyRe.find(body)?.groupValues?.getOrNull(1)?.trim() ?: return false
        if (!isValidUrl(nextUrl) || nextKey.length <= 20) return false

        val changed = nextUrl != SUPABASE_URL || nextKey != SUPABASE_KEY
        if (changed) {
            SUPABASE_URL = nextUrl
            SUPABASE_KEY = nextKey
            sp?.edit {
                putString("remote_url", nextUrl)
                putString("remote_key", nextKey)
            }
        }
        return changed
    }

    private fun isValidUrl(url: String) = url.startsWith("https://") || url.startsWith("http://")
}
