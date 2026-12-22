package dev.rosty.phone.settings.recording

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.design.controls.CapsuleButton
import dev.rosty.design.controls.CapsuleStyle
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.ios.foundation.LocalIosBackdrop
import dev.rosty.design.list.InsetGroupedSection
import dev.rosty.design.list.ListRow
import dev.rosty.design.list.ListRowChevron
import dev.rosty.design.list.ListRowSwitch
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Spacing
import dev.rosty.phone.R
import dev.rosty.phone.recording.IconTap
import dev.rosty.phone.settings.ActionRow
import dev.rosty.phone.settings.GroupFooter
import dev.rosty.phone.settings.NoGutter
import dev.rosty.platform.recording.AutoRecord
import dev.rosty.platform.recording.RecordingSettings
import dev.rosty.shell.settings.SettingsPage
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/** Test tags of the Call Recording page and its notice. */
object RecordingSettingsTags {
    const val Page = "recording-settings-page"
    const val Switch = "recording-settings-switch"
    const val Add = "recording-settings-add"
    const val Days = "recording-settings-days"
    const val Size = "recording-settings-size"
    const val List = "recording-settings-list"
    const val ReadNotice = "recording-settings-read-notice"
    const val Notice = "recording-notice"
    const val Accept = "recording-notice-accept"
    const val Decline = "recording-notice-decline"

    fun auto(value: AutoRecord) = "recording-settings-auto-${value.name.lowercase()}"

    fun chosen(title: String) = "recording-settings-chosen-$title"

    fun remove(title: String) = "recording-settings-remove-$title"
}

/** Someone whose calls are recorded by themselves, with every number of theirs that was added. */
@Immutable
data class ChosenPerson(
    val title: String,
    val numbers: ImmutableList<String>,
)

@Immutable
data class RecordingSettingsUi(
    val settings: RecordingSettings = RecordingSettings(),
    val chosen: ImmutableList<ChosenPerson> = persistentListOf(),
    /** "12 recordings, 34 MB"; null while the folder is read. */
    val stored: String? = null,
)

/** What the page can ask for. */
interface RecordingSettingsActions {
    fun switch(on: Boolean)

    fun auto(value: AutoRecord)

    fun addPerson()

    fun removePerson(person: ChosenPerson)

    fun chooseDays()

    fun chooseSize()

    fun openRecordings()

    fun readNotice()
}

/**
 * Settings, Call Recording. Off, the page is the switch and, when there are old recordings, the way to them. On, it adds
 * what records by itself and what is deleted by itself.
 */
@Composable
fun RecordingSettingsScreen(
    ui: RecordingSettingsUi,
    actions: RecordingSettingsActions,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onBackLongClick: (() -> Unit)? = null,
) {
    val settings = ui.settings
    SettingsPage(
        title = stringResource(R.string.rec_settings_title),
        modifier = modifier.testTag(RecordingSettingsTags.Page),
        onBack = onBack,
        onBackLongClick = onBackLongClick,
        horizontalPadding = NoGutter,
    ) {
        InsetGroupedSection {
            row {
                ListRowSwitch(
                    title = stringResource(R.string.rec_settings_switch),
                    checked = settings.enabled,
                    onCheckedChange = actions::switch,
                    modifier = Modifier.testTag(RecordingSettingsTags.Switch),
                )
            }
        }
        Footer(R.string.rec_settings_switch_footer)
        if (settings.enabled) {
            AutoSection(ui, actions)
            InsetGroupedSection(
                Modifier.padding(top = Spacing.l),
                header = stringResource(R.string.rec_settings_storage),
            ) {
                row {
                    ListRow(
                        title = stringResource(R.string.rec_settings_days),
                        meta = daysLabel(settings.limits.keepDays),
                        trailing = { ListRowChevron() },
                        onClick = actions::chooseDays,
                        modifier = Modifier.testTag(RecordingSettingsTags.Days),
                    )
                }
                row {
                    ListRow(
                        title = stringResource(R.string.rec_settings_size),
                        meta = sizeLabel(settings.limits.maxBytes),
                        trailing = { ListRowChevron() },
                        onClick = actions::chooseSize,
                        modifier = Modifier.testTag(RecordingSettingsTags.Size),
                    )
                }
            }
            Footer(R.string.rec_settings_storage_footer)
        }
        InsetGroupedSection(Modifier.padding(top = Spacing.l)) {
            row {
                ListRow(
                    title = stringResource(R.string.rec_list_title),
                    secondary = ui.stored,
                    trailing = { ListRowChevron() },
                    onClick = actions::openRecordings,
                    modifier = Modifier.testTag(RecordingSettingsTags.List),
                )
            }
            if (settings.noticeAccepted) {
                row {
                    ActionRow(
                        stringResource(R.string.rec_settings_read_notice),
                        actions::readNotice,
                        RecordingSettingsTags.ReadNotice,
                    )
                }
            }
        }
        Footer(R.string.rec_settings_private_footer)
    }
}

@Composable
private fun Footer(text: Int) = GroupFooter(stringResource(text), Modifier.padding(horizontal = Spacing.gutter))

@Composable
private fun AutoSection(
    ui: RecordingSettingsUi,
    actions: RecordingSettingsActions,
) {
    InsetGroupedSection(Modifier.padding(top = Spacing.l), header = stringResource(R.string.rec_settings_auto)) {
        for (value in AutoRecord.entries) row { AutoRow(value, value == ui.settings.auto) { actions.auto(value) } }
    }
    if (ui.settings.auto == AutoRecord.Chosen) {
        InsetGroupedSection(Modifier.padding(top = Spacing.l), header = stringResource(R.string.rec_settings_chosen)) {
            for (person in ui.chosen) row { ChosenRow(person) { actions.removePerson(person) } }
            row {
                ActionRow(
                    stringResource(R.string.rec_settings_add),
                    actions::addPerson,
                    RecordingSettingsTags.Add,
                )
            }
        }
    }
    Footer(R.string.rec_settings_auto_footer)
}

@Composable
private fun AutoRow(
    value: AutoRecord,
    chosen: Boolean,
    onClick: () -> Unit,
) {
    ListRow(
        title =
            stringResource(
                when (value) {
                    AutoRecord.Off -> R.string.rec_settings_auto_off
                    AutoRecord.All -> R.string.rec_settings_auto_all
                    AutoRecord.Chosen -> R.string.rec_settings_auto_chosen
                },
            ),
        trailing = {
            if (chosen) RostyIcon(RostyIcons.Checkmark, null, tint = RostyTheme.colors.accent, size = Spacing.xl)
        },
        onClick = onClick,
        extraSemantics = {
            role = Role.RadioButton
            selected = chosen
        },
        modifier = Modifier.testTag(RecordingSettingsTags.auto(value)),
    )
}

@Composable
private fun ChosenRow(
    person: ChosenPerson,
    onRemove: () -> Unit,
) {
    val remove = stringResource(R.string.rec_settings_remove)
    ListRow(
        title = person.title,
        secondary = person.numbers.joinToString(", ").takeIf { it != person.title },
        secondaryMaxLines = 3,
        trailing = {
            IconTap(
                RostyIcons.Trash,
                "$remove, ${person.title}",
                RostyTheme.colors.destructive,
                RecordingSettingsTags.remove(person.title),
                onRemove,
            )
        },
        modifier = Modifier.testTag(RecordingSettingsTags.chosen(person.title)),
    )
}

/**
 * The written notice, shown before recording is turned on for the first time: who is responsible, and what this phone may
 * not let the app hear. [onAccept] null shows it for reading only.
 */
@Composable
fun ColumnScope.RecordingNotice(
    onAccept: (() -> Unit)?,
    onClose: () -> Unit,
) {
    CompositionLocalProvider(LocalIosBackdrop provides null) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.gutter)
                .padding(top = Spacing.s, bottom = Spacing.xl)
                .testTag(RecordingSettingsTags.Notice),
        ) {
            RostyText(
                stringResource(R.string.rec_notice_title),
                modifier = Modifier.semantics { heading() },
                style = RostyTheme.type.title2,
            )
            NoticePart(R.string.rec_notice_duty_title, R.string.rec_notice_duty)
            NoticePart(R.string.rec_notice_law_title, R.string.rec_notice_law)
            NoticePart(R.string.rec_notice_limit_title, R.string.rec_notice_limit)
            NoticePart(R.string.rec_notice_store_title, R.string.rec_notice_store)
            if (onAccept != null) {
                CapsuleButton(
                    stringResource(R.string.rec_notice_accept),
                    onClick = onAccept,
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.l).testTag(RecordingSettingsTags.Accept),
                    style = CapsuleStyle.Filled,
                    fillWidth = true,
                )
            }
            CapsuleButton(
                stringResource(if (onAccept != null) R.string.rec_notice_decline else R.string.rec_notice_close),
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).testTag(RecordingSettingsTags.Decline),
                fillWidth = true,
            )
        }
    }
}

@Composable
private fun NoticePart(
    title: Int,
    body: Int,
) {
    RostyText(
        stringResource(title),
        modifier = Modifier.padding(top = Spacing.m),
        style = RostyTheme.type.headline,
    )
    RostyText(
        stringResource(body),
        modifier = Modifier.padding(top = Spacing.xs),
        style = RostyTheme.type.body,
        color = RostyTheme.colors.labelSecondary,
    )
}

/** The choices of "Delete after" and "Storage limit"; null is no limit. */
internal val DayChoices: List<Int?> = listOf(null, 30, 90, 365)
internal val SizeChoices: List<Long?> = listOf(null, 500 * MB, 1_000 * MB, 5_000 * MB)
private const val MB = 1_000_000L

@Composable
internal fun daysLabel(days: Int?): String = stringResource(daysText(days))

internal fun daysText(days: Int?): Int =
    when (days) {
        null -> R.string.rec_days_never
        30 -> R.string.rec_days_30
        90 -> R.string.rec_days_90
        else -> R.string.rec_days_365
    }

@Composable
internal fun sizeLabel(bytes: Long?): String = stringResource(sizeText(bytes))

internal fun sizeText(bytes: Long?): Int =
    when (bytes) {
        null -> R.string.rec_size_none
        500 * MB -> R.string.rec_size_500
        1_000 * MB -> R.string.rec_size_1000
        else -> R.string.rec_size_5000
    }

internal fun RecordingLimits.withDays(days: Int?) = copy(keepDays = days)

internal fun RecordingLimits.withBytes(bytes: Long?) = copy(maxBytes = bytes)
