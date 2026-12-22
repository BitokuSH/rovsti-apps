package dev.rosty.phone.recording

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.overlay.OverlayController
import dev.rosty.design.overlay.confirmDestructive
import dev.rosty.design.text.rtlSafe
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Sizes
import dev.rosty.design.theme.Spacing
import dev.rosty.phone.R

/** The nodes of a recording's row, the same on the Recordings page and in the Call details sheet. */
object RecordingTags {
    fun row(name: String) = "recording-$name"

    fun play(name: String) = "recording-play-$name"

    fun share(name: String) = "recording-share-$name"

    fun delete(name: String) = "recording-delete-$name"
}

/** What can be done with a recording. */
interface RecordingActions {
    fun play(name: String)

    fun share(name: String)

    /** Asks first. */
    fun delete(name: String)
}

/**
 * One recording: play or pause, what it is, share and delete. [title] is the person on the Recordings page; inside a
 * call's own sheet it is null and the row says how long the recording is.
 */
@Composable
fun RecordingRow(
    recording: RecordingUi,
    playback: Playback,
    actions: RecordingActions,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    val context = LocalContext.current
    val here = playback.name == recording.name
    val playing = here && playback.playing
    val length = clockOf(recording.durationMs)
    val time = if (here && (playing || playback.positionMs > 0)) "${clockOf(playback.positionMs)} / $length" else length
    val detail =
        if (title != null) {
            "${dateTimeOf(recording.callMs)} · $time"
        } else {
            val source = stringResource(if (recording.fromLine) R.string.rec_source_line else R.string.rec_source_mic)
            "${Formatter.formatShortFileSize(context, recording.sizeBytes)} · $source"
        }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.rowMinTwoLine)
            .padding(horizontal = Spacing.xs)
            .testTag(RecordingTags.row(recording.name)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTap(
            if (playing) RostyIcons.Pause else RostyIcons.Play,
            stringResource(if (playing) R.string.rec_pause else R.string.rec_play),
            RostyTheme.colors.accent,
            RecordingTags.play(recording.name),
        ) { actions.play(recording.name) }
        Column(Modifier.weight(1f).padding(horizontal = Spacing.xs, vertical = Spacing.s)) {
            RostyText(
                (title ?: time).rtlSafe(),
                style = RostyTheme.type.body.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            RostyText(
                detail,
                style = RostyTheme.type.footnote.copy(fontFeatureSettings = "tnum"),
                color = RostyTheme.colors.labelSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconTap(
            RostyIcons.Share,
            stringResource(R.string.rec_share),
            RostyTheme.colors.accent,
            RecordingTags.share(recording.name),
        ) { actions.share(recording.name) }
        IconTap(
            RostyIcons.Trash,
            stringResource(R.string.rec_delete),
            RostyTheme.colors.destructive,
            RecordingTags.delete(recording.name),
        ) { actions.delete(recording.name) }
    }
}

/** An icon with a full touch target. */
@Composable
internal fun IconTap(
    icon: ImageVector,
    label: String,
    tint: Color,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(Sizes.touch)
            .clip(CircleShape)
            .testTag(tag)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        RostyIcon(icon, null, tint = tint, size = Spacing.xl)
    }
}

/** `3:05`, `1:02:11`. */
internal fun clockOf(ms: Long): String = DateUtils.formatElapsedTime(ms / DateUtils.SECOND_IN_MILLIS).trimZero()

/** `formatElapsedTime` writes `03:05`; the call timer beside it writes `3:05`. */
private fun String.trimZero(): String = if (length > 1 && startsWith('0')) drop(1) else this

@Composable
private fun dateTimeOf(ms: Long): String =
    DateUtils.formatDateTime(
        LocalContext.current,
        ms,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )

/** Deleting a recording cannot be undone, so it asks. */
internal fun OverlayController.confirmDeleteRecording(
    text: (Int) -> String,
    onConfirm: () -> Unit,
) {
    confirmDestructive(
        destructiveLabel = text(R.string.rec_delete),
        onConfirm = onConfirm,
        title = text(R.string.rec_delete_title),
        message = text(R.string.rec_delete_message),
        cancelLabel = text(R.string.set_cancel),
    )
}
