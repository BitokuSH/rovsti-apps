package dev.rosty.platform.recording

import dev.rosty.core.getOrNull
import dev.rosty.core.log.RostyLog
import dev.rosty.core.model.phone.CallSpan
import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.core.model.phone.RecordingNameRequest
import dev.rosty.core.model.phone.RecordingPlanRequest
import dev.rosty.core.model.phone.RecordingRef
import dev.rosty.core.model.phone.RecordingsForCallsRequest
import dev.rosty.core.ops.PhoneOps
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.TimeZone

/** What is kept next to a recording's audio, in `<name>.json`. [source] is the [CaptureSource] that gave the sound. */
@Serializable
data class RecordingMeta(
    val number: String = "",
    @SerialName("call_ms") val callMs: Long,
    val incoming: Boolean = false,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val source: String = "",
)

/** The core's rules (`call_recording.*`); null when it does not answer. */
interface RecordingRules {
    suspend fun name(request: RecordingNameRequest): String?

    /** The names the limits delete. */
    suspend fun plan(request: RecordingPlanRequest): List<String>?

    /** One list of names per call. */
    suspend fun forCalls(request: RecordingsForCallsRequest): List<List<String>>?

    companion object {
        /** [RecordingRules] over [ops], which waits for `Rust.init`. */
        fun of(ops: suspend () -> PhoneOps): RecordingRules =
            object : RecordingRules {
                override suspend fun name(request: RecordingNameRequest) =
                    ops().recordingName(request).getOrNull()?.name

                override suspend fun plan(request: RecordingPlanRequest) =
                    ops().recordingPlan(request).getOrNull()?.delete

                override suspend fun forCalls(request: RecordingsForCallsRequest) =
                    ops().recordingsForCalls(request).getOrNull()?.names
            }
    }
}

/** One finished recording on the phone. */
data class CallRecording(
    val name: String,
    val meta: RecordingMeta,
    val sizeBytes: Long,
    val file: File,
) {
    internal val ref: RecordingRef get() = RecordingRef(name, meta.number, meta.callMs, sizeBytes)
}

/**
 * The recorded calls: `<name>.m4a` with `<name>.json` in [dir], which is app-private and left out of Android's backup
 * (`noBackupFilesDir`). Nothing here writes anywhere else; sharing one is the user's action in the UI.
 *
 * Names, limits and "which call is this" are the core's ([rules]).
 */
class RecordingStore(
    private val dir: File,
    private val rules: RecordingRules,
    private val limits: () -> RecordingLimits,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher,
) {
    private val lock = Mutex()
    private val list = MutableStateFlow<List<CallRecording>?>(null)

    /** The recordings, newest call first; null until [refresh] has read them. */
    val recordings: StateFlow<List<CallRecording>?> = list.asStateFlow()

    /** Free bytes where recordings go. */
    fun freeBytes(): Long = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0

    /** A new file to record into; [save] turns it into a recording. */
    internal fun newPart(id: String): File {
        dir.mkdirs()
        return File(dir, "$id$PART")
    }

    /** Reads the folder and applies the limits (days pass without a new recording). */
    suspend fun refresh() =
        lock.withLock {
            withContext(io) { list.value = read() }
            applyLimits(saved = null)
        }

    /** Makes [part] a recording. Null when it could not be kept; the part is gone either way. */
    internal suspend fun save(
        part: File,
        meta: RecordingMeta,
    ): CallRecording? =
        lock.withLock {
            val taken = withContext(io) { read() }.map { it.name }
            val name = nameFor(meta, taken)
            val saved =
                withContext(io) {
                    try {
                        val sidecar = File(dir, "$name$META")
                        sidecar.writeText(json.encodeToString(RecordingMeta.serializer(), meta))
                        val audio = File(dir, "$name$AUDIO")
                        if (part.renameTo(audio)) {
                            CallRecording(name, meta, audio.length(), audio)
                        } else {
                            sidecar.delete()
                            part.delete()
                            null
                        }
                    } catch (e: IOException) {
                        RostyLog.w(TAG, "a recording could not be saved", e)
                        part.delete()
                        null
                    }
                }
            withContext(io) { list.value = read() }
            if (saved != null) applyLimits(saved = name)
            saved
        }

    suspend fun delete(names: Collection<String>) =
        lock.withLock {
            withContext(io) {
                remove(names)
                list.value = read()
            }
        }

    /** The recordings of each of [calls], oldest first; empty lists when the core cannot say. */
    suspend fun forCalls(calls: List<CallSpan>): List<List<CallRecording>> {
        val all = list.value.orEmpty()
        if (all.isEmpty() || calls.isEmpty()) return calls.map { emptyList() }
        val names = rules.forCalls(RecordingsForCallsRequest(all.map { it.ref }, calls))
        val byName = all.associateBy { it.name }
        return List(calls.size) { i ->
            names
                ?.getOrNull(i)
                .orEmpty()
                .mapNotNull(byName::get)
        }
    }

    private suspend fun nameFor(
        meta: RecordingMeta,
        taken: List<String>,
    ): String {
        val request =
            RecordingNameRequest(
                startedMs = meta.callMs,
                tzOffsetS = TimeZone.getDefault().getOffset(meta.callMs) / MS_PER_S,
                incoming = meta.incoming,
                taken = taken,
            )
        // A finished recording is never lost to a core that does not answer: it keeps a plain name then.
        val name = withTimeoutOrNull(CORE_WAIT_MS) { rules.name(request) }
        return name?.takeIf(NAME::matches) ?: generateSequence(0) { it + 1 }
            .map { if (it == 0) "call-${meta.callMs}" else "call-${meta.callMs}-$it" }
            .first { it !in taken }
    }

    private suspend fun applyLimits(saved: String?) {
        val limits = limits()
        val all = list.value.orEmpty()
        if (all.isEmpty() || (limits.keepDays == null && limits.maxBytes == null)) return
        val request = RecordingPlanRequest(all.map { it.ref }, limits, clock(), saved)
        val delete = withTimeoutOrNull(CORE_WAIT_MS) { rules.plan(request) }.orEmpty()
        if (delete.isEmpty()) return
        withContext(io) {
            remove(delete)
            list.value = read()
        }
        RostyLog.event(TAG, "limits_deleted", "count" to delete.size)
    }

    private fun remove(names: Collection<String>) {
        for (name in names.filter(NAME::matches)) {
            File(dir, "$name$AUDIO").delete()
            File(dir, "$name$META").delete()
        }
    }

    private fun read(): List<CallRecording> {
        val files = dir.listFiles().orEmpty()
        // A part this old belongs to a process that died: its audio has no index and cannot be played.
        files
            .filter { it.name.endsWith(PART) && clock() - it.lastModified() > STALE_PART_MS }
            .forEach { it.delete() }
        return files
            .filter { it.name.endsWith(AUDIO) }
            .map { audio ->
                val name = audio.name.removeSuffix(AUDIO)
                CallRecording(name, meta(name) ?: RecordingMeta(callMs = audio.lastModified()), audio.length(), audio)
            }.sortedWith(compareByDescending<CallRecording> { it.meta.callMs }.thenByDescending { it.name })
    }

    private fun meta(name: String): RecordingMeta? =
        try {
            json.decodeFromString(RecordingMeta.serializer(), File(dir, "$name$META").readText())
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }

    companion object {
        /** The folder under `noBackupFilesDir`. */
        const val DIR_NAME = "recordings"
        internal const val AUDIO = ".m4a"
        internal const val META = ".json"
        internal const val PART = ".part"
        internal const val STALE_PART_MS = 24L * 60 * 60 * 1000
        private const val CORE_WAIT_MS = 10_000L
        private const val MS_PER_S = 1000
        private const val TAG = "call-recording"
        private val NAME = Regex("[A-Za-z0-9-]+")
        private val json = Json { ignoreUnknownKeys = true }
    }
}
