package dev.rosty.phone.incall

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rosty.platform.recording.CapturePhase
import dev.rosty.platform.recording.RecordingState
import dev.rosty.testing.ShotTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

/** The Record button of the call screen: every state of it, beside the Held card too, and its elapsed time. */
@Config(sdk = [35])
class RecordButtonTest : ShotTest() {
    private val options =
        RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = CHANGE_THRESHOLD))

    private fun record(phase: CapturePhase?) = RecordUi(7, phase?.let { RecordingState(it, 65_000, null) })

    private fun snap(
        name: String,
        record: RecordUi,
        ui: InCallUi = InCallHarness().ui,
        fontScale: Float = 1f,
    ) {
        for (dark in listOf(false, true)) {
            composeFrame(dark = dark, fontScale = fontScale) { HostedInCall(InCallShotHarness(ui), record = record) }
            advance(1_900)
            compose.onRoot().captureRoboImage(
                filePath = "screenshots/$name-${if (dark) "dark" else "light"}.png",
                roborazziOptions = options,
            )
        }
    }

    @Test fun idle() = snap("recording-incall-idle", record(null))

    @Test fun recording() = snap("recording-incall-recording", record(CapturePhase.Recording))

    @Test fun recordingAtLargeFont() =
        snap(
            "recording-incall-recording-fs2",
            record(CapturePhase.Recording),
            fontScale = 2f,
        )

    @Test fun silent() = snap("recording-incall-no-sound", record(CapturePhase.NoAudio))

    @Test fun besideTheHeldCall() =
        snap("recording-incall-two-calls", record(CapturePhase.Recording), InCallHarness(twoCalls()).ui)

    @Test fun besideTheHeldCallAtLargeFont() =
        snap(
            "recording-incall-two-calls-fs2",
            record(CapturePhase.Recording),
            InCallHarness(twoCalls()).ui,
            fontScale = 2f,
        )

    @Test fun aTapNamesTheCallAndTheButtonSaysWhatItDoes() {
        val taps = mutableListOf<Int>()
        composeFrame {
            HostedInCall(
                InCallShotHarness(InCallHarness().ui),
                record = record(CapturePhase.NoAudio),
                onRecord = { taps += it },
            )
        }
        advance(500)
        compose
            .onNodeWithTag(InCallTags.Record)
            .assertContentDescriptionEquals("${inCallStrings.recordStop}, ${inCallStrings.recordSilent}")
            .performClick()
        assertEquals(listOf(7), taps)
    }

    @Test fun withoutRecordingThereIsNoButton() {
        composeFrame { HostedInCall(InCallShotHarness(InCallHarness().ui)) }
        advance(500)
        assertEquals(0, compose.onAllNodesWithTag(InCallTags.Record).fetchSemanticsNodes().size)
    }

    @Test fun theElapsedTimeCountsOnlyWhileSoundIsRecorded() {
        assertEquals(0L, (null as RecordingState?).elapsedMs(9_000))
        assertEquals(1_500L, RecordingState(CapturePhase.Paused, 1_500, null).elapsedMs(9_000))
        assertEquals(3_500L, RecordingState(CapturePhase.Recording, 1_500, 7_000).elapsedMs(9_000))
    }
}
