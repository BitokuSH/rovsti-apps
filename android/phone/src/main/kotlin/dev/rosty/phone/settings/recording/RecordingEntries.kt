package dev.rosty.phone.settings.recording

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.design.overlay.ActionSheetAction
import dev.rosty.design.overlay.ActionSheetEntry
import dev.rosty.design.overlay.Detent
import dev.rosty.design.overlay.LocalOverlay
import dev.rosty.design.overlay.OverlayController
import dev.rosty.design.overlay.SheetEntry
import dev.rosty.design.overlay.confirmDestructive
import dev.rosty.design.overlay.showToast
import dev.rosty.phone.PhoneContainer
import dev.rosty.phone.R
import dev.rosty.phone.favorites.FavoritesAction
import dev.rosty.phone.favorites.presentFavoritePicker
import dev.rosty.phone.findComponentActivity
import dev.rosty.phone.recording.RecordingActions
import dev.rosty.phone.recording.confirmDeleteRecording
import dev.rosty.phone.settings.speeddial.SpeedDialViewModel
import dev.rosty.platform.recording.AutoRecord
import dev.rosty.platform.system.permissions.PermissionGroup
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

/** The Call Recording route: the page over the settings store, with the notice, the choosers and the contact picker. */
@Composable
fun RecordingSettingsEntry(
    container: PhoneContainer,
    /** The contacts to pick from: the Speed dial page's list. */
    people: SpeedDialViewModel,
    openRecordings: () -> Unit,
    onBack: () -> Unit,
    onBackLongClick: () -> Unit,
) {
    val store = container.recordingSettings
    val settings by store.settings.collectAsState()
    val rows by container.recordings.all.collectAsState(null)
    val chosen by produceState<ImmutableList<ChosenPerson>>(persistentListOf(), settings.chosen) {
        value = chosenPeople(settings.chosen, container::whoIs)
    }
    val pickables =
        rememberUpdatedState(
            people.state
                .collectAsState()
                .value.pickables,
        )
    val overlays = LocalOverlay.current
    val context = LocalContext.current
    val resources = context.resources
    val activity = context.findComponentActivity()
    val openList by rememberUpdatedState(openRecordings)
    val microphone =
        rememberLauncherForActivityResult(container.permissions.contract(PermissionGroup.MICROPHONE)) { granted ->
            container.permissions.refresh(activity)
            if (!granted.values.all { it }) overlays.showToast(resources.getString(R.string.rec_say_microphone))
        }
    val actions =
        remember(store, overlays, resources, microphone) {
            object : RecordingSettingsActions {
                override fun switch(on: Boolean) {
                    if (!on || store.settings.value.noticeAccepted) {
                        store.setEnabled(on)
                        if (on) microphone.launch(Unit)
                    } else {
                        overlays.presentRecordingNotice(resources.getString(R.string.rec_notice_title)) {
                            container.acceptRecordingNotice()
                            microphone.launch(Unit)
                        }
                    }
                }

                override fun auto(value: AutoRecord) = store.setAuto(value)

                override fun addPerson() =
                    presentFavoritePicker(
                        overlays,
                        resources.getString(R.string.rec_settings_add),
                        pickables.value,
                    ) { action ->
                        val id = (action as? FavoritesAction.Add)?.id ?: return@presentFavoritePicker
                        store.setChosen(store.settings.value.chosen + container.numbersOf(id))
                    }

                override fun removePerson(person: ChosenPerson) =
                    store.setChosen(store.settings.value.chosen - person.numbers.toSet())

                override fun chooseDays() =
                    choose(R.string.rec_settings_days, DayChoices, ::daysText) { limits, days -> limits.withDays(days) }

                override fun chooseSize() =
                    choose(R.string.rec_settings_size, SizeChoices, ::sizeText) { limits, b -> limits.withBytes(b) }

                override fun openRecordings() = openList()

                override fun readNotice() =
                    overlays.presentRecordingNotice(resources.getString(R.string.rec_notice_title), onAccept = null)

                /** A chooser of limits. A tighter one deletes what no longer fits, at once. */
                private fun <T> choose(
                    title: Int,
                    choices: List<T>,
                    label: (T) -> Int,
                    change: (RecordingLimits, T) -> RecordingLimits,
                ) {
                    overlays.present(
                        ActionSheetEntry(
                            title = resources.getString(title),
                            message = resources.getString(R.string.rec_limit_message),
                            actions =
                                choices
                                    .map { choice ->
                                        ActionSheetAction(resources.getString(label(choice))) {
                                            store.setLimits(change(store.settings.value.limits, choice))
                                            container.scope.launch { container.recordingStore.refresh() }
                                        }
                                    }.toImmutableList(),
                            cancelLabel = resources.getString(R.string.set_cancel),
                        ),
                    )
                }
            }
        }
    RecordingSettingsScreen(
        ui = RecordingSettingsUi(settings, chosen, rows?.let { storedLabel(it) }),
        actions = actions,
        onBack = onBack,
        onBackLongClick = onBackLongClick,
    )
}

/** Numbers with the same name become one row, in the order the names sort. */
internal suspend fun chosenPeople(
    numbers: List<String>,
    whoIs: suspend (String) -> String,
): ImmutableList<ChosenPerson> =
    numbers
        .groupBy { whoIs(it) }
        .map { (title, of) -> ChosenPerson(title, of.toImmutableList()) }
        .sortedBy { it.title.lowercase() }
        .toImmutableList()

/** The notice as a sheet; [onAccept] runs once it was accepted, null shows it for reading. */
fun OverlayController.presentRecordingNotice(
    title: String,
    onAccept: (() -> Unit)?,
) {
    present(
        SheetEntry(title = title, detents = persistentListOf(Detent.Large)) { sheet ->
            RecordingNotice(
                onAccept =
                    onAccept?.let { accept ->
                        {
                            accept()
                            sheet.dismiss()
                        }
                    },
                onClose = { sheet.dismiss() },
            )
        },
    )
}

/** The Recordings route. Leaving it stops the player. */
@Composable
fun RecordingsEntry(
    container: PhoneContainer,
    share: (String) -> Unit,
    onBack: () -> Unit,
    onBackLongClick: () -> Unit,
) {
    val library = container.recordings
    val rows by library.all.collectAsState(null)
    val playback = library.playback.collectAsState()
    val overlays = LocalOverlay.current
    val resources = LocalContext.current.resources
    val scope = rememberCoroutineScope()
    val shareNow by rememberUpdatedState(share)
    val failed = stringResource(R.string.rec_say_play_failed)
    LaunchedEffect(library) { container.recordingStore.refresh() }
    DisposableEffect(library) { onDispose { library.stop() } }
    val actions =
        remember(library, overlays, resources, failed) {
            object : RecordingActions {
                override fun play(name: String) {
                    scope.launch { if (!library.toggle(name)) overlays.showToast(failed) }
                }

                override fun share(name: String) = shareNow(name)

                override fun delete(name: String) =
                    overlays.confirmDeleteRecording(resources::getString) {
                        container.scope.launch { library.delete(listOf(name)) }
                    }
            }
        }
    RecordingsScreen(
        rows = rows,
        playback = playback,
        actions = actions,
        onDeleteAll = {
            overlays.confirmDestructive(
                destructiveLabel = resources.getString(R.string.rec_delete_all),
                onConfirm = { container.scope.launch { library.deleteAll() } },
                title = resources.getString(R.string.rec_delete_all_title),
                message = resources.getString(R.string.rec_delete_message),
                cancelLabel = resources.getString(R.string.set_cancel),
            )
        },
        onBack = onBack,
        onBackLongClick = onBackLongClick,
    )
}
