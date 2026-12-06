package com.anik.notetaker

import android.content.ComponentCallbacks2
import android.util.LruCache

internal fun isSevereMemoryTrim(level: Int): Boolean {
    @Suppress("DEPRECATION")
    return level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
        level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
}

internal fun isCriticalMemoryEviction(level: Int): Boolean {
    @Suppress("DEPRECATION")
    return level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
        level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
}

internal fun <K : Any, V : Any> trimLruCache(cache: LruCache<K, V>, level: Int, moderateBytes: Int) {
    @Suppress("DEPRECATION")
    when {
        isSevereMemoryTrim(level) -> cache.evictAll()
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> cache.trimToSize(moderateBytes)
    }
}
