package dev.rosty.core

import java.util.Locale

/**
 * Keeps the core's language equal to the app's. The core writes many sentences itself (notices, dates, labels), so it
 * must know the language before every call that answers with words. Android updates the default [Locale] when the
 * user changes the phone's or the app's language; [sync] then sends the new tag once, so a change needs no restart.
 *
 * @param send tells the core the tag; false when it failed, and the next call tries again.
 */
internal class CoreLanguage(
    private val tag: () -> String = { Locale.getDefault().toLanguageTag() },
    private val send: (String) -> Boolean,
) {
    @Volatile
    private var sent: String? = null

    fun sync() {
        if (tag() == sent) return
        synchronized(this) {
            val now = tag()
            if (now != sent && send(now)) sent = now
        }
    }
}
