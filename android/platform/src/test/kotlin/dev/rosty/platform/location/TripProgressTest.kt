package dev.rosty.platform.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TripProgressTest {
    private fun answer(
        meters: Double?,
        eta: Int? = null,
        state: String = "Tracking",
    ) = TripAnswer(state, 10_000L, false, false, "Home", "", distanceM = meters, etaMin = eta)

    @Test fun theBarFillsAsTheLineComesCloser() {
        val start = TripProgress.after(null, answer(8_000.0))!!
        assertEquals(0, start.permille)
        val half = TripProgress.after(start, answer(4_000.0, eta = 7))!!
        assertEquals(500, half.permille)
        assertEquals(7, half.etaMin)
        assertEquals("a fix without a distance changes nothing", half, TripProgress.after(half, answer(null)))
    }

    @Test fun aWaitingBusKeepsItsMinutes() {
        val moving = TripProgress.after(null, answer(8_000.0, eta = 16))
        val stopped = TripProgress.after(moving, answer(8_000.0))!!
        assertEquals("no speed, the same minutes", 16, stopped.etaMin)
        assertEquals("closer without a speed", 8, TripProgress.after(stopped, answer(4_000.0))!!.etaMin)
        assertNull("never known", TripProgress.after(null, answer(8_000.0))!!.etaMin)
    }

    @Test fun drivingAwayFirstMovesTheStartAndArrivingFillsTheBar() {
        val start = TripProgress.after(null, answer(5_000.0))
        val away = TripProgress.after(start, answer(10_000.0))!!
        assertEquals(0, away.permille)
        assertEquals(500, TripProgress.after(away, answer(5_000.0))!!.permille)
        val there = TripProgress.after(away, answer(40.0, state = "Arrived"))!!
        assertTrue(there.arrived)
        assertEquals(TripProgress.FULL, there.permille)
    }

    @Test fun theProgressSurvivesARestartWithTheTrip() {
        val spec = TripSpec("/d", "Home", "text", 10_000L, true, progress = TripProgress(100.0, 400.0, 3))
        assertEquals(spec, TripSpec.parse(spec.toJson()))
        assertNull(TripSpec.parse(spec.copy(progress = null).toJson())!!.progress)
    }

    @Test fun distancesAreShortEnoughForTheIsland() {
        val tr = Locale.forLanguageTag("tr")
        assertEquals("350 m", shortDistance(347.0, tr))
        assertEquals("1,0 km", shortDistance(997.0, tr))
        assertEquals("7,9 km", shortDistance(7_888.0, tr))
        assertEquals("7.9 km", shortDistance(7_888.0, Locale.ENGLISH))
        assertEquals("23 km", shortDistance(23_400.0, tr))
    }
}
