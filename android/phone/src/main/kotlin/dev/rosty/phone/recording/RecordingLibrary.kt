package dev.rosty.phone.recording

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import dev.rosty.core.model.chat.VoicePlayerState
import dev.rosty.core.model.phone.CallSpan
import dev.rosty.platform.files.FilesRepository
import dev.rosty.platform.recording.CallRecording
import dev.rosty.platform.recording.CaptureSource
import dev.rosty.platform.recording.RecordingStore
import dev.rosty.platform.telephony.VoicePlayer
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** One recorded call as the lists show it. [who] is a name, else the number as people read it; null for a withheld caller. */
@Immutable
data class RecordingUi(
    val name: String,
    val who: String?,
    val callMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    /** Recorded from the line itself: both sides are as loud as they were. */
    val fromLine: Boolean = false,
)

/** The one recording that plays, or was paused; [name] empty for none. */
@Immutable
data class Playback(
    val name: String = "",
    val playing: Boolean = false,
    val positionMs: Long = 0,
)

/** Android's player, replaced in tests. */
interface PlayerEngine {
    fun play(
        name: String,
        path: String,
        fromMs: Long,
    ): Boolean

    fun pause()

    fun stop()

    fun state(): Playback
}

/** [PlayerEngine] on the platform's one voice player. */
class VoicePlayerEngine(
    private val context: Context,
) : PlayerEngine {
    private val json = Json { ignoreUnknownKeys = true }

    override fun play(
        name: String,
        path: String,
        fromMs: Long,
    ): Boolean = VoicePlayer.play(context, name, path, fromMs, 1f)

    override fun pause() {
        VoicePlayer.pause(context)
    }

    override fun stop() {
        VoicePlayer.stop(context)
    }

    override fun state(): Playback {
        val now = json.decodeFromString(VoicePlayerState.serializer(), VoicePlayer.stateJson())
        return Playback(now.key, now.playing, if (now.ended) 0 else now.positionMs)
    }
}

/**
 * The recorded calls for the screens: the lists by call, one player, sharing and deleting. The files are the
 * [RecordingStore]'s; it reads them once this is made (the first screen that shows calls), never in a cold process.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingLibrary(
    private val store: RecordingStore,
    private val engine: PlayerEngine,
    private val files: FilesRepository,
    /** The name for a number, else the number as people read it. */
    private val whoIs: suspend (String) -> String,
    /** Drops the copies an earlier share left in the cache. */
    private val forgetShared: (Collection<String>) -> Unit,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    init {
        scope.launch { store.refresh() }
    }

    /** Null until the folder was read. */
    val recordings: StateFlow<List<CallRecording>?> = store.recordings

    /** Every recording, newest call first; null until the folder was read. */
    val all: Flow<ImmutableList<RecordingUi>?> = recordings.mapLatest { list -> list?.let { toUi(it) } }

    private val now = MutableStateFlow(Playback())
    val playback: StateFlow<Playback> = now.asStateFlow()
    private val playerLock = Mutex()
    private var ticker: Job? = null

    /** The recordings of the call of [number] at [atMs], oldest first, as they come and go. */
    fun ofCall(
        number: String,
        atMs: Long,
    ): Flow<ImmutableList<RecordingUi>> =
        recordings
            .mapLatest { toUi(store.forCalls(listOf(CallSpan(number, atMs, atMs))).first()) }
            .distinctUntilChanged()

    /** Which of [calls] have a recording. */
    suspend fun recorded(calls: List<CallSpan>): List<Boolean> = store.forCalls(calls).map { it.isNotEmpty() }

    /** Plays [name], or pauses it when it plays. False when it could not be played. */
    suspend fun toggle(name: String): Boolean =
        playerLock.withLock {
            val before = now.value
            if (before.name == name && before.playing) {
                withContext(io) { engine.pause() }
                publish()
                return true
            }
            val path = fileOf(name)?.file?.path ?: return false
            val from = if (before.name == name) before.positionMs else 0
            val started = withContext(io) { engine.play(name, path, from) }
            publish()
            if (started) tick()
            started
        }

    /** The page that plays has closed. */
    fun stop() {
        scope.launch {
            playerLock.withLock {
                ticker?.cancel()
                if (now.value.name.isNotEmpty()) withContext(io) { engine.stop() }
                now.value = Playback()
            }
        }
    }

    /** A copy of [name] another app may read, for the share sheet the user asked for; null when it is gone. */
    suspend fun share(name: String): Uri? = fileOf(name)?.let { files.stageForShare(it.file.path, it.file.name) }

    suspend fun delete(names: Collection<String>) {
        if (now.value.name in names) stop()
        store.delete(names)
        withContext(io) { forgetShared(names) }
    }

    suspend fun deleteAll() = delete(recordings.value.orEmpty().map { it.name })

    private fun fileOf(name: String): CallRecording? = recordings.value?.firstOrNull { it.name == name }

    private suspend fun publish() {
        now.value = withContext(io) { engine.state() }
    }

    private fun tick() {
        ticker?.cancel()
        ticker =
            scope.launch {
                while (now.value.playing) {
                    delay(TICK_MS)
                    playerLock.withLock { publish() }
                }
            }
    }

    private suspend fun toUi(list: List<CallRecording>): ImmutableList<RecordingUi> {
        val names = HashMap<String, String>()
        return list
            .map { one ->
                val number = one.meta.number
                RecordingUi(
                    name = one.name,
                    who = number.takeIf { it.isNotBlank() }?.let { names.getOrPut(it) { whoIs(it) } },
                    callMs = one.meta.callMs,
                    durationMs = one.meta.durationMs,
                    sizeBytes = one.sizeBytes,
                    fromLine = one.meta.source == CaptureSource.VoiceCall.wire,
                )
            }.toImmutableList()
    }

    private companion object {
        const val TICK_MS = 250L
    }
}
