package dev.rosty.stops.trip

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.rosty.design.controls.CapsuleButton
import dev.rosty.design.controls.CapsuleStyle
import dev.rosty.design.motion.RostyMotion
import dev.rosty.design.overlay.OverlayEntry
import dev.rosty.design.overlay.OverlayScope
import dev.rosty.design.theme.RostyShapes
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Spacing
import dev.rosty.design.time.LocalRostyClock
import dev.rosty.stops.R
import dev.rosty.stops.home.OnSheet
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Test tags of the alarm and arrival UI. */
object AlarmTags {
    const val Screen = "alarm-screen"
    const val Clock = "alarm-clock"
    const val Dismiss = "alarm-dismiss"
    const val Snooze = "alarm-snooze"
    const val NoSnoozes = "alarm-no-snoozes"
    const val LastTrip = "last-trip"
    const val StartAgain = "last-trip-start"
    const val Save = "last-trip-save"
    const val Share = "last-trip-share"
    const val Close = "last-trip-close"
}

/**
 * The in-app alarm (GPUI `alarm_screen`): over everything while Stops is open, the [AlarmFace] that
 * `StopsAlarmActivity` shows over the lock screen (Dismiss, Snooze N min or "No snoozes left"). Back does not close
 * it: only an answer does. It leaves when the alarm view model drops the alarm.
 */
class AlarmEntry(
    private val viewModel: AlarmViewModel,
    title: String,
) : OverlayEntry(modal = true, title = title, dismissOnBack = false) {
    @Composable
    override fun Content(host: OverlayScope) {
        val state by viewModel.state.collectAsState()
        val alarm = state.alarm
        AnimatedVisibility(
            visibleState = this.state,
            enter = fadeIn(RostyMotion.appear(1f)),
            exit = fadeOut(RostyMotion.appear(1f)),
        ) {
            val shown = remember { arrayOfNulls<AlarmUi>(1) }
            if (alarm != null) shown[0] = alarm
            shown[0]?.let { OnSheet(titleGap = false) { AlarmFace(it, viewModel::onAction) } }
        }
    }
}

/**
 * The ringing alarm, the same face in the app (over the map) and over the lock screen (`StopsAlarmActivity`): an iOS
 * alarm's hierarchy on a red wash. "Wake up", the time large (fixed size: it is a picture, not text, as on the iOS lock
 * screen, so font scale 2 still fits), "Crossed A – B" (or "You crossed the line" with no trip on file), then at the
 * bottom the filled Dismiss and the Snooze capsule (or "No snoozes left"). It scrolls when font scale or a landscape
 * phone leaves too little height; landscape puts the actions beside the text. A null [alarm] (not read yet) draws the
 * wash only.
 */
@Composable
fun AlarmFace(
    alarm: AlarmUi?,
    onAction: (AlarmAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RostyTheme.colors
    val wash = colors.destructive
    Box(
        modifier
            .fillMaxSize()
            .background(colors.page)
            .background(Brush.verticalGradient(listOf(wash.copy(alpha = WASH_TOP), wash.copy(alpha = WASH_BOTTOM))))
            // The screen takes every touch: nothing under it answers while the alarm rings.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .testTag(AlarmTags.Screen),
    ) {
        // Not read yet (the lock-screen path on a cold start): the wash alone, never a half-filled face.
        if (alarm == null) return@Box
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth > maxHeight
            val height = maxHeight - Spacing.xl * 2
            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.xl, vertical = Spacing.xl),
                contentAlignment = Alignment.Center,
            ) {
                if (wide) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xl * 2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AlarmText(alarm, Modifier.weight(1f))
                        AlarmButtons(alarm, onAction, Modifier.weight(1f))
                    }
                } else {
                    // The text sits a little above the middle; the actions keep to the bottom, in thumb reach.
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = height),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Spacer(Modifier.height(Spacing.xl))
                        AlarmText(alarm, Modifier.fillMaxWidth())
                        AlarmButtons(alarm, onAction, Modifier.fillMaxWidth().padding(top = Spacing.xl * 2))
                    }
                }
            }
        }
    }
}

@Composable
private fun AlarmText(
    alarm: AlarmUi,
    modifier: Modifier,
) {
    val colors = RostyTheme.colors
    val type = RostyTheme.type
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        RostyText(stringResource(R.string.alarm_wake_up), style = type.title3, color = colors.labelSecondary)
        AlarmClock()
        val label = alarm.label
        RostyText(
            if (label != null) stringResource(R.string.alarm_crossed, label) else stringResource(R.string.alarm_line),
            Modifier.semantics { traversalIndex = -1f },
            // Balanced lines: "Crossed Pier West – / Pier East", never a lone last word.
            style = type.title1.copy(lineBreak = LineBreak.Heading),
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The time now, in the phone's 12/24-hour choice, read from [LocalRostyClock] and redrawn on the minute. */
@Composable
private fun AlarmClock() {
    val clock = LocalRostyClock.current
    val context = LocalContext.current
    var now by remember(clock) { mutableLongStateOf(clock.nowMillis()) }
    LaunchedEffect(clock) {
        while (true) {
            delay(MS_PER_MIN - now % MS_PER_MIN)
            now = clock.nowMillis()
        }
    }
    val pattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
    val text =
        remember(now, pattern) {
            Instant
                .ofEpochMilli(now)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern(pattern))
        }
    val size = with(LocalDensity.current) { CLOCK_SIZE.toSp() }
    RostyText(
        text,
        Modifier.testTag(AlarmTags.Clock),
        style =
            RostyTheme.type.largeTitle.copy(
                fontSize = size,
                lineHeight = size,
                fontWeight = FontWeight.Light,
                fontFeatureSettings = "tnum",
            ),
        maxLines = 1,
    )
}

@Composable
private fun AlarmButtons(
    alarm: AlarmUi,
    onAction: (AlarmAction) -> Unit,
    modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        CapsuleButton(
            stringResource(R.string.alarm_dismiss),
            { onAction(AlarmAction.Dismiss) },
            Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT).testTag(AlarmTags.Dismiss),
            style = CapsuleStyle.Filled,
            fillWidth = true,
        )
        val minutes = alarm.snoozeMin
        if (minutes != null) {
            CapsuleButton(
                stringResource(R.string.alarm_snooze, minutes),
                { onAction(AlarmAction.Snooze) },
                Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT).testTag(AlarmTags.Snooze),
                fillWidth = true,
            )
        } else {
            RostyText(
                stringResource(R.string.alarm_no_snoozes),
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = BUTTON_HEIGHT)
                    .wrapContentHeight()
                    .testTag(AlarmTags.NoSnoozes),
                style = RostyTheme.type.footnote,
                color = RostyTheme.colors.labelSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * S27, the last trip card (GPUI `last_trip_card`): "Arrived at Pier West – Pier East", "18 min · 3.4 km · 1 snooze",
 * then Start again, Save as stop, Share and Close (Close only hides it).
 */
@Composable
fun LastTripCard(viewModel: AlarmViewModel) {
    val state by viewModel.state.collectAsState()
    val last = state.shownLastTrip ?: return
    val colors = RostyTheme.colors
    val onAction = viewModel::onAction
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.gutter)
            .background(colors.groupedSurface, RostyShapes.card)
            .padding(Spacing.l)
            .testTag(AlarmTags.LastTrip),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        RostyText(
            stringResource(
                if (last.row.record.outcome == dev.rosty.core.model.stops.Outcome.Arrived) {
                    R.string.last_trip_arrived
                } else {
                    R.string.last_trip_stopped
                },
                last.row.title,
            ),
            style = RostyTheme.type.headline,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        RostyText(last.row.summaryLine, style = RostyTheme.type.subheadline, color = colors.labelSecondary)
        Row(
            Modifier.fillMaxWidth().padding(top = Spacing.s),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            CapsuleButton(
                stringResource(R.string.last_trip_start),
                { onAction(AlarmAction.StartAgain) },
                Modifier.testTag(AlarmTags.StartAgain),
                style = CapsuleStyle.Filled,
            )
            CapsuleButton(stringResource(R.string.last_trip_save), {
                onAction(AlarmAction.SaveLastTrip)
            }, Modifier.testTag(AlarmTags.Save))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            CapsuleButton(stringResource(R.string.last_trip_share), {
                onAction(AlarmAction.ShareLastTrip)
            }, Modifier.testTag(AlarmTags.Share))
            CapsuleButton(stringResource(R.string.last_trip_close), {
                onAction(AlarmAction.CloseLastTrip)
            }, Modifier.testTag(AlarmTags.Close))
        }
    }
}

private const val WASH_TOP = 0.45f
private const val WASH_BOTTOM = 0.12f
private const val MS_PER_MIN = 60_000L
