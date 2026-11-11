package com.anik.notetaker.collab

/**
 * Supabase project used for live collaboration. Both values are public by design
 * (the "anon"/publishable key only allows calling the nt_* functions in supabase/schema.sql).
 * Keep in sync with web/config.js.
 */
object CollabConfig {
    const val SUPABASE_URL = "https://mcvxcxjggcwueoohxpgf.supabase.co"
    const val SUPABASE_KEY = "sb_publishable_WNXuby4oBeiOmz5HM8x0Yw_hejoUfuq"
    /** Where the web app is hosted; share links are "$WEB_URL/#CODE". */
    const val WEB_URL = "https://notetaker-live.ote-aker.workers.dev"

    /** Google OAuth "Web application" client (Google Cloud → Auth → Clients). Public, not a secret. */
    const val GOOGLE_WEB_CLIENT_ID = "659108664306-oo101pbcagjgvaqmfkhaj47pdt6s3gdh.apps.googleusercontent.com"

    /** Colours handed out to collaborators (cursor, name tag). */
    val PEER_COLORS = intArrayOf(
        0xFF2F6BFF.toInt(), 0xFFE0504D.toInt(), 0xFF2BA36B.toInt(), 0xFFF29D38.toInt(),
        0xFF7B4DE0.toInt(), 0xFF18A3B5.toInt(), 0xFFD9578F.toInt(),
    )
}
