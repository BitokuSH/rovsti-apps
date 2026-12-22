package dev.rosty.platform.recording

import dev.rosty.core.log.RostyLog
import dev.rosty.core.model.phone.WireCall
import dev.rosty.core.model.phone.WireCallState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * The recording of one call as the In-Call screen shows it. The elapsed time is [doneMs], plus the time since
 * [runningSinceMs] (elapsed realtime) while that is set, so nothing has to change every second.
 */
data class RecordingState(
    val phase: CapturePhase,
    val doneMs: Long = 0,
    val runningSinceMs: Long? = null,
)

/** What the user is told once, in writing. */
enum class RecordingEvent {
    Saved,

    /** The call ended and no sound ever reached the recorder. */
    NothingRecorded,

    /** The file could not be written. */
    Failed,

    /** Android gives only silence so far; it keeps trying. Said once per recording. */
    NoSound,

    MicrophoneMissing,
    NoSpace,
}

/** Keeps the process allowed to use the microphone. Both calls may be repeated and never throw. */
interface RecordingForeground {
    /** Asks for the foreground state unless it is held; asked again before each round, because Android may refuse it. */
    fun hold()

    fun release()
}

/** The Android pieces of a capture, replaced in tests. */
class CaptureParts(
    val inputs: PcmInputs,
    val sinks: PcmSinks,
    /** Where the blocking capture loops run. */
    val dispatcher: CoroutineDispatcher,
)

/**
 * Records cellular calls. It follows the registry's calls ([calls]; WhatsApp calls are never among them): a recording
 * runs while its call is active, pauses while it is on hold, and ends with it. In a conference one of the merged calls
 * goes on recording and the others pause, so the sound is kept once. Emergency calls are never recorded.
 *
 * Nothing starts unless the user turned recording on. A recording started here is written by [CallCapture] into a part
 * file and becomes a recording of [store] at the end.
 */
class CallRecorder(
    private val calls: StateFlow<List<WireCall>>,
    private val settings: StateFlow<RecordingSettings>,
    private val store: RecordingStore,
    private val parts: CaptureParts,
    private val foreground: RecordingForeground,
    private val hasMicrophone: () -> Boolean,
    private val isEmergency: (number: String) -> Boolean,
    /** Whether two numbers are the same person's line. */
    private val sameNumber: (String, String) -> Boolean,
    private val scope: CoroutineScope,
    private val elapsed: () -> Long,
) {
    private class Session(
        val capture: CallCapture,
    ) {
        var saidNoSound = false
    }

    private val lock = Any()
    private val sessions = LinkedHashMap<Int, Session>()

    /** Calls auto-record has already decided about: a stop by the user is final. */
    private val decided = HashSet<Int>()
    private var watching = false

    private val states = MutableStateFlow<Map<Int, RecordingState>>(emptyMap())

    /** The running recordings by call id. */
    val state: StateFlow<Map<Int, RecordingState>> = states.asStateFlow()

    private val canBe = MutableStateFlow<Set<Int>>(emptySet())

    /** The calls the user may record right now, by id: none while the switch is off. */
    val recordable: StateFlow<Set<Int>> = canBe.asStateFlow()

    private val said =
        MutableSharedFlow<RecordingEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<RecordingEvent> = said.asSharedFlow()

    /** Follows the calls from now on; safe to call twice. */
    fun watch() {
        synchronized(lock) {
            if (watching) return
            watching = true
        }
        scope.launch {
            combine(calls, settings) { now, wanted -> now to wanted }.collect { (now, w) ->
                follow(now, w)
            }
        }
    }

    /** The call whose recording the call [id] shows: itself, or the merged call that is recording. */
    fun shownBy(
        id: Int,
        running: Map<Int, RecordingState> = states.value,
    ): RecordingState? = running[id] ?: membersOf(id).firstNotNullOfOrNull(running::get)

    /** Whether the user may record the call [id]: a cellular call that is connected and no emergency call. */
    private fun canRecord(id: Int): Boolean =
        settings.value.enabled &&
            target(id)?.let { it.state.connected && !isEmergency(it.numberRaw) } == true

    /** The Record button. Returns at once: the checks of a start read the disk and ask the system. */
    fun toggle(id: Int) {
        val running =
            synchronized(lock) {
                (listOf(id) + membersOf(id)).filter { it in sessions }.onEach { sessions.getValue(it).capture.stop() }
            }
        if (running.isEmpty()) scope.launch { start(id) }
    }

    private fun start(id: Int) {
        val call = target(id) ?: return
        if (!canRecord(id)) return
        if (!hasMicrophone()) {
            say(RecordingEvent.MicrophoneMissing)
            return
        }
        if (store.freeBytes() < MIN_FREE_BYTES) {
            say(RecordingEvent.NoSpace)
            return
        }
        val part = store.newPart("call-${call.id}-${elapsed()}")
        val capture =
            CallCapture(
                file = part,
                inputs = parts.inputs,
                sinks = parts.sinks,
                hasSpace = { store.freeBytes() >= STOP_FREE_BYTES },
                onPhase = { phase, ms -> report(call.id, phase, ms) },
                beforeRound = foreground::hold,
            )
        synchronized(lock) {
            if (call.id in sessions) return
            decided += call.id
            sessions[call.id] = Session(capture)
        }
        report(call.id, CapturePhase.Starting, 0)
        pauseOthers(calls.value)
        scope.launch(parts.dispatcher) { record(call, part, capture) }
    }

    private suspend fun record(
        call: WireCall,
        part: File,
        capture: CallCapture,
    ) {
        val result = capture.run()
        synchronized(lock) {
            sessions.remove(call.id)
            states.update { it - call.id }
            if (sessions.isEmpty()) foreground.release()
        }
        pauseOthers(calls.value)
        val source = result.source
        if (source == null) {
            say(RecordingEvent.NothingRecorded)
            RostyLog.event(TAG, "ended", "source" to null, "ms" to 0)
            return
        }
        val meta =
            RecordingMeta(
                number = call.numberRaw,
                callMs = call.startedMs,
                incoming = call.isIncoming,
                durationMs = result.durationMs,
                source = source.wire,
            )
        val saved = if (result.playable) store.save(part, meta) else null
        RostyLog.event(TAG, "ended", "source" to source.wire, "ms" to result.durationMs, "saved" to (saved != null))
        say(if (saved != null) RecordingEvent.Saved else RecordingEvent.Failed)
    }

    private fun follow(
        now: List<WireCall>,
        wanted: RecordingSettings,
    ) {
        val live = now.filter { it.state.connected }.associateBy { it.id }
        synchronized(lock) {
            decided.retainAll(now.mapTo(HashSet()) { it.id })
            for ((id, session) in sessions) if (id !in live || !wanted.enabled) session.capture.stop()
        }
        canBe.value = live.keys.filterTo(HashSet()) { wanted.enabled && canRecord(it) }
        pauseOthers(now)
        for (call in live.values) {
            if (call.state != WireCallState.Active || call.children.isNotEmpty()) continue
            val first = synchronized(lock) { decided.add(call.id) }
            if (first && wanted.recordsByItself(call)) start(call.id)
        }
    }

    private fun RecordingSettings.recordsByItself(call: WireCall): Boolean =
        enabled &&
            when (auto) {
                AutoRecord.Off -> false
                AutoRecord.All -> true
                AutoRecord.Chosen -> chosen.any { sameNumber(it, call.numberRaw) }
            }

    /** One recording at a time has the microphone: the first whose call is active; the others wait. */
    private fun pauseOthers(now: List<WireCall>) {
        val byId = now.associateBy { it.id }
        synchronized(lock) {
            val talking =
                sessions.keys.firstOrNull { id ->
                    val call = byId[id]
                    val parent = call?.parentId?.let(byId::get)
                    call?.state == WireCallState.Active && (parent == null || parent.state == WireCallState.Active)
                }
            for ((id, session) in sessions) session.capture.setPaused(id != talking)
        }
    }

    private fun report(
        id: Int,
        phase: CapturePhase,
        writtenMs: Long,
    ) {
        val running = elapsed().takeIf { phase == CapturePhase.Recording }
        synchronized(lock) {
            val session = sessions[id] ?: return
            states.update { it + (id to RecordingState(phase, writtenMs, running)) }
            if (phase == CapturePhase.NoAudio && !session.saidNoSound) {
                session.saidNoSound = true
                say(RecordingEvent.NoSound)
            }
        }
    }

    /** The call to record for [id]: a conference has no number of its own, so its first call stands for it. */
    private fun target(id: Int): WireCall? {
        val now = calls.value
        val call = now.firstOrNull { it.id == id } ?: return null
        return call.children.firstNotNullOfOrNull { child -> now.firstOrNull { it.id == child } } ?: call
    }

    private fun membersOf(id: Int): List<Int> =
        calls.value
            .firstOrNull { it.id == id }
            ?.children
            .orEmpty()

    private fun say(event: RecordingEvent) {
        said.tryEmit(event)
    }

    companion object {
        /** Less than this free and a recording does not start. */
        const val MIN_FREE_BYTES = 100L * 1024 * 1024

        /** Less than this free and a running recording ends, with what it has. */
        const val STOP_FREE_BYTES = 50L * 1024 * 1024
        private const val TAG = "call-recording"

        private val WireCallState.connected: Boolean
            get() = this == WireCallState.Active || this == WireCallState.Holding
    }
}
