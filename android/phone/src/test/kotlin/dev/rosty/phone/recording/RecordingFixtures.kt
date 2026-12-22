package dev.rosty.phone.recording

import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.platform.files.FakeFilesRepository
import dev.rosty.platform.recording.FakeRecordingRules
import dev.rosty.platform.recording.RecordingMeta
import dev.rosty.platform.recording.RecordingStore
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** The recordings the screenshots show. */
internal object RecordingSample {
    private const val T = 1_790_000_000_000L
    private const val HOUR = 3_600_000L

    val one = RecordingUi("call-1", "Ayse Yilmaz", T, 185_000, 742_000)

    val list =
        persistentListOf(
            one,
            RecordingUi("call-2", "+90 212 555 01 02", T - 5 * HOUR, 48_000, 195_000),
            RecordingUi("call-3", null, T - 26 * HOUR, 3_731_000, 14_900_000),
            RecordingUi("call-4", "Muhasebe Departmani Ortak Hatti Istanbul", T - 50 * HOUR, 610_000, 2_440_000, true),
        )
    val playing = Playback("call-1", playing = true, positionMs = 72_000)
}

internal object NoRecordingActions : RecordingActions {
    override fun play(name: String) = Unit

    override fun share(name: String) = Unit

    override fun delete(name: String) = Unit
}

/** The player without Android. */
internal class FakeEngine(
    @Volatile var works: Boolean = true,
) : PlayerEngine {
    @Volatile var now = Playback()
    val calls = CopyOnWriteArrayList<String>()

    override fun play(
        name: String,
        path: String,
        fromMs: Long,
    ): Boolean {
        calls += "play $name $fromMs ${File(path).name}"
        if (works) now = Playback(name, true, fromMs)
        return works
    }

    override fun pause() {
        calls += "pause"
        now = now.copy(playing = false)
    }

    override fun stop() {
        calls += "stop"
        now = Playback()
    }

    override fun state(): Playback = now
}

/** The library over a real store in [dir]. */
internal class LibraryRig(
    val dir: File,
    scope: CoroutineScope,
) {
    val engine = FakeEngine()
    val files = FakeFilesRepository()
    val forgotten = CopyOnWriteArrayList<String>()
    val store =
        RecordingStore(dir, FakeRecordingRules(), { RecordingLimits() }, System::currentTimeMillis, Dispatchers.IO)
    val library by lazy {
        RecordingLibrary(
            store,
            engine,
            files,
            whoIs = { if (it.endsWith("33")) "Ayse" else it },
            forgetShared = { forgotten += it },
            scope,
        )
    }

    /** Puts a recording into the folder, as the recorder leaves it. */
    fun put(
        name: String,
        number: String,
        callMs: Long,
        source: String = "mic",
    ) {
        dir.mkdirs()
        val meta = RecordingMeta(number, callMs, incoming = true, durationMs = 5_000, source = source)
        File(dir, "$name.m4a").writeText("sound")
        File(dir, "$name.json").writeText(Json.encodeToString(RecordingMeta.serializer(), meta))
    }
}
