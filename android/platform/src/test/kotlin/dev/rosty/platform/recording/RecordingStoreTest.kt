package dev.rosty.platform.recording

import dev.rosty.core.model.phone.CallSpan
import dev.rosty.core.model.phone.RecordingLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val rules = FakeRecordingRules()
    private var limits = RecordingLimits()
    private var now = System.currentTimeMillis()
    private val dir get() = File(folder.root, RecordingStore.DIR_NAME)

    private fun store() = RecordingStore(dir, rules, { limits }, { now }, Dispatchers.Unconfined)

    private suspend fun RecordingStore.add(
        callMs: Long,
        number: String = NUMBER,
    ): CallRecording? {
        val part = newPart("p$callMs").apply { writeText("sound") }
        return save(part, RecordingMeta(number, callMs, true, 4_000, CaptureSource.Mic.wire))
    }

    @Test fun aSavedRecordingIsReadBackByTheNextProcess() =
        runTest {
            store().add(1_000)
            val again = store().also { it.refresh() }
            val only = requireNotNull(again.recordings.value).single()
            assertEquals("call-1-in", only.name)
            assertEquals(RecordingMeta(NUMBER, 1_000, true, 4_000, "mic"), only.meta)
            assertEquals(5, only.sizeBytes)
            assertTrue(only.file.path.startsWith(dir.path))
        }

    @Test fun noFileNameHoldsTheNumber() =
        runTest {
            store().add(1_000)
            assertFalse(dir.list().orEmpty().any { NUMBER.takeLast(7) in it })
        }

    @Test fun newestCallsComeFirst() =
        runTest {
            val store = store()
            store.add(1_000)
            store.add(3_000)
            store.add(2_000)
            assertEquals(listOf(3_000L, 2_000L, 1_000L), store.recordings.value?.map { it.meta.callMs })
        }

    @Test fun aRecordingIsKeptWhenTheCoreDoesNotAnswer() =
        runTest {
            rules.answers = false
            val store = store()
            assertEquals("call-1000", store.add(1_000)?.name)
            assertEquals("call-1000-1", store.add(1_000)?.name)
        }

    @Test fun theLimitsDeleteWhatTheCoreSays() =
        runTest {
            val store = store()
            store.add(1_000)
            assertTrue("no limits, no question", rules.plans.isEmpty())
            limits = RecordingLimits(keepDays = 30)
            rules.delete = listOf("call-1-in")
            store.add(2_000)
            assertEquals("call-2-in", rules.plans.single().saved)
            assertEquals(listOf("call-2-in"), store.recordings.value?.map { it.name })
            assertEquals(2, dir.list()?.size)
        }

    @Test fun deleteTakesTheAudioAndItsMetadata() =
        runTest {
            val store = store()
            store.add(1_000)
            store.delete(listOf("call-1-in", "../outside"))
            assertEquals(emptyList<CallRecording>(), store.recordings.value)
            assertEquals(0, dir.list()?.size)
        }

    @Test fun anOldPartIsClearedAndAFreshOneStays() =
        runTest {
            val store = store()
            val part = store.newPart("x").apply { writeText("y") }
            store.refresh()
            assertTrue(part.exists())
            now += RecordingStore.STALE_PART_MS + 60_000
            store.refresh()
            assertFalse(part.exists())
        }

    @Test fun audioWithoutMetadataIsStillListed() =
        runTest {
            dir.mkdirs()
            File(dir, "call-1.m4a").writeText("sound")
            val store = store()
            assertNull(store.recordings.value)
            store.refresh()
            assertEquals(
                "call-1",
                store.recordings.value
                    ?.single()
                    ?.name,
            )
        }

    @Test fun recordingsAreGivenPerCall() =
        runTest {
            val store = store()
            val saved = store.add(1_000)
            assertNotNull(saved)
            val calls = listOf(CallSpan(NUMBER, 900, 1_100), CallSpan(NUMBER, 5_000, 5_000))
            assertEquals(listOf(listOf(saved), emptyList()), store.forCalls(calls))
            rules.answers = false
            assertEquals(listOf(emptyList<CallRecording>(), emptyList()), store.forCalls(calls))
        }

    private companion object {
        const val NUMBER = "+905550001122"
    }
}
