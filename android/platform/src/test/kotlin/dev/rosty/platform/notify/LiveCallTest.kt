package dev.rosty.platform.notify

import android.app.Notification
import android.content.Context
import android.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveCallTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun built(island: Boolean): Notification =
        LiveCall
            .apply(
                Notification.Builder(context, "c").setContentTitle("Ada"),
                title = "Ada",
                text = "Ongoing call",
                face = PersonIcon.of("Ada"),
                connectedMs = 5_000,
                island = island,
            ).build()

    @Test fun everyPhoneIsAskedToPromoteTheCall() {
        val n = built(island = false)
        assertTrue(n.extras.getBoolean("android.requestPromotedOngoing"))
        assertNull("no island, no vendor data", n.extras.getString(LiveCall.PARAM))
    }

    @Test fun theIslandShowsTheFaceTheNameAndTheRunningTime() {
        val n = built(island = true)
        assertTrue(n.extras.getBundle(LiveCall.PICS)!!.containsKey(LiveCall.PIC_FACE))
        val island =
            JSONObject(n.extras.getString(LiveCall.PARAM)!!)
                .getJSONObject("param_v2")
                .getJSONObject("param_island")
        val big = island.getJSONObject("bigIslandArea")
        val left = big.getJSONObject("imageTextInfoLeft")
        assertEquals("Ada", left.getJSONObject("textInfo").getString("title"))
        assertEquals(LiveCall.PIC_FACE, left.getJSONObject("picInfo").getString("pic"))
        val timer = big.getJSONObject("sameWidthDigitInfo").getJSONObject("timerInfo")
        assertEquals(1, timer.getInt("timerType"))
        assertEquals(5_000L, timer.getLong("timerWhen"))
    }

    @Test fun beforeTheCallConnectsTheIslandShowsWordsAndStaysUnderTheSizeLimit() {
        val text = LiveCall.islandParam("ş".repeat(500), "Ongoing call", connectedMs = 0)
        val big =
            JSONObject(text)
                .getJSONObject("param_v2")
                .getJSONObject("param_island")
                .getJSONObject("bigIslandArea")
        assertFalse(big.has("sameWidthDigitInfo"))
        assertEquals("Ongoing call", big.getJSONObject("textInfo").getString("title"))
        assertTrue("the system drops more than 3072 bytes", text.toByteArray().size < 3072)
    }

    @Test fun aPersonWithoutAPhotoGetsTheirInitialsAndANumberASilhouette() {
        val named = PersonIcon.draw("Ada Lovelace", "7")
        val number = PersonIcon.draw("+90 555 111 22 33", "7")
        assertEquals("round: the corners are clear", Color.TRANSPARENT, named.getPixel(0, 0))
        assertEquals("the same colour key, the same disc", named.getPixel(96, 8), number.getPixel(96, 8))
        assertNotEquals("the head of the silhouette", named.getPixel(96, 60), number.getPixel(96, 60))
        assertEquals(Color.WHITE, number.getPixel(96, 75))
    }
}
