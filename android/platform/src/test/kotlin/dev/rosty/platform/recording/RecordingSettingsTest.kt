package dev.rosty.platform.recording

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.platform.notify.PlatformChannels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The switch waits for the notice; the notification is silent and names nobody. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordingSettingsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun everythingIsOffAtFirst() {
        assertEquals(RecordingSettings(), RecordingSettingsStore.of(context).settings.value)
    }

    @Test fun theSwitchNeedsTheNotice() {
        val store = RecordingSettingsStore.of(context)
        assertFalse(store.setEnabled(true))
        assertFalse(store.settings.value.enabled)
        store.acceptNotice(5)
        assertTrue(store.settings.value.enabled)
        assertTrue(store.setEnabled(false))
        assertTrue("accepted once", store.setEnabled(true))
    }

    @Test fun theChoicesSurviveAProcess() {
        with(RecordingSettingsStore.of(context)) {
            acceptNotice(5)
            setAuto(AutoRecord.Chosen)
            setChosen(listOf("2", "1", "2"))
            setLimits(RecordingLimits(30, 1_000))
        }
        val expected = RecordingSettings(true, 5, AutoRecord.Chosen, listOf("1", "2"), RecordingLimits(30, 1_000))
        assertEquals(expected, RecordingSettingsStore.of(context).settings.value)
    }

    @Test fun theServiceIsForegroundAndSilent() {
        val controller = Robolectric.buildService(CallRecordingService::class.java).create()
        CallRecordingService.foreground(context).hold()
        controller.startCommand(0, 1)
        val service = shadowOf(controller.get())
        assertEquals(CallRecordingService.ID, service.lastForegroundNotificationId)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, controller.get().foregroundServiceType)
        val notification = service.lastForegroundNotification
        assertEquals(PlatformChannels.ONGOING_CALL, notification.channelId)
        assertNull(notification.sound)
        assertEquals("Recording call", notification.extras.getString(Notification.EXTRA_TITLE))
        CallRecordingService.foreground(context).release()
        shadowOf(context.mainLooper).idle()
        assertTrue(service.isStoppedBySelf)
        controller.destroy()
    }

    /** A recording that ended before Android delivered the start: the service still goes foreground, then ends itself. */
    @Test fun aLateStartEndsItself() {
        val foreground = CallRecordingService.foreground(context)
        foreground.hold()
        foreground.release()
        shadowOf(context.mainLooper).idle()
        val controller = Robolectric.buildService(CallRecordingService::class.java).create().startCommand(0, 1)
        val service = shadowOf(controller.get())
        assertEquals(CallRecordingService.ID, service.lastForegroundNotificationId)
        assertTrue(service.isStoppedBySelf)
        controller.destroy()
    }
}
