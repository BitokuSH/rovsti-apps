package dev.rosty.platform.recording

import dev.rosty.core.model.phone.RecordingNameRequest
import dev.rosty.core.model.phone.RecordingPlanRequest
import dev.rosty.core.model.phone.RecordingsForCallsRequest
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** The core's rules, simplified: names count up, [delete] is the plan, a recording belongs to a call at its time. */
class FakeRecordingRules(
    var delete: List<String> = emptyList(),
    /** False: the core does not answer. */
    var answers: Boolean = true,
) : RecordingRules {
    val plans = CopyOnWriteArrayList<RecordingPlanRequest>()

    override suspend fun name(request: RecordingNameRequest): String? =
        if (answers) "call-${request.taken.size + 1}-${if (request.incoming) "in" else "out"}" else null

    override suspend fun plan(request: RecordingPlanRequest): List<String>? {
        plans += request
        return delete.takeIf { answers }
    }

    override suspend fun forCalls(request: RecordingsForCallsRequest): List<List<String>>? =
        request.calls
            .map { call ->
                request.recordings
                    .filter { it.number == call.number && it.callMs in call.firstMs..call.lastMs }
                    .map { it.name }
            }.takeIf { answers }
}

/** What each source gives: [levels] is one 100 ms chunk per value (its peak), then [then] for ever. */
class FakeSource(
    private vararg val levels: Int,
    private val then: Int = 0,
) {
    internal fun input(closed: () -> Unit): PcmInput =
        object : PcmInput {
            private var next = 0

            override fun read(buffer: ShortArray): Int {
                // Real reads take as long as the sound; this keeps a test loop from spinning.
                Thread.sleep(1)
                val level = levels.getOrElse(next++) { then }
                if (level < 0) return level
                buffer.fill(level.toShort())
                return buffer.size
            }

            override fun close() = closed()
        }
}

/** Sources by name; one that is missing is refused, as Android refuses the call line. */
class FakeInputs(
    @Volatile var sources: Map<CaptureSource, FakeSource> = emptyMap(),
) : PcmInputs {
    val opened = CopyOnWriteArrayList<CaptureSource>()

    @Volatile var open = 0
        private set

    override fun open(source: CaptureSource): PcmInput? {
        opened += source
        val from = sources[source] ?: return null
        synchronized(this) { open++ }
        return from.input { synchronized(this) { open-- } }
    }
}

/** Writes the sample count into the file, so it exists and has a size. */
class FakeSinks(
    @Volatile var works: Boolean = true,
) : PcmSinks {
    val finished = CopyOnWriteArrayList<Int>()

    override fun open(file: File): PcmSink =
        object : PcmSink {
            private var samples = 0

            override fun write(
                buffer: ShortArray,
                count: Int,
            ): Boolean {
                samples += count
                return works
            }

            override fun finish(): Boolean {
                finished += samples
                file.writeText("$samples")
                return works
            }
        }
}

class FakeForeground : RecordingForeground {
    @Volatile var held = false
        private set

    override fun hold() {
        held = true
    }

    override fun release() {
        held = false
    }
}
