package dev.rosty.contacts.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import dev.rosty.contacts.ContactsContainer
import dev.rosty.contacts.R
import dev.rosty.contacts.people.LocalLinkStep
import dev.rosty.contacts.people.LocalPeopleUi
import dev.rosty.core.model.walocal.WaLocalState
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.ios.component.IosText
import dev.rosty.design.ios.foundation.IosTheme
import dev.rosty.design.media.QrCode
import dev.rosty.design.media.QrModules
import dev.rosty.design.overlay.AlertAction
import dev.rosty.design.overlay.AlertEntry
import dev.rosty.design.overlay.AlertRole
import dev.rosty.design.overlay.LocalOverlayOrNull
import dev.rosty.design.text.GlassTextField
import dev.rosty.design.text.imeOverlapPadding
import dev.rosty.people.sync.PeopleSyncSource
import dev.rosty.shell.settings.IosSettingsGroup
import dev.rosty.shell.settings.IosSettingsItem
import dev.rosty.shell.settings.SettingsPage
import kotlinx.collections.immutable.persistentListOf

/** Test tags of the "Names and Photos From" page. */
object PeopleSourceTags {
    const val Link = "people-source-link"
    const val LinkCode = "people-source-link-code"
    const val Phone = "people-source-phone"
    const val Qr = "people-source-qr"
    const val Code = "people-source-code"
    const val Cancel = "people-source-cancel"
    const val Unlink = "people-source-unlink"

    fun source(value: String): String = "people-source-$value"
}

/** The page over [ContactsContainer.localPeople]; a link under way stops when the page goes. */
@Composable
fun PeopleSourceEntry(
    container: ContactsContainer,
    onBack: () -> Unit,
    onBackLongClick: () -> Unit,
) {
    val local = container.localPeople
    val ui by local.ui.collectAsState()
    DisposableEffect(local) {
        local.refresh()
        onDispose { local.cancelLink() }
    }
    PeopleSourcePage(
        ui = ui,
        onSelect = local::setSource,
        onLink = local::link,
        onCancel = local::cancelLink,
        onUnlink = local::unlink,
        onBack = onBack,
        onBackLongClick = onBackLongClick,
    )
}

/** The word for a [PeopleSyncSource] (the WhatsApp row's value and this page's choices). */
@Composable
internal fun peopleSourceName(source: String): String =
    stringResource(
        when (source) {
            PeopleSyncSource.LOCAL -> R.string.settings_people_source_local
            PeopleSyncSource.OFF -> R.string.settings_people_source_off
            else -> R.string.settings_people_source_gateway
        },
    )

/**
 * "Names and Photos From" (AD-WA13): the gateway, this phone (Contacts' own linked device, which only looks people
 * up), or off. With this phone chosen, the link section links by QR code or by a code for a phone number, and unlinks.
 */
@Composable
fun PeopleSourcePage(
    ui: LocalPeopleUi,
    onSelect: (String) -> Unit,
    onLink: (String?) -> Unit,
    onCancel: () -> Unit,
    onUnlink: () -> Unit,
    onBack: (() -> Unit)? = null,
    onBackLongClick: (() -> Unit)? = null,
) {
    SettingsPage(
        title = stringResource(R.string.settings_people_source),
        modifier = Modifier.imeOverlapPadding(),
        onBack = onBack,
        onBackLongClick = onBackLongClick,
    ) {
        IosSettingsGroup(
            items =
                PeopleSyncSource.all.map { value ->
                    val chosen = value == ui.source
                    IosSettingsItem(
                        title = {
                            Box(
                                Modifier.testTag(PeopleSourceTags.source(value)).semantics {
                                    role = Role.RadioButton
                                    this.selected = chosen
                                },
                            ) { IosText(peopleSourceName(value)) }
                        },
                        trailingContent =
                            if (chosen) {
                                { RostyIcon(RostyIcons.Checkmark, null, tint = IosTheme.tint) }
                            } else {
                                { NoChevron() }
                            },
                        onClick = { if (!chosen) onSelect(value) },
                    )
                },
        )
        SettingsFootnote(
            stringResource(
                when (ui.source) {
                    PeopleSyncSource.LOCAL -> R.string.settings_people_source_local_footer
                    PeopleSyncSource.OFF -> R.string.settings_people_source_off_footer
                    else -> R.string.settings_people_source_gateway_footer
                },
            ),
        )
        if (ui.source == PeopleSyncSource.LOCAL) LocalLinkSection(ui, onLink, onCancel, onUnlink)
    }
}

@Composable
private fun LocalLinkSection(
    ui: LocalPeopleUi,
    onLink: (String?) -> Unit,
    onCancel: () -> Unit,
    onUnlink: () -> Unit,
) {
    val stored = ui.stored
    val step = ui.step
    when {
        step is LocalLinkStep.Unlinking -> {
            IosSettingsGroup(items = listOf(statusRow(stringResource(R.string.settings_local_unlinking))))
        }

        stored != null -> {
            LinkedGroup(stored.phone, onUnlink)
        }

        step is LocalLinkStep.Starting -> {
            IosSettingsGroup(
                items = listOf(statusRow(stringResource(R.string.settings_local_connecting)), cancelRow(onCancel)),
            )
        }

        step is LocalLinkStep.Pairing -> {
            PairingGroup(step, onCancel)
        }

        else -> {
            LinkGroup((step as? LocalLinkStep.Failed)?.reason, onLink)
        }
    }
}

@Composable
private fun LinkedGroup(
    phone: String?,
    onUnlink: () -> Unit,
) {
    val overlay = LocalOverlayOrNull.current
    val title = stringResource(R.string.settings_local_unlink_title)
    val body = stringResource(R.string.settings_local_unlink_body)
    val unlink = stringResource(R.string.settings_local_unlink)
    val cancel = stringResource(R.string.settings_people_restart_cancel)
    IosSettingsGroup(
        title = stringResource(R.string.settings_local_title),
        items =
            listOf(
                IosSettingsItem(
                    icon = Tile(RostyIcons.CircleCheck),
                    title = { IosText(stringResource(R.string.settings_local_linked)) },
                    description = phone?.let { { IosText("+$it") } },
                ),
                IosSettingsItem(
                    icon = Tile(RostyIcons.Trash),
                    title = {
                        IosText(
                            unlink,
                            Modifier.testTag(PeopleSourceTags.Unlink),
                            color = IosTheme.colors.systemRed,
                        )
                    },
                    trailingContent = { NoChevron() },
                    onClick = {
                        if (overlay == null) {
                            onUnlink()
                        } else {
                            overlay.present(
                                AlertEntry(
                                    heading = title,
                                    message = body,
                                    actions =
                                        persistentListOf(
                                            AlertAction(cancel, AlertRole.Cancel),
                                            AlertAction(unlink, AlertRole.Destructive) { onUnlink() },
                                        ),
                                ),
                            )
                        }
                    },
                ),
            ),
    )
    SettingsFootnote(stringResource(R.string.settings_local_linked_footer))
}

@Composable
private fun LinkGroup(
    failed: String?,
    onLink: (String?) -> Unit,
) {
    val phone = rememberTextFieldState()
    IosSettingsGroup(
        title = stringResource(R.string.settings_local_title),
        items =
            listOf(
                IosSettingsItem(
                    icon = Tile(RostyIcons.QrCode),
                    title = {
                        IosText(
                            stringResource(R.string.settings_local_link_qr),
                            Modifier.testTag(PeopleSourceTags.Link),
                            color = IosTheme.tint,
                        )
                    },
                    trailingContent = { NoChevron() },
                    onClick = { onLink(null) },
                ),
            ),
    )
    GlassTextField(
        state = phone,
        placeholder = stringResource(R.string.settings_local_phone_hint),
        modifier = Modifier.fillMaxWidth().padding(vertical = SettingsMetrics.Gap).testTag(PeopleSourceTags.Phone),
        leading = RostyIcons.Phone,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        onSubmit = {
            phone.text
                .toString()
                .takeIf { it.any(Char::isDigit) }
                ?.let(onLink)
        },
    )
    IosSettingsGroup(
        items =
            listOf(
                IosSettingsItem(
                    icon = Tile(RostyIcons.Keypad),
                    title = {
                        IosText(
                            stringResource(R.string.settings_local_link_code),
                            Modifier.testTag(PeopleSourceTags.LinkCode),
                            color = IosTheme.tint,
                        )
                    },
                    trailingContent = { NoChevron() },
                    enabled = phone.text.any(Char::isDigit),
                    onClick = { onLink(phone.text.toString()) },
                ),
            ),
    )
    val note = stringResource(R.string.settings_local_link_footer)
    SettingsFootnote(failed?.let { stringResource(failureText(it)) + " " + note } ?: note)
}

@Composable
private fun PairingGroup(
    step: LocalLinkStep.Pairing,
    onCancel: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = SettingsMetrics.PairingGap),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SettingsMetrics.PairingGap),
    ) {
        val code = step.code
        if (code != null) {
            IosText(
                code.chunked(CODE_GROUP).joinToString(" "),
                Modifier.testTag(PeopleSourceTags.Code),
                style = IosTheme.typography.largeTitle,
                textAlign = TextAlign.Center,
            )
        } else {
            QrCode(
                step.qr?.let { m -> QrModules(m.side) { x, y -> m[x, y] } },
                Modifier.size(SettingsMetrics.QrSide).testTag(PeopleSourceTags.Qr),
            )
        }
        IosText(
            stringResource(
                if (code !=
                    null
                ) {
                    R.string.settings_local_pair_code_help
                } else {
                    R.string.settings_local_qr_help
                },
            ),
            style = IosTheme.typography.footnote,
            color = IosTheme.colors.secondaryLabel,
            textAlign = TextAlign.Center,
        )
    }
    IosSettingsGroup(items = listOf(cancelRow(onCancel)))
}

@Composable
private fun statusRow(text: String) =
    IosSettingsItem(
        icon = Tile(RostyIcons.Clock),
        title = { IosText(text) },
    )

@Composable
private fun cancelRow(onCancel: () -> Unit) =
    IosSettingsItem(
        title = {
            IosText(
                stringResource(R.string.settings_people_restart_cancel),
                Modifier.testTag(PeopleSourceTags.Cancel),
                color = IosTheme.tint,
            )
        },
        trailingContent = { NoChevron() },
        onClick = onCancel,
    )

private fun failureText(reason: String): Int =
    when (reason) {
        WaLocalState.LOGGED_OUT -> R.string.settings_local_failed_refused
        WaLocalState.BANNED -> R.string.settings_local_failed_banned
        WaLocalState.FAILED -> R.string.settings_local_failed_expired
        else -> R.string.settings_local_failed_other
    }

private const val CODE_GROUP = 4
