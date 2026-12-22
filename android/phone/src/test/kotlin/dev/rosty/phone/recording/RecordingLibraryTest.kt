package dev.rosty.phone.recording

import dev.rosty.core.model.phone.CallSpan
import dev.rosty.phone.settings.recording.ChosenPerson
import dev.rosty.phone.settings.recording.chosenPeople
import dev.rosty.phone.settings.until
import dev.rosty.platform.recording.CaptureSource
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The recordings behind the screens: who they are, one player, delete. */
class RecordingLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rig by lazy {
        LibraryRig(folder.root, scope).apply {
            put("a", AYSE, 1_000)
            put("b", OTHER, 2_000, CaptureSource.VoiceCall.wire)
            put("c", "", 3_000)
        }
    }

    @After fun stop() = scope.cancel()

    @Test fun theListIsReadByItselfNewestFirstWithNamesAndWithoutOneForAWithheldCaller() =
        runBlocking {
            val rows =
                rig.library.all
                    .until { it?.size == 3 }
                    .orEmpty()
            assertEquals(listOf("c", "b", "a"), rows.map { it.name })
            assertEquals(listOf(null, OTHER, "Ayse"), rows.map { it.who })
            assertEquals(listOf(false, true, false), rows.map { it.fromLine })
        }

    @Test fun aCallHasOnlyItsOwnRecordingsAndLosesADeletedOne() =
        runBlocking {
            val library = rig.library
            val own = library.ofCall(AYSE, 1_000)
            assertEquals("a", own.until { it.isNotEmpty() }.single().name)
            assertEquals(
                listOf(true, false),
                library.recorded(listOf(CallSpan(AYSE, 500, 1_500), CallSpan(AYSE, 9_000, 9_000))),
            )
            library.delete(listOf("a"))
            assertTrue(own.until { it.isEmpty() }.isEmpty())
            assertEquals("the copy an earlier share left goes too", listOf("a"), rig.forgotten.toList())
        }

    @Test fun aSecondTapPausesAndAThirdGoesOnFromThere() =
        runBlocking {
            val library = rig.library
            library.all.until { it != null }
            assertTrue(library.toggle("a"))
            assertTrue(library.playback.value.playing)
            rig.engine.now = rig.engine.now.copy(positionMs = 700)
            assertTrue(library.toggle("a"))
            assertEquals(Playback("a", false, 700), library.playback.value)
            assertTrue(library.toggle("a"))
            assertEquals(listOf("play a 0 a.m4a", "pause", "play a 700 a.m4a"), rig.engine.calls.toList())
        }

    @Test fun anotherRecordingStartsAtItsBeginning() =
        runBlocking {
            val library = rig.library
            library.all.until { it != null }
            library.toggle("a")
            rig.engine.now = rig.engine.now.copy(positionMs = 700)
            library.toggle("b")
            assertEquals("play b 0 b.m4a", rig.engine.calls.last())
            assertEquals("b", library.playback.value.name)
        }

    @Test fun thePositionFollowsThePlayerUntilItEnds() =
        runBlocking {
            val library = rig.library
            library.all.until { it != null }
            library.toggle("a")
            rig.engine.now = rig.engine.now.copy(positionMs = 1_250)
            library.playback.until { it.positionMs == 1_250L }
            rig.engine.now = Playback("a")
            assertFalse(library.playback.until { !it.playing }.playing)
        }

    @Test fun deletingThePlayingOneStopsItAndDeleteAllLeavesNothing() =
        runBlocking {
            val library = rig.library
            library.all.until { it != null }
            library.toggle("a")
            library.deleteAll()
            library.playback.until { it.name.isEmpty() }
            assertTrue("stop" in rig.engine.calls)
            assertEquals(0, folder.root.listFiles()?.size)
        }

    @Test fun whatIsGoneCannotBePlayedOrShared() =
        runBlocking {
            val library = rig.library
            library.all.until { it != null }
            assertFalse(library.toggle("nope"))
            assertNull(library.share("nope"))
            rig.engine.works = false
            assertFalse(library.toggle("a"))
        }

    @Test fun theNumbersOfOnePersonAreOneRow() =
        runBlocking {
            val people = chosenPeople(listOf("+902", "+901", "+903")) { if (it == "+902") "Zeki" else "Ayse" }
            assertEquals(
                listOf(
                    ChosenPerson("Ayse", persistentListOf("+901", "+903")),
                    ChosenPerson("Zeki", persistentListOf("+902")),
                ),
                people.toList(),
            )
        }

    private companion object {
        const val AYSE = "+905550000033"
        const val OTHER = "+905550000044"
    }
}
