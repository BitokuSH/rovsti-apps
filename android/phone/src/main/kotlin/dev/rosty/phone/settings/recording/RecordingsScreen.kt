package dev.rosty.phone.settings.recording

import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.rosty.design.controls.EmptyState
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.theme.Spacing
import dev.rosty.phone.R
import dev.rosty.phone.recording.Playback
import dev.rosty.phone.recording.RecordingActions
import dev.rosty.phone.recording.RecordingRow
import dev.rosty.phone.recording.RecordingUi
import dev.rosty.phone.settings.ActionRow
import dev.rosty.phone.settings.GroupHeader
import dev.rosty.phone.settings.GroupedCell
import dev.rosty.shell.settings.SettingsLazyPage
import kotlinx.collections.immutable.ImmutableList

/** Test tags of the Recordings page. */
object RecordingsTags {
    const val Page = "recordings-page"
    const val Total = "recordings-total"
    const val Empty = "recordings-empty"
    const val DeleteAll = "recordings-delete-all"
}

/** Every recording on the phone, newest call first, with what they take together and Delete all. [rows] null: not read yet. */
@Composable
fun RecordingsScreen(
    rows: ImmutableList<RecordingUi>?,
    playback: State<Playback>,
    actions: RecordingActions,
    onDeleteAll: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onBackLongClick: (() -> Unit)? = null,
) {
    val withheld = stringResource(R.string.rec_withheld)
    SettingsLazyPage(
        title = stringResource(R.string.rec_list_title),
        modifier = modifier.testTag(RecordingsTags.Page),
        onBack = onBack,
        onBackLongClick = onBackLongClick,
    ) {
        if (rows == null) return@SettingsLazyPage
        if (rows.isEmpty()) {
            item(key = "empty") {
                Box(
                    Modifier.fillMaxWidth().padding(top = Spacing.xl).testTag(RecordingsTags.Empty),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyState(
                        icon = RostyIcons.Mic,
                        title = stringResource(R.string.rec_empty_title),
                        message = stringResource(R.string.rec_empty_message),
                    )
                }
            }
            return@SettingsLazyPage
        }
        item(key = "total") { GroupHeader(storedLabel(rows), Modifier.testTag(RecordingsTags.Total)) }
        itemsIndexed(rows, key = { _, row -> row.name }, contentType = { _, _ -> "recording" }) { at, row ->
            GroupedCell(at, rows.size) { RecordingRow(row, playback.value, actions, title = row.who ?: withheld) }
        }
        item(key = "delete-all") {
            GroupedCell(0, 1, Modifier.padding(top = Spacing.l)) {
                ActionRow(
                    stringResource(R.string.rec_delete_all),
                    onDeleteAll,
                    RecordingsTags.DeleteAll,
                    destructive = true,
                )
            }
        }
    }
}

/** "12 recordings, 34 MB". */
@Composable
internal fun storedLabel(rows: ImmutableList<RecordingUi>): String =
    pluralStringResource(
        R.plurals.rec_total,
        rows.size,
        rows.size,
        Formatter.formatShortFileSize(LocalContext.current, rows.sumOf { it.sizeBytes }),
    )
