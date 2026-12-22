package dev.rosty.platform.recording

import dev.rosty.core.log.RostyLog
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

/** Where the sound comes from, best first. [wire] goes into the recording's metadata and the log. */
enum class CaptureSource(
    val wire: String,
    /** How long the source may be silent before the next one is tried. */
    internal val probeMs: Int,
) {
    /** Both sides from the line. Needs `CAPTURE_AUDIO_OUTPUT` on stock Android; some phones allow a dialer. */
    VoiceCall("voice_call", 2_500),

    /** The microphone without the phone's voice processing: hears the other side best on speaker. */
    VoiceRecognition("voice_recognition", 1_500),
    Mic("mic", 1_500),
}

/** 16-bit mono PCM of one open source. */
interface PcmInput {
    /** Blocks for the next samples; the count, or a negative number when the source broke. */
    fun read(buffer: ShortArray): Int

    fun close()
}

/** Opens a source; null when this phone refuses it. */
fun interface PcmInputs {
    fun open(source: CaptureSource): PcmInput?
}

/** The encoded file. */
interface PcmSink {
    /** False when the sound could not be written (the disk is full, the encoder failed). */
    fun write(
        buffer: ShortArray,
        count: Int,
    ): Boolean

    /** Ends the file. True when it can be played. */
    fun finish(): Boolean
}

fun interface PcmSinks {
    fun open(file: File): PcmSink?
}

enum class CapturePhase {
    /** Looking for a source that gives sound. */
    Starting,
    Recording,
    Paused,

    /** Every source is silent or refused; it keeps trying. */
    NoAudio,
}

/** What a capture left behind; [source] is the last source that gave sound, null when none ever did. */
data class CaptureResult(
    val source: CaptureSource?,
    val durationMs: Long,
    val playable: Boolean,
)

/**
 * Records one call into one file, on the thread that calls [run].
 *
 * Android gives an app without `CAPTURE_AUDIO_OUTPUT` either an error or perfect digital silence during a call, and
 * which one depends on the phone. So a source counts only once real sound arrives: until then its samples are held
 * back, and after [CaptureSource.probeMs] of silence the next source is tried. When all are silent it starts over
 * (another app may let the microphone go, the user may unmute), and nothing is written, so a call that Android kept
 * silent leaves no file that looks like a recording.
 */
class CallCapture(
    private val file: File,
    private val inputs: PcmInputs,
    private val sinks: PcmSinks,
    private val hasSpace: () -> Boolean,
    private val onPhase: (phase: CapturePhase, writtenMs: Long) -> Unit,
    /** Called before each round over the sources (the foreground service may have been refused the first time). */
    private val beforeRound: () -> Unit = {},
    private val retryMs: Long = RETRY_MS,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    @Volatile private var paused = false

    @Volatile private var stopped = false

    private var sink: PcmSink? = null
    private var source: CaptureSource? = null
    private var written = 0L
    private var phase: CapturePhase? = null

    /** Lets the microphone go (the call is on hold) or takes it again. */
    fun setPaused(value: Boolean) =
        lock.withLock {
            paused = value
            changed.signalAll()
        }

    fun stop() =
        lock.withLock {
            stopped = true
            changed.signalAll()
        }

    /** Records until [stop], a full disk or a failed encoder. Blocks. */
    fun run(): CaptureResult {
        try {
            record()
        } catch (e: RuntimeException) {
            RostyLog.e(TAG, "the capture failed; what it has is kept", e)
        }
        val playable = sink?.finish() ?: false
        sink = null
        if (!playable) file.delete()
        return CaptureResult(source, writtenMs(), playable)
    }

    private fun record() {
        while (!stopped) {
            if (paused) {
                report(CapturePhase.Paused)
                waitWhilePaused()
                continue
            }
            if (phase != CapturePhase.NoAudio) report(CapturePhase.Starting)
            beforeRound()
            when (round()) {
                Round.Again -> {
                    Unit
                }

                Round.Silent -> {
                    report(CapturePhase.NoAudio)
                    pauseBetweenRounds()
                }

                Round.Broken -> {
                    return
                }
            }
        }
    }

    private enum class Round { Again, Silent, Broken }

    /** Tries the sources in order, the one that last worked first, and records from the first that gives sound. */
    private fun round(): Round {
        val order = listOfNotNull(source) + CaptureSource.entries.filter { it != source }
        for (candidate in order) {
            if (stopped || paused) return Round.Again
            val input = inputs.open(candidate)
            if (input == null) {
                RostyLog.event(TAG, "source_refused", "source" to candidate.wire)
                continue
            }
            try {
                val end = drain(candidate, input)
                if (end != null) return end
            } finally {
                input.close()
            }
        }
        return Round.Silent
    }

    /** Reads [input] until something ends it; null when it stayed silent or broke before giving any sound. */
    private fun drain(
        candidate: CaptureSource,
        input: PcmInput,
    ): Round? {
        val buffer = ShortArray(CHUNK)
        val held = ArrayList<ShortArray>()
        val probeSamples = candidate.probeMs * SAMPLE_RATE / MS_PER_S
        var heldSamples = 0
        var heard = false
        var chunks = 0
        while (!stopped && !paused) {
            val count = input.read(buffer)
            if (count < 0) {
                RostyLog.event(TAG, "source_broke", "source" to candidate.wire, "code" to count)
                return if (heard) Round.Again else null
            }
            if (count == 0) continue
            if (heard) {
                if (!write(buffer, count)) return Round.Broken
                if (++chunks % SPACE_EVERY == 0 && !hasSpace()) {
                    RostyLog.event(TAG, "disk_full")
                    return Round.Broken
                }
                continue
            }
            held += buffer.copyOf(count)
            heldSamples += count
            if (peak(buffer, count) > SILENCE_PEAK) {
                heard = true
                source = candidate
                RostyLog.event(TAG, "source_works", "source" to candidate.wire)
                if (!held.all { write(it, it.size) }) return Round.Broken
                held.clear()
                report(CapturePhase.Recording)
            } else if (heldSamples >= probeSamples) {
                RostyLog.event(TAG, "source_silent", "source" to candidate.wire)
                return null
            }
        }
        return Round.Again
    }

    private fun write(
        buffer: ShortArray,
        count: Int,
    ): Boolean {
        val target = sink ?: sinks.open(file)?.also { sink = it } ?: return false
        if (!target.write(buffer, count)) return false
        written += count
        return true
    }

    private fun writtenMs(): Long = written * MS_PER_S / SAMPLE_RATE

    private fun report(next: CapturePhase) {
        if (next == phase) return
        phase = next
        onPhase(next, writtenMs())
    }

    private fun waitWhilePaused() = lock.withLock { while (paused && !stopped) changed.await() }

    private fun pauseBetweenRounds() =
        lock.withLock {
            if (!paused && !stopped) changed.await(retryMs, TimeUnit.MILLISECONDS)
        }

    companion object {
        /** Wide enough for HD calls; speech at 32 kbit/s is about 14 MB an hour. */
        const val SAMPLE_RATE = 16_000

        /** 100 ms: how late a stop or a hold can be noticed. */
        internal const val CHUNK = SAMPLE_RATE / 10

        /** A silenced source gives exact zeros; a real microphone in a quiet room is well above this. */
        internal const val SILENCE_PEAK = 4
        private const val SPACE_EVERY = 100
        private const val RETRY_MS = 1_000L
        private const val MS_PER_S = 1000
        private const val TAG = "call-recording"

        internal fun peak(
            buffer: ShortArray,
            count: Int,
        ): Int {
            var peak = 0
            for (i in 0 until count) peak = maxOf(peak, abs(buffer[i].toInt()))
            return peak
        }
    }
}
