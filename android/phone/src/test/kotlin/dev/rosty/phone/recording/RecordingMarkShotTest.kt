package dev.rosty.phone.recording

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rosty.design.overlay.Detent
import dev.rosty.phone.details.CallHarness
import dev.rosty.phone.details.DetailsSample
import dev.rosty.phone.details.presentCall
import dev.rosty.phone.recents.HostedRecents
import dev.rosty.phone.recents.RecentsHarness
import dev.rosty.phone.recents.RecentsItem
import dev.rosty.phone.recents.RecentsSample
import dev.rosty.phone.recents.RecentsStrings
import dev.rosty.phone.recents.RecentsTags
import dev.rosty.testing.ShotTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

/** A recorded call in Recents (the small microphone) and its recordings in the Call details sheet. */
@Config(sdk = [35])
class RecordingMarkShotTest : ShotTest() {
    private val options =
        RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = CHANGE_THRESHOLD))

    private fun recents() =
        RecentsHarness(
            RecentsSample.ui(
                RecentsSample.rows(sim = true).map { item ->
                    if (item is RecentsItem.Row && item.row.key in setOf("2", "3", "7")) {
                        RecentsItem.Row(item.row.copy(recorded = true))
                    } else {
                        item
                    }
                },
            ),
        )

    private fun snap(
        name: String,
        fontScale: Float = 1f,
        after: (RecentsHarness) -> Unit = {},
    ) {
        for (dark in listOf(false, true)) {
            val h = recents()
            composeFrame(dark = dark, fontScale = fontScale) {
                HostedRecents(h, RecentsStrings(compose.activity.resources))
            }
            advance(500)
            after(h)
            advance(1_600)
            compose.onRoot().captureRoboImage(
                filePath = "screenshots/$name-${if (dark) "dark" else "light"}.png",
                roborazziOptions = options,
            )
        }
    }

    @Test fun marked() {
        snap("recording-recents")
        assertEquals(1, compose.onAllNodesWithTag(RecentsTags.recorded("2"), true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag(RecentsTags.recorded("5"), true).fetchSemanticsNodes().size)
    }

    @Test fun markedAtLargeFont() = snap("recording-recents-fs2", fontScale = 2f)

    private fun details(
        name: String,
        fontScale: Float = 1f,
    ) = snap(name, fontScale) { h ->
        val call = CallHarness(DetailsSample.call(note = "Taxi receipt"))
        call.recordings = RecordingSample.list.subList(0, 2)
        compose.runOnUiThread { h.overlays.presentCall(call, Detent.Large) }
    }

    @Test fun callDetails() = details("recording-call-details")

    @Test fun callDetailsAtLargeFont() = details("recording-call-details-fs2", fontScale = 2f)

    @Test fun theDetailsRowPlaysItsRecording() {
        val h = recents()
        val played = mutableListOf<String>()
        composeFrame { HostedRecents(h, RecentsStrings(compose.activity.resources)) }
        advance(300)
        val call = CallHarness()
        call.recordings = RecordingSample.list.subList(0, 1)
        call.onPlay = { played += it }
        compose.runOnUiThread { h.overlays.presentCall(call, Detent.Large) }
        advance(1_600)
        compose.onNodeWithTag(RecordingTags.play("call-1")).performClick()
        assertEquals(listOf("call-1"), played)
    }
}
