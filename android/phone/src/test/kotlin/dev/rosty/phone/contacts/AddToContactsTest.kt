package dev.rosty.phone.contacts

import android.content.Intent
import android.provider.ContactsContract
import dev.rosty.phone.favorites.FavPerson
import dev.rosty.phone.favorites.FavoritesUi
import dev.rosty.phone.keypad.addToContactIntent
import dev.rosty.phone.keypad.newContactIntent
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AddToContactsTest {
    @Test fun aNewContactIsInsertedOnTheDirectoryTypeEveryContactsAppAnswers() {
        val intent = newContactIntent("0555 111 22 33")
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals("vnd.android.cursor.dir/raw_contact", intent.type)
        assertEquals("0555 111 22 33", intent.getStringExtra(ContactsContract.Intents.Insert.PHONE))
        assertNull("the person's own choice of contacts app decides", intent.`package`)
        assertFalse(newContactIntent("").hasExtra(ContactsContract.Intents.Insert.PHONE))
    }

    @Test fun anExistingContactIsEditedNeverInserted() {
        val intent = addToContactIntent(7, "0555 111 22 33")
        assertEquals(Intent.ACTION_EDIT, intent.action)
        assertEquals("content://com.android.contacts/contacts/7", intent.dataString)
        assertEquals("vnd.android.cursor.item/contact", intent.type)
        assertEquals("0555 111 22 33", intent.getStringExtra(ContactsContract.Intents.Insert.PHONE))
    }

    @Test fun theListHoldsEveryContactOnceByName() {
        fun person(
            name: String,
            id: Long?,
        ) = FavPerson(key = "$name$id", name = name, contactId = id, label = null, number = "1")
        val ui =
            FavoritesUi(
                favorites = persistentListOf(person("Mert", 2)),
                pickables = persistentListOf(person("ada", 1), person("Mert", 2), person("Stranger", null)),
            )
        assertEquals(listOf("ada", "Mert"), AddToContacts.everyone(ui).map { it.name })
    }
}
