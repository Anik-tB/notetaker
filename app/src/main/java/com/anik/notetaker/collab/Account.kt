package com.anik.notetaker.collab

import android.app.Activity
import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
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
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Google sign-in for collaboration (same Supabase account as the web app).
 * Android's account picker gives a Google ID token; Supabase exchanges it for a session.
 * Signing in is optional: sharing by code works without it.
 */
object Account {
    data class User(val id: String, val email: String, val name: String, val avatar: String)

    private lateinit var appContext: Context
    private val sp by lazy { appContext.getSharedPreferences("account", Context.MODE_PRIVATE) }
    private val lock = Mutex()
    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user

    val available get() = CollabConfig.GOOGLE_WEB_CLIENT_ID.endsWith(".apps.googleusercontent.com") && Supabase.configured

    fun init(context: Context) {
        appContext = context.applicationContext
        _user.value = sp.getString("session", null)?.let { runCatching { userOf(JSONObject(it)) }.getOrNull() }
    }

    /** Opens the Google account picker. Throws with a readable message on failure/cancel. */
    suspend fun signIn(activity: Activity) {
        val raw = ByteArray(24).also { SecureRandom().nextBytes(it) }.let { Base64.encodeToString(it, Base64.NO_WRAP or Base64.URL_SAFE) }
        val hashed = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
        val option = GetSignInWithGoogleOption.Builder(CollabConfig.GOOGLE_WEB_CLIENT_ID).setNonce(hashed).build()
        val result = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
        val idToken = GoogleIdTokenCredential.createFrom(result.credential.data).idToken
        val session = token("id_token", JSONObject().put("provider", "google").put("id_token", idToken).put("nonce", raw))
        save(session)
    }

    fun signOut() {
        sp.edit { remove("session") }
        _user.value = null
    }

    /** Last known access token without refreshing (for the realtime join). */
    fun cachedToken(): String? = sp.getString("session", null)?.let { runCatching { JSONObject(it).optString("access_token") }.getOrNull() }?.ifBlank { null }

    /** A valid access token for Supabase, refreshed when close to expiry; null when signed out. */
    suspend fun accessToken(): String? = lock.withLock {
        val s = sp.getString("session", null)?.let { JSONObject(it) } ?: return null
        if (s.optLong("expires_at") - System.currentTimeMillis() / 1000 > 120) return s.optString("access_token")
        return runCatching {
            save(token("refresh_token", JSONObject().put("refresh_token", s.optString("refresh_token"))))
            JSONObject(sp.getString("session", "{}")!!).optString("access_token")
        }.getOrElse { e ->
            // Expired for good (revoked, removed user): sign out; otherwise (offline) keep the old one.
            if (e is IOException && e.message?.contains("HTTP 4") == true) { signOut(); null } else s.optString("access_token")
        }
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
