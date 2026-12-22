package dev.rosty.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreLanguageTest {
    @Test
    fun aTagIsSentOnceAndAgainWhenItChanges() {
        var tag = "tr-TR"
        val sent = mutableListOf<String>()
        val language = CoreLanguage({ tag }) { sent.add(it) }
        repeat(3) { language.sync() }
        tag = "en-US"
        repeat(2) { language.sync() }
        assertEquals(listOf("tr-TR", "en-US"), sent)
    }

    @Test
    fun aFailedSendIsTriedAgain() {
        var tries = 0
        val language = CoreLanguage({ "tr" }) { ++tries == 2 }
        repeat(4) { language.sync() }
        assertEquals(2, tries)
    }
}
