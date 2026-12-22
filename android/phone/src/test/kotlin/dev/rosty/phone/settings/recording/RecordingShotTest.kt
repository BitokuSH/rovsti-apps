package dev.rosty.phone.settings.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.phone.HostedPhone
import dev.rosty.phone.PhoneHarness
import dev.rosty.phone.PhoneRoute
import dev.rosty.phone.PhoneSample
import dev.rosty.phone.recording.NoRecordingActions
import dev.rosty.phone.recording.Playback
import dev.rosty.phone.recording.RecordingActions
import dev.rosty.phone.recording.RecordingSample
import dev.rosty.phone.recording.RecordingTags
import dev.rosty.platform.recording.AutoRecord
import dev.rosty.platform.recording.RecordingSettings
import dev.rosty.testing.ShotTest
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

internal object NoRecordingSettings : RecordingSettingsActions {
    override fun switch(on: Boolean) = Unit

    override fun auto(value: AutoRecord) = Unit

    override fun addPerson() = Unit

    override fun removePerson(person: ChosenPerson) = Unit

    override fun chooseDays() = Unit

    override fun chooseSize() = Unit

    override fun openRecordings() = Unit

    override fun readNotice() = Unit
}

/** Call recording in Settings: its page off and on, the notice, and the Recordings list; and what their rows ask for. */
@Config(sdk = [35])
class RecordingShotTest : ShotTest() {
    private val options =
        RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = CHANGE_THRESHOLD))

    private val stopped = mutableStateOf(Playback())

    private val asked = mutableListOf<String>()

    private val actions =
        object : RecordingSettingsActions {
            override fun switch(on: Boolean) = say("switch $on")

            override fun auto(value: AutoRecord) = say("auto $value")

            override fun addPerson() = say("add")

            override fun removePerson(person: ChosenPerson) = say("remove ${person.title}")

            override fun chooseDays() = say("days")

            override fun chooseSize() = say("size")

            override fun openRecordings() = say("list")

            override fun readNotice() = say("notice")
        }

    private fun say(what: String) {
        asked += what
    }

    private val on =
        RecordingSettingsUi(
            settings =
                RecordingSettings(
                    enabled = true,
                    noticeAcceptedMs = 1,
                    auto = AutoRecord.Chosen,
                    chosen = listOf("+905551112233", "+902125550101", "+4930123456"),
                    limits = RecordingLimits(keepDays = 90, maxBytes = 1_000_000_000),
                ),
            chosen =
                persistentListOf(
                    ChosenPerson("+49 30 1234567", persistentListOf("+49 30 1234567")),
                    ChosenPerson("Ayse Yilmaz", persistentListOf("+90 555 111 22 33", "+90 212 555 01 01")),
                ),
            stored = "4 recordings, 18 MB",
        )

    private fun snap(
        name: String,
        route: PhoneRoute,
        page: @Composable () -> Unit,
        fontScale: Float = 1f,
        before: (PhoneHarness) -> Unit = {},
    ) {
        for (dark in listOf(false, true)) {
            val h = PhoneHarness()
            composeFrame(dark = dark, fontScale = fontScale) {
                HostedPhone(h, PhoneSample.setup(), push = route, extra = page)
            }
            advance(600)
            before(h)
            compose.onRoot().captureRoboImage(
                filePath = "screenshots/$name-${if (dark) "dark" else "light"}.png",
                roborazziOptions = options,
            )
        }
    }

    private fun settings(
        name: String,
        ui: RecordingSettingsUi,
        fontScale: Float = 1f,
        before: (PhoneHarness) -> Unit = {},
    ) = snap(name, PhoneRoute.CallRecording, { RecordingSettingsScreen(ui, actions) }, fontScale, before)

    private fun recordings(
        name: String,
        fontScale: Float = 1f,
        playback: Playback = RecordingSample.playing,
    ) {
        val state = mutableStateOf(playback)
        snap(
            name,
            PhoneRoute.Recordings,
            { RecordingsScreen(RecordingSample.list, state, NoRecordingActions, {}) },
            fontScale,
        )
    }

    private fun showNotice(h: PhoneHarness) {
        compose.runOnUiThread { h.overlays.presentRecordingNotice(TITLE) { say("accept") } }
        advance(1_400)
    }

    /** Scrolls to [tag] (which only ends while the clock runs) and taps it. */
    private fun tap(tag: String) {
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.mainClock.autoAdvance = false
        advance(300)
    }

    @Test fun off() = settings("recording-settings-off", RecordingSettingsUi(stored = "0 recordings, 0 B"))

    @Test fun on() = settings("recording-settings-on", on)

    @Test fun onAtLargeFont() = settings("recording-settings-on-fs2", on, fontScale = 2f)

    @Test
    @Config(qualifiers = "+tr")
    fun onInTurkish() = settings("recording-settings-on-tr", on)

    @Test fun notice() = settings("recording-notice", RecordingSettingsUi()) { showNotice(it) }

    @Test
    @Config(qualifiers = "+tr")
    fun noticeInTurkish() = settings("recording-notice-tr", RecordingSettingsUi()) { showNotice(it) }

    @Test fun theNoticeIsAcceptedOnlyByItsButton() {
        val h = PhoneHarness()
        composeFrame(fontScale = 2f) {
            HostedPhone(h, PhoneSample.setup(), push = PhoneRoute.CallRecording, extra = {
                RecordingSettingsScreen(RecordingSettingsUi(), actions)
            })
        }
        advance(600)
        showNotice(h)
        tap(RecordingSettingsTags.Decline)
        advance(1_400)
        assertEquals(emptyList<String>(), asked)
        showNotice(h)
        tap(RecordingSettingsTags.Accept)
        advance(1_400)
        assertEquals(listOf("accept"), asked)
    }

    @Test fun theRowsAskForWhatTheySay() {
        composeFrame { RecordingSettingsScreen(on, actions) }
        advance(300)
        val tags =
            listOf(
                RecordingSettingsTags.auto(AutoRecord.All) to "auto All",
                RecordingSettingsTags.remove("Ayse Yilmaz") to "remove Ayse Yilmaz",
                RecordingSettingsTags.Add to "add",
                RecordingSettingsTags.Days to "days",
                RecordingSettingsTags.Size to "size",
                RecordingSettingsTags.List to "list",
                RecordingSettingsTags.ReadNotice to "notice",
            )
        for ((tag, _) in tags) tap(tag)
        assertEquals(tags.map { it.second }, asked)
    }

    @Test fun list() = recordings("recording-list")

    @Test fun listAtLargeFont() = recordings("recording-list-fs2", fontScale = 2f)

    @Test fun empty() =
        snap(
            "recording-list-empty",
            PhoneRoute.Recordings,
            { RecordingsScreen(persistentListOf(), stopped, NoRecordingActions, {}) },
        )

    @Test fun aRecordingIsPlayedSharedAndDeletedByItsButtons() {
        val spy =
            object : RecordingActions {
                override fun play(name: String) = say("play $name")

                override fun share(name: String) = say("share $name")

                override fun delete(name: String) = say("delete $name")
            }
        composeFrame {
            RecordingsScreen(RecordingSample.list, stopped, spy, { say("all") })
        }
        advance(300)
        compose.onNodeWithTag(RecordingTags.play("call-1")).performClick()
        compose.onNodeWithTag(RecordingTags.share("call-2")).performClick()
        compose.onNodeWithTag(RecordingTags.delete("call-1")).performClick()
        compose.onNodeWithTag(RecordingsTags.DeleteAll).performClick()
        assertEquals(listOf("play call-1", "share call-2", "delete call-1", "all"), asked)
    }

    private companion object {
        const val TITLE = "Before you record"
    }
}
