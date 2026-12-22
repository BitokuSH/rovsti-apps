package dev.rosty.phone.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.rosty.design.controls.CapsuleButton
import dev.rosty.design.controls.CapsuleStyle
import dev.rosty.design.controls.TextButton
import dev.rosty.design.haptics.LocalRostyHaptics
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.ios.foundation.LocalIosBackdrop
import dev.rosty.design.list.GroupedSectionScope
import dev.rosty.design.list.InsetGroupedSection
import dev.rosty.design.list.ListRow
import dev.rosty.design.overlay.LocalOverlayOrNull
import dev.rosty.design.overlay.SheetState
import dev.rosty.design.overlay.showToast
import dev.rosty.design.overlay.showUndo
import dev.rosty.design.text.GlassTextField
import dev.rosty.design.text.imeOverlapPadding
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Spacing
import dev.rosty.design.time.LocalRostyClock
import dev.rosty.phone.DetailsMetrics
import dev.rosty.phone.R
import dev.rosty.phone.details.photo.PersonPhoto
import dev.rosty.phone.details.photo.PersonPhotoAvatar
import dev.rosty.phone.people.rememberWhatsAppPicture
import dev.rosty.phone.recording.Playback
import dev.rosty.phone.recording.RecordingActions
import dev.rosty.phone.recording.RecordingRow
import dev.rosty.phone.recording.RecordingUi
import dev.rosty.phone.recording.confirmDeleteRecording
import dev.rosty.phone.remind.RemindStrings
import dev.rosty.phone.remind.RemindTime
import dev.rosty.phone.remind.menuAnchor
import dev.rosty.phone.remind.presentRemindMenu
import dev.rosty.phone.remind.remindMenuItems
import dev.rosty.phone.remind.showTimePicker
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/** Test tags of the Call details sheet. */
object CallDetailsTags {
    const val Sheet = "call-details-sheet"
    const val Title = "call-details-title"
    const val SavedAs = "call-details-saved-as"
    const val Emergency = "call-details-emergency"
    const val Note = "call-details-note"
    const val NoteSave = "call-details-note-save"
    const val NoteRevert = "call-details-note-revert"
    const val NoteDelete = "call-details-note-delete"
    const val Copy = "call-details-copy"
    const val Share = "call-details-share"
    const val Remind = "call-details-remind"
    const val Delete = "call-details-delete"
    const val Recordings = "call-details-recordings"
}

/**
 * The body of the Call details sheet (E5.4, U11), stateless. A title with the person under it, the core's info rows
 * (when, duration, channel, number), the note field (U8), Copy and Share capsules, Remind me (U44) and Delete this
 * call.
 *
 * The note is a multi-line [GlassTextField] with the platform caret, selection handles and paste menu. The
 * column pads
 * itself by the keyboard's overlap ([imeOverlapPadding], never `imePadding`: some vendor builds resize the window
 * too), so
 * the field stays above the keyboard and the sheet does not jump. A note that differs from the saved one
 * shows Save and
 * Cancel; a saved, unchanged one shows Delete note. [onEditStart] runs when the field takes focus (the sheet rises
 * to its
 * large detent so the keyboard has room).
 */
@Composable
fun ColumnScope.CallDetailsContent(
    ui: CallDetailsUi,
    who: String?,
    strings: DetailsStrings,
    note: TextFieldState,
    photo: PersonPhoto? = null,
    onAction: (CallDetailsAction) -> Unit,
    onEditStart: () -> Unit = {},
    modifier: Modifier = Modifier,
    recordings: ImmutableList<RecordingUi> = persistentListOf(),
    playback: State<Playback> = NotPlaying,
    recordingActions: RecordingActions? = null,
) {
    val colors = RostyTheme.colors
    var saved by remember { mutableStateOf("") }
    // The saved note arrives after the sheet is up; an edit in progress is never overwritten by it.
    LaunchedEffect(ui.note) {
        if (note.text.toString() == saved) note.setTextAndPlaceCursorAtEnd(ui.note)
        saved = ui.note
    }
    val typed = note.text.toString()
    val dirty = typed.trim() != ui.note
    CompositionLocalProvider(LocalIosBackdrop provides null) {
        Column(
            modifier
                .fillMaxWidth()
                .weight(1f)
                .imeOverlapPadding()
                .verticalScroll(rememberScrollState())
                .testTag(CallDetailsTags.Sheet),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter).padding(top = Spacing.s),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // A number that is nobody's but on WhatsApp gets its picture here too (X.1d).
                val waPicture = rememberWhatsAppPicture(ui.number)
                if (photo != null || waPicture) {
                    PersonPhotoAvatar(
                        name = who.orEmpty(),
                        size = DetailsMetrics.CallAvatar,
                        colorKey = ui.number.ifEmpty { ui.title },
                        photo = photo,
                        numbers = listOf(ui.number),
                        modifier = Modifier.padding(bottom = Spacing.m),
                    )
                }
                RostyText(
                    ui.title,
                    modifier = Modifier.testTag(CallDetailsTags.Title).semantics { heading() },
                    style = RostyTheme.type.title2,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ui.emergency) {
                    RostyText(
                        strings.emergency,
                        modifier = Modifier.padding(top = Spacing.textGap).testTag(CallDetailsTags.Emergency),
                        style = RostyTheme.type.subheadline,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (!who.isNullOrBlank()) {
                    RostyText(
                        who,
                        modifier = Modifier.padding(top = Spacing.textGap),
                        style = RostyTheme.type.subheadline,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ui.savedAs?.let { saved ->
                    RostyText(
                        strings.savedAs(saved),
                        modifier = Modifier.padding(top = Spacing.textGap).testTag(CallDetailsTags.SavedAs),
                        style = RostyTheme.type.footnote,
                        color = colors.labelSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.height(Spacing.l))
            InsetGroupedSection {
                infoRow(strings.whenLabel, ui.whenText)
                ui.duration?.let { infoRow(strings.durationLabel, it) }
                infoRow(strings.channelLabel, ui.channel)
                infoRow(strings.numberLabel, ui.number)
            }
            if (recordings.isNotEmpty() && recordingActions != null) {
                Box(Modifier.height(Spacing.sectionGap))
                InsetGroupedSection(
                    Modifier.testTag(CallDetailsTags.Recordings),
                    header = pluralStringResource(R.plurals.rec_section, recordings.size),
                ) {
                    for (one in recordings) row { RecordingRow(one, playback.value, recordingActions) }
                }
            }
            Box(Modifier.height(Spacing.sectionGap))
            Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter)) {
                RostyText(
                    strings.note,
                    modifier = Modifier.padding(start = Spacing.s, bottom = Spacing.s).semantics { heading() },
                    style = RostyTheme.type.footnote,
                    color = colors.labelSecondary,
                )
                GlassTextField(
                    state = note,
                    placeholder = strings.notePlaceholder,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .onFocusChanged { if (it.isFocused) onEditStart() }
                            .testTag(CallDetailsTags.Note),
                    maxLines = NOTE_MAX_LINES,
                    minLines = NOTE_MIN_LINES,
                )
                if (dirty) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = Spacing.m),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        CapsuleButton(
                            strings.noteRevert,
                            onClick = { note.setTextAndPlaceCursorAtEnd(ui.note) },
                            modifier = Modifier.weight(1f).testTag(CallDetailsTags.NoteRevert),
                            fillWidth = true,
                        )
                        CapsuleButton(
                            strings.noteSave,
                            onClick = { onAction(CallDetailsAction.SaveNote(typed)) },
                            modifier = Modifier.weight(1f).testTag(CallDetailsTags.NoteSave),
                            style = CapsuleStyle.Filled,
                            fillWidth = true,
                        )
                    }
                } else if (ui.note.isNotEmpty()) {
                    TextButton(
                        strings.noteDelete,
                        onClick = { onAction(CallDetailsAction.DeleteNote) },
                        modifier = Modifier.align(Alignment.Start).testTag(CallDetailsTags.NoteDelete),
                        tint = colors.destructive,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter).padding(top = Spacing.l),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                CapsuleButton(
                    strings.copy,
                    onClick = { onAction(CallDetailsAction.Copy) },
                    modifier = Modifier.weight(1f).testTag(CallDetailsTags.Copy),
                    icon = RostyIcons.Copy,
                    fillWidth = true,
                )
                CapsuleButton(
                    strings.share,
                    onClick = { onAction(CallDetailsAction.Share) },
                    modifier = Modifier.weight(1f).testTag(CallDetailsTags.Share),
                    icon = RostyIcons.Share,
                    fillWidth = true,
                )
            }
            Box(Modifier.height(Spacing.l))
            InsetGroupedSection {
                row {
                    ListRow(
                        title = strings.remind,
                        leading = {
                            RostyIcon(
                                RostyIcons.Clock,
                                null,
                                tint = colors.accent,
                                size = DetailsMetrics.RowGlyph,
                            )
                        },
                        titleColor = colors.accent,
                        onClick = { onAction(CallDetailsAction.AskRemind) },
                        modifier = Modifier.testTag(CallDetailsTags.Remind),
                    )
                }
                if (ui.deletable) {
                    row {
                        ListRow(
                            title = strings.deleteCall,
                            leading = {
                                RostyIcon(
                                    RostyIcons.Trash,
                                    null,
                                    tint = colors.destructive,
                                    size = DetailsMetrics.RowGlyph,
                                )
                            },
                            titleColor = colors.destructive,
                            onClick = { onAction(CallDetailsAction.DeleteCall) },
                            modifier = Modifier.testTag(CallDetailsTags.Delete),
                        )
                    }
                }
            }
            Box(Modifier.height(Spacing.xl))
        }
    }
}

private val NotPlaying: State<Playback> = mutableStateOf(Playback())
private const val NOTE_MIN_LINES = 3
private const val NOTE_MAX_LINES = 6

private fun GroupedSectionScope.infoRow(
    label: String,
    value: String,
) = row { ListRow(title = label, meta = value) }

/**
 * The stateful sheet: collects the model, owns the note's text state, runs the effects and rises to the large
 * detent when
 * the note field takes focus. [onClose] dismisses the sheet (a deleted call).
 */
@Composable
fun ColumnScope.CallDetailsSheet(
    model: CallDetailsViewModel,
    sheet: SheetState,
    host: DetailsHost,
    onClose: () -> Unit,
) {
    val ui by model.state.collectAsState()
    val strings = DetailsStrings.current()
    val note = rememberTextFieldState()
    DisposableEffect(model) { onDispose { model.close() } }
    CallDetailsEffects(model, host, strings, onClose)
    val recordings by model.recordings.collectAsState()
    val overlays = LocalOverlayOrNull.current
    val resources = LocalContext.current.resources
    val recordingActions =
        remember(model, host, overlays, resources) {
            object : RecordingActions {
                override fun play(name: String) = model.onAction(CallDetailsAction.PlayRecording(name))

                override fun share(name: String) = host.shareRecording(name)

                override fun delete(name: String) {
                    overlays?.confirmDeleteRecording(resources::getString) {
                        model.onAction(CallDetailsAction.DeleteRecording(name))
                    }
                }
            }
        }
    CallDetailsContent(
        ui = ui,
        who = model.target.who,
        strings = strings,
        note = note,
        photo = model.target.photo,
        onAction = model::onAction,
        onEditStart = { sheet.animateToDetent(sheet.detentOffsets.lastIndex) },
        recordings = recordings,
        playback = model.playback.collectAsState(),
        recordingActions = recordingActions,
    )
}

/** Where the remind menu opens, as a fraction of the window height (the Remind row of the sheet is near there). */
private const val REMIND_MENU_AT = 0.6f

/** Runs the model's one-shot results. */
@Composable
fun CallDetailsEffects(
    model: CallDetailsViewModel,
    host: DetailsHost,
    strings: DetailsStrings,
    onClose: () -> Unit,
) {
    val overlays = LocalOverlayOrNull.current ?: return
    val haptics = LocalRostyHaptics.current
    val context = LocalContext.current
    val clock = LocalRostyClock.current
    val windowSize = LocalWindowInfo.current.containerSize
    val remindStrings = remember(context) { RemindStrings(context.resources) }
    val currentHost by rememberUpdatedState(host)
    val close by rememberUpdatedState(onClose)
    LaunchedEffect(model, overlays, strings) {
        model.effect.collect { effect ->
            when (effect) {
                CallDetailsEffect.Reject -> {
                    haptics.reject()
                }

                is CallDetailsEffect.Say -> {
                    if (effect.notice == CallDetailsNotice.NoteSaved || effect.notice == CallDetailsNotice.Copied) {
                        haptics.confirm()
                    }
                    overlays.showToast(strings.say(effect.notice))
                }

                is CallDetailsEffect.Reminded -> {
                    haptics.confirm()
                    overlays.showToast(effect.text)
                }

                is CallDetailsEffect.ShareText -> {
                    currentHost.share(effect.text)
                }

                CallDetailsEffect.Close -> {
                    close()
                }

                is CallDetailsEffect.ChooseRemind -> {
                    overlays.presentRemindMenu(
                        menuAnchor(windowSize, REMIND_MENU_AT),
                        remindMenuItems(
                            effect.slots,
                            remindStrings.pickTime,
                            onSlot = { model.onAction(CallDetailsAction.Remind(it)) },
                            onPickTime = {
                                showTimePicker(context, clock.nowMillis()) { at ->
                                    model.onAction(CallDetailsAction.RemindAtTime(at))
                                }
                            },
                        ),
                    )
                }

                is CallDetailsEffect.RemindedAt -> {
                    overlays.showToast(remindStrings.setAt(RemindTime.clock(context, effect.atMs)))
                }

                is CallDetailsEffect.Undoable -> {
                    haptics.confirm()
                    overlays.showUndo(
                        message = strings.undoable(effect.kind),
                        onUndo = { model.onAction(CallDetailsAction.Undo(effect.undo)) },
                        actionLabel = strings.undo,
                    )
                }
            }
        }
    }
}
