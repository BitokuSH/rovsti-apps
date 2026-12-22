package dev.rosty.messages.wa

import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayLabelsTest {
    @Test
    fun onlyABareLabelIsReplaced() {
        assertEquals("Image", GatewayLabels.localized("[Photo]") { it.name })
        assertEquals("Audio", GatewayLabels.localized("[Voice message]") { it.name })
        for (typed in listOf("[Photo] sea", "Photo", "[photo]", "merhaba", "")) {
            assertEquals(typed, GatewayLabels.localized(typed) { it.name })
        }
    }
}
