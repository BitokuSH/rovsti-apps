package dev.rosty.stops.trip

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rosty.design.time.SystemRostyClock
import dev.rosty.platform.PlatformComponents
import dev.rosty.platform.location.TripAlarm
import dev.rosty.platform.location.TripClock
import dev.rosty.stops.MainActivity
import dev.rosty.stops.SampleStops
import dev.rosty.stops.TestStopsApp
import dev.rosty.testing.FixedClock
import dev.rosty.testing.ShadowNoopMagnifier
import dev.rosty.testing.ShotTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.Locale
import java.util.TimeZone

/**
 * The alarm as it opens from the background (owner bug: the auto-fired alarm with the app in the background looked
 * broken): the full-screen intent's activity on a cold app, through the real entry ([TripAlarm.alarmScreen], the
 * app's [PlatformComponents]), with no map or app page under it. Goldens `r4-alarm-bg-*`; the notification's own
 * title and actions in English and Turkish.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    sdk = [35],
    application = TestStopsApp::class,
    qualifiers = ShotTest.PORTRAIT,
    shadows = [ShadowNoopMagnifier::class],
)
class AlarmBackgroundTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun activityContexts() {
            System.setProperty("robolectric.createActivityContexts", "true")
        }
    }

    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = RuntimeEnvironment.getApplication() as TestStopsApp

    private val options =
        RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = ShotTest.CHANGE_THRESHOLD))

    @Before fun pin() {
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        TripClock.clock = FixedClock()
        // What RostyStopsApp installs at process start.
        PlatformComponents.install(
            PlatformComponents(mainActivity = MainActivity::class.java, tripAlarm = StopsAlarmActivity::class.java),
        )
    }

    @After fun reset() {
        TripClock.clock = SystemRostyClock
        if (TripAlarm.ringing) TripAlarm.stopRinging(app)
    }

    private fun idle() =
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }

    /** Rings with a trip on file (or none: the settings' test ring) and opens what the full-screen intent opens. */
    private fun open(trip: Boolean = true): ActivityScenario<StopsAlarmActivity> {
        if (trip) app.container.fake.trip = SampleStops.pierW to SampleStops.pierE
        app.container.fakeAlarm.ringing = true
        assertEquals(StopsAlarmActivity::class.java, TripAlarm.alarmScreen())
        val intent =
            Intent(app, TripAlarm.alarmScreen())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val scenario = ActivityScenario.launch<StopsAlarmActivity>(intent)
        idle()
        compose.waitForIdle()
        idle()
        return scenario
    }

    private fun shot(
        name: String,
        trip: Boolean = true,
    ) {
        val scenario = open(trip)
        compose.onNodeWithTag(AlarmTags.Dismiss, useUnmergedTree = true).assertIsDisplayed()
        compose.onRoot().captureRoboImage("screenshots/r4-alarm-bg-$name.png", options)
        scenario.close()
    }

    @Test fun light() = shot("light")

    @Config(qualifiers = "+night")
    @Test
    fun dark() = shot("dark")

    @Config(qualifiers = "tr-rTR-w411dp-h891dp-xxhdpi")
    @Test
    fun turkish() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        shot("tr-light")
    }

    @Test fun fontScale2() {
        RuntimeEnvironment.setFontScale(2f)
        shot("fs2-light")
    }

    @Config(qualifiers = "+w891dp-h411dp-land")
    @Test
    fun landscape() = shot("landscape-light")

    @Config(qualifiers = "+night")
    @Test
    fun noTripOnFileDark() = shot("test-ring-dark", trip = false)

    @Test fun theFaceNamesTheTripAndTheClock() {
        val scenario = open()
        compose.onNodeWithText("Crossed Pier West – Pier East").assertIsDisplayed()
        compose.onNodeWithText("10:30").assertIsDisplayed()
        compose.onNodeWithText("Snooze 5 min").assertIsDisplayed()
        scenario.close()
    }

    @Test fun dismissAnswersAndTheFaceCloses() {
        val scenario = open()
        compose.onNodeWithTag(AlarmTags.Dismiss, useUnmergedTree = true).performClick()
        idle()
        compose.waitForIdle()
        idle()
        assertEquals(1, app.container.fakeAlarm.dismissed)
        assertClosed(scenario)
    }

    @Test fun anAnswerElsewhereClosesIt() {
        val scenario = open()
        // The notification's Snooze, the app or the ring timeout: TripAlarm.stopRinging broadcasts the close.
        app.sendBroadcast(Intent(TripAlarm.ACTION_CLOSE).setPackage(app.packageName))
        idle()
        assertClosed(scenario)
    }

    private fun assertClosed(scenario: ActivityScenario<StopsAlarmActivity>) {
        var finishing = false
        if (scenario.state != Lifecycle.State.DESTROYED) scenario.onActivity { finishing = it.isFinishing }
        assertTrue("closed: ${scenario.state}", finishing || scenario.state == Lifecycle.State.DESTROYED)
    }

    @Test fun aStaleTapWithNothingRingingCloses() {
        app.container.fakeAlarm.ringing = false
        val controller = Robolectric.buildActivity(StopsAlarmActivity::class.java).create()
        assertTrue(controller.get().isFinishing)
    }

    @Test fun theOldPlatformScreenForwardsToTheAppsFace() {
        TripAlarm.ring(app, test = true, planOverride = """{"sound":false,"vibrate":true}""")
        val controller = Robolectric.buildActivity(dev.rosty.bridge.AlarmActivity::class.java).create()
        assertTrue(controller.get().isFinishing)
        val next = shadowOf(app).nextStartedActivity
        assertEquals(StopsAlarmActivity::class.java.name, next.component?.className)
    }

    /** The heads-up's own words: library strings the app's `alarm_*` strings once replaced ("Snooze %1$d min"). */
    @Test fun theNotificationActionsReadRightInEnglish() = notificationWords("Wake up", "Snooze", "Dismiss")

    @Config(qualifiers = "tr-rTR-w411dp-h891dp-xxhdpi")
    @Test
    fun theNotificationActionsReadRightInTurkish() = notificationWords("Uyanın", "Ertele", "Kapat")

    private fun notificationWords(
        title: String,
        snooze: String,
        dismiss: String,
    ) {
        TripAlarm.ring(app, test = true, planOverride = """{"sound":false,"vibrate":true}""")
        val manager = app.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(manager).getNotification(TripAlarm.NOTIFICATION_ID)
        assertEquals(title, posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf(snooze, dismiss), posted.actions.map { it.title.toString() })
        assertFalse(posted.actions.any { it.title.contains("%") })
        assertEquals(
            StopsAlarmActivity::class.java.name,
            shadowOf(posted.fullScreenIntent).savedIntent.component?.className,
        )
    }
}
