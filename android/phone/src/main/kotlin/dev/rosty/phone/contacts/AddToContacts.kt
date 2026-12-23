package dev.rosty.phone.contacts

import android.content.Context
import dev.rosty.design.overlay.ActionSheetAction
import dev.rosty.design.overlay.ActionSheetEntry
import dev.rosty.design.overlay.Detent
import dev.rosty.design.overlay.OverlayController
import dev.rosty.design.overlay.SheetEntry
import dev.rosty.phone.R
import dev.rosty.phone.SystemStarter
import dev.rosty.phone.favorites.FavPerson
import dev.rosty.phone.favorites.FavoritePickerContent
import dev.rosty.phone.favorites.FavoritesUi
import dev.rosty.phone.keypad.addToContactIntent
import dev.rosty.phone.keypad.insertOrEditIntent
import dev.rosty.phone.keypad.newContactIntent
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.StateFlow

/**
 * "Add to Contacts" from the keypad, a call or a person sheet. The editor is always the contacts app the person chose
 * on their phone; which contact a number joins is asked HERE, because contacts apps differ in what they make of "insert
 * or edit" (Google's opened an empty new contact).
 */
class AddToContacts(
    private val context: Context,
    private val starter: SystemStarter,
    private val overlays: OverlayController,
    private val people: StateFlow<FavoritesUi>,
) {
    /** A new contact, or one that exists? */
    fun ask(number: String) {
        overlays.present(
            ActionSheetEntry(
                actions =
                    persistentListOf(
                        ActionSheetAction(context.getString(R.string.keypad_create_contact)) { create(number) },
                        ActionSheetAction(context.getString(R.string.keypad_add_existing)) { addToExisting(number) },
                    ),
                cancelLabel = context.getString(R.string.keypad_cancel),
            ),
        )
    }

    fun create(number: String) {
        starter.start(newContactIntent(number))
    }

    fun addToExisting(number: String) {
        val rows = everyone(people.value)
        if (rows.isEmpty()) {
            starter.start(insertOrEditIntent(number))
            return
        }
        val title = context.getString(R.string.keypad_add_existing)
        overlays.present(
            SheetEntry(title = title, detents = persistentListOf(Detent.Large)) { sheet ->
                FavoritePickerContent(title, rows, sheet) { id -> starter.start(addToContactIntent(id, number)) }
            },
        )
    }

    companion object {
        /** Pure: every contact by name, favorites included. */
        internal fun everyone(ui: FavoritesUi): ImmutableList<FavPerson> =
            (ui.favorites + ui.pickables)
                .filter { it.contactId != null }
                .distinctBy { it.contactId }
                .sortedBy { it.name.lowercase() }
                .toImmutableList()
    }
}
