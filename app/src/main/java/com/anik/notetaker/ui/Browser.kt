package com.anik.notetaker.ui

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Opens a link in the browser, even one this app would normally open itself. */
fun Context.openInBrowser(link: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // Chosen by what can open any https address, which only browsers can.
    intent.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    startActivity(intent)
}
