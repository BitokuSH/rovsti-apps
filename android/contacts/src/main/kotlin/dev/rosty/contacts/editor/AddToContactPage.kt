package dev.rosty.contacts.editor

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.rosty.contacts.ContactsContainer
import dev.rosty.contacts.ContactsRoute
import dev.rosty.contacts.R
import dev.rosty.contacts.data.Book
import dev.rosty.contacts.people.PersonItem
import dev.rosty.contacts.people.presentContactChooser
import dev.rosty.design.overlay.ActionSheetAction
import dev.rosty.design.overlay.ActionSheetEntry
import dev.rosty.design.overlay.LocalOverlay
import dev.rosty.design.transition.TabNavigator
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.first

/**
 * The destination of another app's "insert or edit": a new contact, or one that exists? Either answer becomes the
 * editor in place of this page; leaving it goes back to the app that asked.
 */
@Composable
fun AddToContactPage(
    container: ContactsContainer,
    route: ContactsRoute.AddToContact,
    navigator: TabNavigator<ContactsRoute>,
) {
    val context = LocalContext.current
    val overlays = LocalOverlay.current
    val leave = rememberLeaveToCaller(navigator)
    LaunchedEffect(route) {
        val edit: (Long?) -> Unit = { id ->
            navigator.replaceTop(ContactsRoute.ContactEditor(id, route.seed, fromOutside = true))
        }
        val people =
            (container.book.book.first { it is Book.Ready } as Book.Ready)
                .contacts
                .map { PersonItem(it.id, it.displayName, it.numbers.firstOrNull()?.raw, it.photoUri) }
                .toImmutableList()
        if (people.isEmpty()) {
            edit(null)
            return@LaunchedEffect
        }
        val existing = context.getString(R.string.contacts_add_to_existing)
        overlays.present(
            ActionSheetEntry(
                actions =
                    persistentListOf(
                        ActionSheetAction(context.getString(R.string.contacts_create_contact)) { edit(null) },
                        ActionSheetAction(existing) {
                            var picked = false
                            overlays.presentContactChooser(existing, people, { if (!picked) leave() }) { id ->
                                picked = true
                                edit(id)
                            }
                        },
                    ),
                cancelLabel = context.getString(R.string.contacts_cancel),
                onCancel = leave,
            ),
        )
    }
}

/** Closes the page and gives the screen back to the app that sent the intent. */
@Composable
internal fun rememberLeaveToCaller(navigator: TabNavigator<ContactsRoute>): () -> Unit {
    val activity = LocalActivity.current
    return remember(navigator, activity) {
        {
            navigator.pop()
            activity?.moveTaskToBack(true)
            Unit
        }
    }
}
