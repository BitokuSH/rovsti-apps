package dev.rosty.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.rosty.design.chrome.LargeTitleScaffold
import dev.rosty.design.chrome.LocalContentInsets
import dev.rosty.design.chrome.ToolbarAction
import dev.rosty.design.controls.EmptyState
import dev.rosty.design.controls.GlassIconButton
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.ios.component.IosChevron
import dev.rosty.design.ios.component.IosText
import dev.rosty.design.list.InsetGroupedSection
import dev.rosty.design.list.ListRow
import dev.rosty.design.list.ListRowChevron
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Spacing
import dev.rosty.phone.setup.SetupAction
import dev.rosty.phone.setup.SetupUiState
import dev.rosty.phone.setup.setupSettingsItems
import dev.rosty.shell.settings.CommonSettings
import dev.rosty.shell.settings.CommonSettingsGroup
import dev.rosty.shell.settings.CommonSettingsPage
import dev.rosty.shell.settings.IosSettingsGroup
import dev.rosty.shell.settings.IosSettingsItem
import dev.rosty.shell.settings.SettingsPage
import kotlinx.collections.immutable.persistentListOf

/** Test tags of the Phone pages. */
object PhoneTags {
    const val Notice = "phone-notice-line"
    const val SetupButton = "phone-setup-button"
    const val SettingsButton = "phone-settings-button"
    const val SettingsPage = "phone-settings-page"
    const val StatsRow = "phone-settings-stats"
    const val NotesRow = "phone-settings-notes"
    const val SetupRow = "phone-settings-setup-row"
    const val VersionRow = "phone-settings-version-row"
    const val WhatsAppRow = "phone-settings-whatsapp-row"
    const val BlockedRow = "phone-settings-blocked-row"
    const val Placeholder = "phone-placeholder"
    const val RepliesRow = "phone-settings-replies-row"
    const val SpeedDialRow = "phone-settings-speed-dial-row"
    const val SimRow = "phone-settings-sim-row"
    const val DataRow = "phone-settings-data-row"
    const val BackupRow = "phone-settings-backup-row"
    const val RecordingRow = "phone-settings-recording-row"

    fun root(route: String) = "phone-root-$route"
}

/** What a tab root can do besides showing itself: the two toolbar buttons and the notice line. */
data class RootLinks(
    val openSettings: () -> Unit,
    val openSetup: () -> Unit,
)

/**
 * The toolbar of a tab root: Setup (the shield, only while the checklist is open) and the gear that pushes Settings.
 * The shield is the way back into the sheet once it was dismissed.
 */
@Composable
fun rootToolbar(
    setup: SetupUiState,
    links: RootLinks,
): kotlinx.collections.immutable.ImmutableList<ToolbarAction> {
    val setupLabel = stringResource(R.string.setup_open)
    val settingsLabel = stringResource(R.string.settings_open)
    return remember(setup.complete, setup.loaded, links, setupLabel, settingsLabel) {
        persistentListOf<ToolbarAction>().let { list ->
            val setupAction =
                ToolbarAction("setup", RostyIcons.Shield, setupLabel, onClick = links.openSetup)
            val gear = ToolbarAction("settings", RostyIcons.Gear, settingsLabel, onClick = links.openSettings)
            if (setup.loaded && !setup.complete) list.add(setupAction).add(gear) else list.add(gear)
        }
    }
}

/**
 * The line under the Recents title while Rosty is not the default phone app: calls and the call log only work as the
 * default phone app, so it says so and a tap opens the Setup sheet. A row of its own card, never an overlay, so the list
 * below it keeps its place.
 */
@Composable
fun NoticeLine(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    InsetGroupedSection(modifier.padding(top = PhoneMetrics.NoticeTop).testTag(PhoneTags.Notice)) {
        row {
            ListRow(
                title = stringResource(R.string.notice_not_default),
                secondary = stringResource(R.string.notice_not_default_action),
                leading = {
                    dev.rosty.design.icons.RostyIcon(
                        RostyIcons.Shield,
                        null,
                        tint = RostyTheme.colors.accent,
                        size = PhoneMetrics.NoticeIcon,
                    )
                },
                trailing = { ListRowChevron() },
                onClick = onClick,
            )
        }
    }
}

/**
 * A tab root before its own screen exists (Keypad E5.2, Recents E5.3, Favorites and Contacts E5.5): the large title, the
 * toolbar, an honest empty state that fills the page above the tab bar, and, on Recents, the notice line.
 */
@Composable
fun PhoneRootPlaceholder(
    route: String,
    title: String,
    icon: ImageVector,
    message: String,
    setup: SetupUiState,
    links: RootLinks,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    showNotice: Boolean = false,
) {
    LargeTitleScaffold(
        title = title,
        state = state,
        actions = rootToolbar(setup, links),
        modifier = modifier.testTag(PhoneTags.root(route)),
    ) {
        if (showNotice && setup.loaded && !setup.roleHeld) {
            item(key = "notice", contentType = "notice") { NoticeLine(links.openSetup) }
        }
        item(key = "placeholder", contentType = "placeholder") {
            val bottom = LocalContentInsets.current.calculateBottomPadding()
            Box(
                Modifier
                    .fillParentMaxHeight()
                    .fillMaxWidth()
                    .padding(bottom = bottom)
                    .testTag(PhoneTags.Placeholder),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(icon = icon, title = stringResource(R.string.coming_title), message = message)
            }
        }
    }
}

/** The Keypad before its field and keys exist (E5.2): no large title, the gear in the corner, the same empty state. */
@Composable
fun KeypadPlaceholder(
    links: RootLinks,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().testTag(PhoneTags.root("keypad"))) {
        Box(
            Modifier
                .align(Alignment.Center)
                .padding(bottom = LocalContentInsets.current.calculateBottomPadding())
                .testTag(PhoneTags.Placeholder),
        ) {
            EmptyState(
                icon = RostyIcons.Keypad,
                title = stringResource(R.string.coming_title),
                message = stringResource(R.string.keypad_coming_message),
            )
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = LocalContentInsets.current.calculateTopPadding() + PhoneMetrics.CornerInset)
                .padding(end = Spacing.gutter),
        ) {
            GlassIconButton(
                icon = RostyIcons.Gear,
                contentDescription = stringResource(R.string.settings_open),
                onClick = links.openSettings,
                modifier = Modifier.testTag(PhoneTags.SettingsButton),
            )
        }
    }
}

/** What the Settings page needs from the app. */
data class SettingsLinks(
    val openSetup: () -> Unit,
    val openWhatsApp: () -> Unit,
    val openStats: () -> Unit,
    val openCommon: (CommonSettingsPage) -> Unit,
    /** A tap on the version row; the seventh in a row opens Diagnostics. */
    val versionTapped: () -> Unit,
    /** Pushes one of the pages Settings opens (Blocked numbers, Quick replies, ...). */
    val openRoute: (PhoneRoute) -> Unit = {},
)

/**
 * Settings (E5.9a): the inset-grouped iOS page. The groups, top to bottom: Setup (progress), Calls (Blocked numbers,
 * Statistics), WhatsApp, the rows every app shares (Appearance, Haptics, About) and the version row, which
 * counts taps for the hidden Diagnostics page. [blockedCount] is the value on the Blocked numbers row (null hides it).
 */
@Composable
fun PhoneSettingsPage(
    setup: SetupUiState,
    settings: CommonSettings,
    versionName: String,
    links: SettingsLinks,
    modifier: Modifier = Modifier,
    blockedCount: Int? = null,
    /** Two or more SIMs: SIM choices is listed only then. */
    simChoices: Boolean = false,
    /** Call recording is on. */
    recording: Boolean = false,
    onBack: (() -> Unit)? = null,
    onBackLongClick: (() -> Unit)? = null,
    onSetupAction: (SetupAction) -> Unit = {},
) {
    val setupRows = setupSettingsItems(setup, onSetupAction)
    SettingsPage(
        title = stringResource(R.string.settings_title),
        modifier = modifier.testTag(PhoneTags.SettingsPage),
        onBack = onBack,
        onBackLongClick = onBackLongClick,
    ) {
        IosSettingsGroup(
            title = stringResource(R.string.settings_group_setup),
            items =
                listOf(
                    IosSettingsItem(
                        icon =
                            rememberVectorPainter(
                                if (setup.complete) RostyIcons.ShieldCheck else RostyIcons.Shield,
                            ),
                        title = {
                            IosText(
                                stringResource(
                                    if (setup.complete) R.string.settings_setup_done else R.string.settings_setup_row,
                                ),
                                Modifier.testTag(PhoneTags.SetupRow),
                            )
                        },
                        trailingContent = {
                            if (setup.loaded) IosText(setup.progressLabel)
                        },
                        onClick = links.openSetup,
                    ),
                ) + setupRows,
        )
        IosSettingsGroup(
            title = stringResource(R.string.settings_group_calls),
            items =
                listOf(
                    pageRow(
                        RostyIcons.Block,
                        R.string.settings_blocked,
                        PhoneTags.BlockedRow,
                        value = blockedCount?.takeIf { it > 0 }?.toString(),
                    ) { links.openRoute(PhoneRoute.Blocked) },
                    pageRow(
                        RostyIcons.BarChart,
                        R.string.settings_stats,
                        PhoneTags.StatsRow,
                        onClick = links.openStats,
                    ),
                    pageRow(RostyIcons.Pencil, R.string.settings_notes, PhoneTags.NotesRow) {
                        links.openRoute(PhoneRoute.Notes)
                    },
                    pageRow(RostyIcons.Message, R.string.settings_quick_replies, PhoneTags.RepliesRow) {
                        links.openRoute(PhoneRoute.QuickReplies)
                    },
                    pageRow(RostyIcons.Keypad, R.string.settings_speed_dial, PhoneTags.SpeedDialRow) {
                        links.openRoute(PhoneRoute.SpeedDialPage)
                    },
                    pageRow(
                        RostyIcons.Mic,
                        R.string.rec_settings_title,
                        PhoneTags.RecordingRow,
                        value = stringResource(if (recording) R.string.rec_state_on else R.string.rec_state_off),
                    ) { links.openRoute(PhoneRoute.CallRecording) },
                ) +
                    listOfNotNull(
                        if (simChoices) {
                            pageRow(RostyIcons.Phone, R.string.settings_sim_choices, PhoneTags.SimRow) {
                                links.openRoute(PhoneRoute.SimChoices)
                            }
                        } else {
                            null
                        },
                    ),
        )
        IosSettingsGroup(
            title = stringResource(R.string.settings_group_data),
            items =
                listOf(
                    pageRow(RostyIcons.Folder, R.string.set_row_data, PhoneTags.DataRow) {
                        links.openRoute(PhoneRoute.Data)
                    },
                    pageRow(RostyIcons.Download, R.string.settings_backup, PhoneTags.BackupRow) {
                        links.openRoute(PhoneRoute.Backup)
                    },
                ),
        )
        IosSettingsGroup(
            items =
                listOf(
                    IosSettingsItem(
                        icon = rememberVectorPainter(RostyIcons.WhatsApp),
                        title = {
                            IosText(stringResource(R.string.settings_whatsapp), Modifier.testTag(PhoneTags.WhatsAppRow))
                        },
                        onClick = links.openWhatsApp,
                    ),
                ),
        )
        CommonSettingsGroup(settings, links.openCommon)
        IosSettingsGroup(
            items =
                listOf(
                    IosSettingsItem(
                        title = {
                            IosText(
                                stringResource(R.string.settings_version),
                                Modifier.testTag(PhoneTags.VersionRow),
                            )
                        },
                        trailingContent = { IosText(versionName) },
                        onClick = links.versionTapped,
                    ),
                ),
        )
    }
}

/** A Settings row that pushes a page: a tinted glyph tile, the title, an optional value and the chevron. */
@Composable
private fun pageRow(
    icon: ImageVector,
    title: Int,
    tag: String,
    value: String? = null,
    onClick: () -> Unit,
): IosSettingsItem =
    IosSettingsItem(
        icon = rememberVectorPainter(icon),
        title = { IosText(stringResource(title), Modifier.testTag(tag)) },
        trailingContent =
            value?.let { shown ->
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(PhoneMetrics.ValueGap),
                    ) {
                        IosText(shown)
                        IosChevron()
                    }
                }
            },
        onClick = onClick,
    )
