package com.anik.notetaker.collab

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Google sign-in for collaboration (same Supabase account as the web app).
 * Tries Android's Credential Manager first and falls back to browser OAuth so sign-in works
 * across all devices regardless of Play Services, OEM restrictions, or keystore SHA-1.
 * Signing in is optional: sharing by code works without it.
 */
object Account {
    data class User(val id: String, val email: String, val name: String, val avatar: String)
    enum class SignInResult { SIGNED_IN, OPENED_BROWSER }

    private lateinit var appContext: Context
    private val sp by lazy { appContext.getSharedPreferences("account", Context.MODE_PRIVATE) }
    private val lock = Mutex()
    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user

    val available get() = Supabase.configured

    fun init(context: Context) {
        appContext = context.applicationContext
        _user.value = sp.getString("session", null)?.let { runCatching { userOf(JSONObject(it)) }.getOrNull() }
    }

    /**
     * Signs in with Google via Credential Manager, falling back to browser OAuth when
     * Credential Manager is unavailable or rejects the device/signature.
     */
    suspend fun signIn(activity: Activity): SignInResult {
        if (CollabConfig.GOOGLE_WEB_CLIENT_ID.endsWith(".apps.googleusercontent.com")) {
            try {
                val raw = ByteArray(24).also { SecureRandom().nextBytes(it) }.let { Base64.encodeToString(it, Base64.NO_WRAP or Base64.URL_SAFE) }
                val hashed = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
                val option = GetSignInWithGoogleOption.Builder(CollabConfig.GOOGLE_WEB_CLIENT_ID).setNonce(hashed).build()
                val result = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
                val idToken = GoogleIdTokenCredential.createFrom(result.credential.data).idToken
                val session = token("id_token", JSONObject().put("provider", "google").put("id_token", idToken).put("nonce", raw))
                save(session)
                return SignInResult.SIGNED_IN
            } catch (e: GetCredentialCancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("NoteTaker", "CredentialManager sign-in failed, falling back to browser OAuth", e)
            }
        }
        openBrowserSignIn(activity)
        return SignInResult.OPENED_BROWSER
    }

    /** Launches Google OAuth via Supabase in an external web browser (works on any device). */
    fun openBrowserSignIn(activity: Activity) {
        val webBase = CollabConfig.WEB_URL.trimEnd('/')
        val browserPkg = findBrowserPackage(activity)
        val intent = if (browserPkg != null) {
            Intent(Intent.ACTION_VIEW, Uri.parse("$webBase/?app_auth=1"))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(browserPkg)
        } else {
            val authUrl = "${CollabConfig.SUPABASE_URL.trimEnd('/')}/auth/v1/authorize" +
                "?provider=google&redirect_to=${Uri.encode("$webBase/?app_auth=1")}"
            Intent(Intent.ACTION_VIEW, Uri.parse(authUrl))
                .addCategory(Intent.CATEGORY_BROWSABLE)
        }
        activity.startActivity(intent)
    }

    private fun findBrowserPackage(context: Context): String? {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val browsers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != context.packageName }
            .distinct()
        if (browsers.isEmpty()) return null
        val defaultPkg = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        if (defaultPkg != null && defaultPkg in browsers) return defaultPkg
        val preferred = listOf(
            "com.android.chrome", "com.chrome.beta", "com.sec.android.app.sbrowser",
            "org.mozilla.firefox", "com.mi.globalbrowser", "com.android.browser", "com.microsoft.emmx"
        )
        return preferred.firstOrNull { it in browsers } ?: browsers.first()
    }

    /** Completes browser OAuth redirect (`notetaker://live/auth#access_token=...` or `https://.../#access_token=...`). */
    suspend fun completeOAuth(uri: Uri): User = withContext(Dispatchers.IO) {
        val params = parseParams(uri.encodedFragment) + parseParams(uri.encodedQuery)
        val err = params["error_description"] ?: params["error"]
        if (!err.isNullOrBlank()) throw IOException(err)
        val accessToken = params["access_token"]?.takeIf { it.isNotBlank() }
            ?: throw IOException("Missing access token in login redirect")
        val refreshToken = params["refresh_token"].orEmpty()
        val expiresIn = params["expires_in"]?.toLongOrNull() ?: 3600L
        val expiresAt = params["expires_at"]?.toLongOrNull() ?: (System.currentTimeMillis() / 1000 + expiresIn)

        val userJson = runCatching { fetchUser(accessToken) }.getOrElse { decodeJwtUser(accessToken) }
            ?: throw IOException("Could not read signed-in user info")

        val session = JSONObject()
            .put("access_token", accessToken)
            .put("refresh_token", refreshToken)
            .put("expires_in", expiresIn)
            .put("expires_at", expiresAt)
            .put("user", userJson)

        withContext(Dispatchers.Main) {
            save(session)
        }
        userOf(session) ?: throw IOException("Invalid user profile")
    }

    fun signOut() {
        sp.edit { remove("session") }
        _user.value = null
    }

    /** Last known non-expired access token without refreshing (for the realtime join). */
    fun cachedToken(): String? = sp.getString("session", null)?.let {
        runCatching {
            val o = JSONObject(it)
            if (o.has("expires_at") && o.optLong("expires_at") <= System.currentTimeMillis() / 1000) null
            else o.optString("access_token").ifBlank { null }
        }.getOrNull()
    }

    /** A valid access token for Supabase, refreshed when close to expiry (or forced); null when signed out. */
    suspend fun accessToken(forceRefresh: Boolean = false): String? = lock.withLock {
        val s = sp.getString("session", null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (!forceRefresh && s.optLong("expires_at") - System.currentTimeMillis() / 1000 > 120) {
            return s.optString("access_token").ifBlank { null }
        }
        val rt = s.optString("refresh_token")
        if (rt.isBlank()) {
            if (forceRefresh || s.optLong("expires_at") <= System.currentTimeMillis() / 1000) { signOut(); return null }
            return s.optString("access_token").ifBlank { null }
        }
        return runCatching {
            save(token("refresh_token", JSONObject().put("refresh_token", rt)))
            sp.getString("session", null)?.let { JSONObject(it).optString("access_token") }?.ifBlank { null }
        }.getOrElse { e ->
            // Expired for good (revoked, removed user): sign out; otherwise keep old only when not forced.
            if (e is IOException && e.message?.contains("HTTP 4") == true) { signOut(); null }
            else if (forceRefresh) null
            else s.optString("access_token").ifBlank { null }
        }
    }

    private fun fetchUser(accessToken: String): JSONObject {
        val req = Request.Builder()
            .url("${CollabConfig.SUPABASE_URL.trimEnd('/')}/auth/v1/user")
            .header("apikey", CollabConfig.SUPABASE_KEY)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        Supabase.http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}: $text")
            return JSONObject(text)
        }
    }

    private fun decodeJwtUser(accessToken: String): JSONObject? = runCatching {
        val payload = accessToken.split('.').getOrNull(1) ?: return null
        val bytes = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val claims = JSONObject(String(bytes, Charsets.UTF_8))
        JSONObject()
            .put("id", claims.optString("sub"))
            .put("email", claims.optString("email"))
            .put("user_metadata", claims.optJSONObject("user_metadata") ?: JSONObject())
    }.getOrNull()

    private fun parseParams(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split('&').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null
            else {
                val k = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                k to v
            }
        }.toMap()
    }

    private suspend fun token(grant: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${CollabConfig.SUPABASE_URL.trimEnd('/')}/auth/v1/token?grant_type=$grant")
            .header("apikey", CollabConfig.SUPABASE_KEY)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        Supabase.http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}: " + (runCatching { JSONObject(text).optString("msg", JSONObject(text).optString("error_description", text)) }.getOrDefault(text)))
            JSONObject(text)
        }
    }

    private fun save(session: JSONObject) {
        if (!session.has("expires_at")) session.put("expires_at", System.currentTimeMillis() / 1000 + session.optLong("expires_in", 3600))
        sp.edit { putString("session", session.toString()) }
        _user.value = userOf(session)
    }

    private fun userOf(s: JSONObject): User? {
        val u = s.optJSONObject("user") ?: return null
        val md = u.optJSONObject("user_metadata") ?: JSONObject()
        val email = u.optString("email")
        return User(
            id = u.optString("id"), email = email,
            name = md.optString("full_name").ifBlank { md.optString("name") }.ifBlank { email.substringBefore('@') },
            avatar = md.optString("avatar_url").ifBlank { md.optString("picture") },
        )
    }
}
