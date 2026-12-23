package dev.rosty.platform.notify

import android.app.Notification
import android.content.Context
import android.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
class LiveUpdateTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun built(island: Boolean): Notification =
        LiveUpdate
            .apply(
                context,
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
        assertNull("no island, no vendor data", n.extras.getString(LiveUpdate.PARAM))
    }

    @Test fun theIslandShowsTheFaceTheNameAndTheRunningTime() {
        val n = built(island = true)
        assertTrue(n.extras.getBundle(LiveUpdate.PICS)!!.containsKey(LiveUpdate.PIC_FACE))
        val island =
            JSONObject(n.extras.getString(LiveUpdate.PARAM)!!)
                .getJSONObject("param_v2")
                .getJSONObject("param_island")
        val big = island.getJSONObject("bigIslandArea")
        val left = big.getJSONObject("imageTextInfoLeft")
        assertEquals("Ada", left.getJSONObject("textInfo").getString("title"))
        assertEquals(LiveUpdate.PIC_FACE, left.getJSONObject("picInfo").getString("pic"))
        val timer = big.getJSONObject("sameWidthDigitInfo").getJSONObject("timerInfo")
        assertEquals(1, timer.getInt("timerType"))
        assertEquals(5_000L, timer.getLong("timerWhen"))
    }

    @Test fun beforeTheCallConnectsTheIslandHoldsTheClocksPlaceAndStaysUnderTheSizeLimit() {
        val text = LiveUpdate.islandParam("ş".repeat(500), "Ongoing call", "Ş", connectedMs = 0)
        val big =
            JSONObject(text)
                .getJSONObject("param_v2")
                .getJSONObject("param_island")
                .getJSONObject("bigIslandArea")
        assertEquals("as wide as the clock", "00:00", big.getJSONObject("sameWidthDigitInfo").getString("digit"))
        assertTrue("the system drops more than 3072 bytes", text.toByteArray().size < 3072)
    }

    @Test fun aTripShowsTheMinutesLeftAcrossTheCamera() {
        val text = LiveUpdate.islandParam("Home", "7.9 km away", "Home", short = "14 min", business = "trip")
        val body = JSONObject(text).getJSONObject("param_v2")
        assertEquals("trip", body.getString("business"))
        val big = body.getJSONObject("param_island").getJSONObject("bigIslandArea")
        assertEquals("14 min", big.getJSONObject("textInfo").getString("title"))
        assertEquals("7.9 km away", body.getJSONObject("baseInfo").getString("content"))
    }

    @Test fun namesAreCutToWhatFitsBesideTheCamera() {
        assertEquals("Ayşe", LiveUpdate.shortName(" Ayşe "))
        assertEquals("Ahmet Y.", LiveUpdate.shortName("Ahmet Can Yılmaz"))
        assertEquals("Mehmetcan", LiveUpdate.shortName("Mehmetcan Öztürk"))
        assertEquals("Abdurrah…", LiveUpdate.shortName("Abdurrahman Kaya"))
        assertEquals("…22 33", LiveUpdate.shortName("+90 555 111 22 33"))
        assertEquals("Kadıköy", LiveUpdate.shortName("Kadıköy İskelesi"))
    }

    @Test fun theMinutesChangeAtFullMinutesOfTheCall() {
        assertEquals("not connected yet", 0L, LiveUpdate.minutesOf(0, 999_999))
        assertEquals(0L, LiveUpdate.minutesOf(1_000, 60_999))
        assertEquals(1L, LiveUpdate.minutesOf(1_000, 61_000))
        assertEquals(1L, LiveUpdate.untilNextMinute(1_000, 60_999))
        assertEquals(60_000L, LiveUpdate.untilNextMinute(1_000, 61_000))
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
