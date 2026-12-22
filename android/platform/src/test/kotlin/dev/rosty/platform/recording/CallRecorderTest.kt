package dev.rosty.platform.recording

import dev.rosty.core.model.phone.WireCall
import dev.rosty.core.model.phone.WireCallState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Which calls are recorded, when, and what becomes of the recording. The capture runs on real threads. */
class CallRecorderTest {
    @get:Rule val folder = TemporaryFolder()

    @get:Rule val timeout: Timeout = Timeout.seconds(20)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val calls = MutableStateFlow<List<WireCall>>(emptyList())
    private val settings = MutableStateFlow(RecordingSettings(enabled = true, noticeAcceptedMs = 1))
    private val inputs = FakeInputs(mapOf(CaptureSource.Mic to FakeSource(then = 500)))
    private val foreground = FakeForeground()
    private val events = CopyOnWriteArrayList<RecordingEvent>()
    private var microphone = true
    private var made: CallRecorder? = null
    private val store by lazy {
        RecordingStore(
            File(folder.root, "r"),
            FakeRecordingRules(),
            { settings.value.limits },
            System::currentTimeMillis,
            Dispatchers.IO,
        )
    }

    private fun recorder(): CallRecorder =
        CallRecorder(
            calls = calls,
            settings = settings,
            store = store,
            parts = CaptureParts(inputs, FakeSinks(), Dispatchers.IO),
            foreground = foreground,
            hasMicrophone = { microphone },
            isEmergency = { it == "112" },
            sameNumber = { a, b -> a.takeLast(10) == b.takeLast(10) },
            scope = scope,
            elapsed = { 7 },
        ).also { recorder ->
            made = recorder
            scope.launch(start = CoroutineStart.UNDISPATCHED) { recorder.events.collect { events += it } }
            recorder.watch()
        }

    /** Waits for the captures: they still write into [folder], which is deleted next. */
    @After fun tearDown() {
        calls.value = emptyList()
        made?.let { recorder -> until { recorder.state.value.isEmpty() } }
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
    }

    private fun call(
        id: Int = 1,
        state: WireCallState = WireCallState.Active,
        number: String = NUMBER,
        parent: Int? = null,
        children: List<Int> = emptyList(),
    ) = WireCall(
        id = id,
        state = state,
        numberRaw = number,
        startedMs = 1_000L * id,
        parentId = parent,
        children = children,
        isIncoming = true,
    )

    private fun until(what: () -> Boolean) {
        while (!what()) Thread.sleep(2)
    }

    /** Long enough for the recorder to have done something wrong. */
    private fun settle() = Thread.sleep(80)

    private fun CallRecorder.phase(id: Int = 1) = shownBy(id)?.phase

    @Test fun theButtonRecordsUntilTheCallEnds() {
        val recorder = recorder()
        calls.value = listOf(call())
        settle()
        assertEquals("off by itself", null, recorder.phase())
        assertEquals(setOf(1), recorder.recordable.value)
        recorder.toggle(1)
        until { recorder.phase() == CapturePhase.Recording }
        assertEquals(7L, recorder.shownBy(1)?.runningSinceMs)
        assertTrue(foreground.held)
        calls.value = emptyList()
        until { RecordingEvent.Saved in events }
        assertFalse(foreground.held)
        assertEquals(emptyMap<Int, RecordingState>(), recorder.state.value)
        val saved = requireNotNull(store.recordings.value).single()
        assertEquals(NUMBER, saved.meta.number)
        assertEquals(1_000L, saved.meta.callMs)
        assertEquals("mic", saved.meta.source)
        assertEquals(0, inputs.open)
    }

    @Test fun nothingRecordsWhileTheSwitchIsOff() {
        settings.value = RecordingSettings(auto = AutoRecord.All)
        val recorder = recorder()
        calls.value = listOf(call())
        recorder.toggle(1)
        settle()
        assertEquals(emptySet<Int>(), recorder.recordable.value)
        assertEquals(null, recorder.phase())
        assertTrue(inputs.opened.isEmpty())
    }

    @Test fun autoRecordStartsWhenTheCallConnectsAndAStopIsFinal() {
        settings.value = settings.value.copy(auto = AutoRecord.All)
        val recorder = recorder()
        calls.value = listOf(call(state = WireCallState.Ringing))
        settle()
        assertEquals(null, recorder.phase())
        calls.value = listOf(call())
        until { recorder.phase() == CapturePhase.Recording }
        recorder.toggle(1)
        until { recorder.phase() == null }
        calls.value = listOf(call(state = WireCallState.Holding))
        calls.value = listOf(call())
        settle()
        assertEquals(null, recorder.phase())
    }

    @Test fun autoRecordOfChosenNumbersLeavesTheOthers() {
        settings.value =
            settings.value.copy(auto = AutoRecord.Chosen, chosen = listOf("0555 000 11 22".filter { it != ' ' }))
        val recorder = recorder()
        calls.value = listOf(call(1, number = "+902120000000"))
        settle()
        assertEquals(null, recorder.phase(1))
        calls.value = listOf(call(2))
        until { recorder.phase(2) == CapturePhase.Recording }
    }

    @Test fun anEmergencyCallIsNeverRecorded() {
        settings.value = settings.value.copy(auto = AutoRecord.All)
        val recorder = recorder()
        calls.value = listOf(call(number = "112"))
        recorder.toggle(1)
        settle()
        assertEquals(emptySet<Int>(), recorder.recordable.value)
        assertTrue(inputs.opened.isEmpty())
    }

    @Test fun holdPausesAndResumeGoesOnInTheSameRecording() {
        val recorder = recorder()
        calls.value = listOf(call())
        recorder.toggle(1)
        until { recorder.phase() == CapturePhase.Recording }
        calls.value = listOf(call(state = WireCallState.Holding))
        until { recorder.phase() == CapturePhase.Paused && inputs.open == 0 }
        assertEquals(null, recorder.shownBy(1)?.runningSinceMs)
        calls.value = listOf(call())
        until { recorder.phase() == CapturePhase.Recording }
        calls.value = emptyList()
        until { RecordingEvent.Saved in events }
        assertEquals(1, store.recordings.value?.size)
    }

    @Test fun aMergedCallGoesOnAndTheConferenceShowsIt() {
        val recorder = recorder()
        calls.value = listOf(call())
        recorder.toggle(1)
        until { recorder.phase() == CapturePhase.Recording }
        calls.value =
            listOf(
                call(1, parent = 3),
                call(2, parent = 3),
                call(3, number = "", children = listOf(1, 2)),
            )
        settle()
        assertEquals(CapturePhase.Recording, recorder.phase(3))
        recorder.toggle(3)
        until { recorder.phase(3) == null }
        recorder.toggle(3)
        until { recorder.phase(3) == CapturePhase.Recording }
        assertNotNull(recorder.state.value[1])
    }

    @Test fun onlyOneOfTwoCallsHasTheMicrophone() {
        settings.value = settings.value.copy(auto = AutoRecord.All)
        val recorder = recorder()
        calls.value = listOf(call(1))
        until { recorder.phase(1) == CapturePhase.Recording }
        calls.value = listOf(call(1, WireCallState.Holding), call(2))
        until { recorder.phase(1) == CapturePhase.Paused && recorder.phase(2) == CapturePhase.Recording }
        until { inputs.open == 1 }
    }

    @Test fun aSilentCallSavesNothingAndSaysSo() {
        inputs.sources = emptyMap()
        val recorder = recorder()
        calls.value = listOf(call())
        recorder.toggle(1)
        until { recorder.phase() == CapturePhase.NoAudio }
        calls.value = emptyList()
        until { RecordingEvent.NothingRecorded in events }
        assertEquals(listOf(RecordingEvent.NoSound, RecordingEvent.NothingRecorded), events.toList())
        assertTrue(store.recordings.value.isNullOrEmpty())
    }

    @Test fun withoutTheMicrophoneItSaysSo() {
        microphone = false
        val recorder = recorder()
        calls.value = listOf(call())
        recorder.toggle(1)
        until { RecordingEvent.MicrophoneMissing in events }
        assertEquals(null, recorder.phase())
    }

    @Test fun turningTheSwitchOffEndsTheRecording() {
        val recorder = recorder()
        calls.value = listOf(call())
        recorder.toggle(1)
        until { recorder.phase() == CapturePhase.Recording }
        settings.value = settings.value.copy(enabled = false)
        until { RecordingEvent.Saved in events }
        assertEquals(null, recorder.phase())
    }

    private companion object {
        const val NUMBER = "+905550001122"
    }
}
