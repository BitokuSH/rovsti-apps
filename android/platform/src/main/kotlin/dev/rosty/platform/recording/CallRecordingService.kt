package dev.rosty.platform.recording

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import dev.rosty.core.log.RostyLog
import dev.rosty.platform.R
import dev.rosty.platform.notify.NotificationIcon
import dev.rosty.platform.notify.NotificationKind
import dev.rosty.platform.notify.PlatformChannels

/**
 * Holds the foreground state (type `microphone`) while a call is recorded, so the recording goes on when the user
 * leaves the call screen. Its notification is silent and names nobody; the audio is [CallCapture]'s.
 */
class CallRecordingService : Service() {
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        lastStart = startId
        try {
            startForeground(ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            held = this
            if (!wanted) stopSelfResult(startId)
        } catch (e: RuntimeException) {
            // Started from the background without an exemption, or the microphone permission is gone.
            RostyLog.w(TAG, "the recording service was refused", e)
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (held === this) held = null
        super.onDestroy()
    }

    companion object {
        const val ID = 4108
        private const val REQ_OPEN = 41_080
        private const val TAG = "call-recording"

        internal fun notification(context: Context): Notification {
            PlatformChannels.ensure(context, PlatformChannels.ONGOING_CALL)
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val open = PendingIntent.getActivity(context, REQ_OPEN, launch, PendingIntent.FLAG_IMMUTABLE)
            return Notification
                .Builder(context, PlatformChannels.ONGOING_CALL)
                .let { NotificationIcon.apply(it, context, NotificationKind.CALL_ONGOING) }
                .setContentTitle(context.getString(R.string.rec_notif_title))
                .setContentText(context.getString(R.string.rec_notif_text))
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(open)
                .build()
        }

        /** A recording runs. Read by a start that arrives after the recording has already ended. */
        @Volatile private var wanted = false

        /** The service while it holds the foreground state. */
        @Volatile private var held: CallRecordingService? = null

        /** This service as the recorder's [RecordingForeground]. */
        fun foreground(context: Context): RecordingForeground =
            object : RecordingForeground {
                override fun hold() {
                    wanted = true
                    if (held != null) return
                    try {
                        ContextCompat.startForegroundService(context, Intent(context, CallRecordingService::class.java))
                    } catch (e: RuntimeException) {
                        RostyLog.w(TAG, "the recording service could not start", e)
                    }
                }

                // Never stopService: a service stopped before its startForeground takes the process down, so a start
                // still on its way ends itself.
                override fun release() {
                    wanted = false
                    Handler(Looper.getMainLooper()).post {
                        held?.takeIf { !wanted }?.let { it.stopSelfResult(it.lastStart) }
                    }
                }
            }
    }
}
