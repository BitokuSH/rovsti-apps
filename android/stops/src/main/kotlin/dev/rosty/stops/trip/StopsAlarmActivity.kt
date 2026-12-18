package dev.rosty.stops.trip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.rosty.core.Outcome
import dev.rosty.core.model.stops.StopsPrefs
import dev.rosty.design.haptics.LocalRostyHaptics
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.time.LocalRostyClock
import dev.rosty.platform.location.TripAlarm
import dev.rosty.platform.location.TripClock
import dev.rosty.shell.settings.rememberDarkTheme
import dev.rosty.shell.shellContainer
import dev.rosty.stops.StopsContainer
import java.util.TimeZone

/**
 * The trip alarm over the lock screen and from the background (AD-ST3): what the alarm notification's full-screen
 * intent and its tap open (`PlatformComponents.tripAlarm`). It shows the app's own [AlarmFace] in the app's theme
 * (light or dark as the person chose, edge to edge), so the alarm looks the same whether Stops was open or not; before
 * this, the background path opened `:platform`'s plain-View `AlarmActivity` (black page, system grey buttons).
 *
 * The process may have been started just for this: the view model reads the trip from its file
 * ([AlarmAction.Opened]); until it has (a file read), the first frames are the face's wash alone, never a
 * half-filled face. Back is Snooze (as the native screen). It
 * closes on any answer: here, on the notification, in the app, or the ring timing out (`TripAlarm.ACTION_CLOSE`).
 */
class StopsAlarmActivity : ComponentActivity() {
    private val container: StopsContainer get() = shellContainer() as StopsContainer

    private var closerRegistered = false
    private val closer =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val alarm = container.alarm
        if (!alarm.ringing) {
            // A stale tap on an old notification: nothing is ringing.
            finish()
            return
        }
        registerReceiver(closer, IntentFilter(TripAlarm.ACTION_CLOSE), RECEIVER_NOT_EXPORTED)
        closerRegistered = true
        val model = viewModel()
        if (savedInstanceState == null) model.onAction(AlarmAction.Opened)
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = model.onAction(AlarmAction.Snooze)
            },
        )
        container.haptics.attach(window.decorView)
        setContent {
            val dark = container.commonSettings.rememberDarkTheme()
            LaunchedEffect(dark) {
                val bars =
                    SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    ) { dark }
                enableEdgeToEdge(bars, bars)
            }
            val state by model.state.collectAsState()
            val shown = state.alarm
            // Answered (here or anywhere): the face leaves with the alarm.
            var seen by remember { mutableStateOf(false) }
            LaunchedEffect(shown != null) {
                if (shown != null) {
                    seen = true
                } else if (seen) {
                    finish()
                }
            }
            RostyTheme(darkTheme = dark) {
                CompositionLocalProvider(
                    LocalRostyHaptics provides container.haptics,
                    LocalRostyClock provides TripClock.clock,
                ) {
                    AlarmFace(shown, model::onAction)
                }
            }
        }
    }

    override fun onDestroy() {
        if (closerRegistered) unregisterReceiver(closer)
        closerRegistered = false
        super.onDestroy()
    }

    private fun viewModel(): AlarmViewModel {
        val c = container
        val factory =
            viewModelFactory {
                initializer {
                    AlarmViewModel(
                        ops = c.ops,
                        control = c.alarm,
                        prefs = { (c.store.load() as? Outcome.Ok)?.value ?: StopsPrefs() },
                        dir = c.dataDir,
                        nowMs = TripClock::nowMillis,
                        tzOffsetS = { TimeZone.getDefault().getOffset(TripClock.nowMillis()) / MS_PER_S },
                    )
                }
            }
        return ViewModelProvider(this, factory)[AlarmViewModel::class.java]
    }

    private companion object {
        const val MS_PER_S = 1000
    }
}
