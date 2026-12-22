package dev.rosty.phone.incall

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.rosty.design.glass.GlassPreset
import dev.rosty.design.glass.rostyGlass
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Sizes
import dev.rosty.design.theme.Spacing
import dev.rosty.phone.DECLINE_RED
import dev.rosty.phone.InCallMetrics
import dev.rosty.phone.call.OnAura
import dev.rosty.phone.recording.clockOf
import dev.rosty.platform.recording.CallRecorder
import dev.rosty.platform.recording.CapturePhase
import dev.rosty.platform.recording.RecordingState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** The Record button of the call on screen; [state] is null while the call is not recorded. */
@Immutable
data class RecordUi(
    val callId: Int,
    val state: RecordingState? = null,
)

/** The Record button for the call [id]: null when recording is off or this call cannot be recorded (WhatsApp, 112). */
internal fun CallRecorder.buttonFor(id: Int?): Flow<RecordUi?> =
    combine(recordable, state) { can, running ->
        when {
            id == null -> null
            else -> shownBy(id, running)?.let { RecordUi(id, it) } ?: RecordUi(id).takeIf { id in can }
        }
    }.distinctUntilChanged()

/** The elapsed recording time; like the call timer, only the text that reads it changes each second. */
@Composable
internal fun rememberRecordTimer(
    record: RecordUi?,
    elapsed: () -> Long,
): State<String> =
    produceState(clockOf(record?.state?.doneMs ?: 0), record) {
        val state = record?.state
        while (true) {
            val ms = state.elapsedMs(elapsed())
            value = clockOf(ms)
            if (state?.runningSinceMs == null) break
            delay(MS_PER_S - ms % MS_PER_S)
        }
    }

/** Pure: how long [this] recording is at [nowMs] of the elapsed clock. */
internal fun RecordingState?.elapsedMs(nowMs: Long): Long {
    if (this == null) return 0
    return doneMs + (runningSinceMs?.let { (nowMs - it).coerceAtLeast(0) } ?: 0)
}

/**
 * Record, as a frosted capsule at the end of the call screen's top row. While it records: a red dot and the elapsed
 * time; on hold "Paused"; "No sound" while Android gives the recorder only silence. [compact] (beside the Held card)
 * leaves the word out. It makes no sound, by the owner's decision.
 */
@Composable
internal fun RecordButton(
    record: RecordUi,
    strings: InCallStrings,
    timer: State<String>,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val phase = record.state?.phase
    val label =
        when (phase) {
            null -> strings.record.takeIf { !compact }
            CapturePhase.Paused -> strings.recordPaused.takeIf { !compact }
            CapturePhase.NoAudio -> strings.recordSilent.takeIf { !compact }
            CapturePhase.Starting, CapturePhase.Recording -> null
        }
    val spoken =
        when (phase) {
            null -> strings.recordStart
            CapturePhase.Paused -> "${strings.recordStop}, ${strings.recordPaused}"
            CapturePhase.NoAudio -> "${strings.recordStop}, ${strings.recordSilent}"
            CapturePhase.Starting, CapturePhase.Recording -> strings.recordStop
        }
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .sizeIn(minWidth = Sizes.touch, minHeight = Sizes.touch)
            .testTag(InCallTags.Record)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = InCallMetrics.TopBar)
                .clip(CircleShape)
                .rostyGlass(GlassPreset.CallControl, CircleShape, "call.record", outerShadow = false)
                .padding(horizontal = InCallMetrics.RecordPadX),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            RecordDot(running = phase == CapturePhase.Starting || phase == CapturePhase.Recording)
            if (label != null) {
                RostyText(label, style = RostyTheme.type.subheadline, color = OnAura, maxLines = 1)
            } else if (phase == CapturePhase.Starting || phase == CapturePhase.Recording) {
                RecordTime(timer)
            }
        }
    }
}

/** The one text of the button that changes every second. */
@Composable
private fun RecordTime(timer: State<String>) {
    RostyText(
        timer.value,
        modifier = Modifier.testTag(InCallTags.RecordTime),
        style = RostyTheme.type.subheadline.copy(fontFeatureSettings = "tnum"),
        color = OnAura,
        maxLines = 1,
    )
}

/** Red and full while sound is being recorded, a red ring otherwise. */
@Composable
private fun RecordDot(running: Boolean) {
    val red = Color(DECLINE_RED)
    Box(
        Modifier
            .size(InCallMetrics.RecordDot)
            .then(
                if (running) {
                    Modifier.background(red, CircleShape)
                } else {
                    Modifier.border(InCallMetrics.RecordRing, red, CircleShape)
                },
            ),
    )
}

private const val MS_PER_S = 1000L
