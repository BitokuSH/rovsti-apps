package dev.rosty.platform.recording

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import dev.rosty.core.log.RostyLog
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

private const val TAG = "call-recording"

/** [PcmInputs] on [AudioRecord]. It takes no audio focus and plays nothing: the call must not notice. */
class AndroidPcmInputs : PcmInputs {
    // The recorder checks RECORD_AUDIO before it starts a capture; a permission taken away since throws and is caught.
    @SuppressLint("MissingPermission")
    override fun open(source: CaptureSource): PcmInput? {
        val rate = CallCapture.SAMPLE_RATE
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(rate, channel, encoding)
        if (minimum <= 0) return null
        var record: AudioRecord? = null
        return try {
            record = AudioRecord(source.android, rate, channel, encoding, maxOf(minimum, rate * BYTES_PER_SAMPLE))
            if (record.state == AudioRecord.STATE_INITIALIZED) record.startRecording()
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                AndroidPcmInput(record)
            } else {
                record.release()
                null
            }
        } catch (e: RuntimeException) {
            // IllegalArgument/IllegalState/Security/UnsupportedOperation: phones differ in how they say no.
            RostyLog.w(TAG, "${source.wire} could not be opened", e)
            record?.release()
            null
        }
    }

    private val CaptureSource.android: Int
        get() =
            when (this) {
                CaptureSource.VoiceCall -> MediaRecorder.AudioSource.VOICE_CALL
                CaptureSource.VoiceRecognition -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                CaptureSource.Mic -> MediaRecorder.AudioSource.MIC
            }

    private companion object {
        /** The buffer holds a second, so a slow write loses nothing. */
        const val BYTES_PER_SAMPLE = 2
    }
}

private class AndroidPcmInput(
    private val record: AudioRecord,
) : PcmInput {
    override fun read(buffer: ShortArray): Int = record.read(buffer, 0, buffer.size)

    override fun close() {
        try {
            record.stop()
        } catch (_: IllegalStateException) {
            // Already stopped by the system.
        }
        record.release()
    }
}

/** AAC-LC in an MP4 container (`.m4a`), mono, [BIT_RATE] bit/s. */
class AacSink private constructor(
    private val codec: MediaCodec,
    private val muxer: MediaMuxer,
) : PcmSink {
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var samplesIn = 0L
    private var framesOut = 0
    private var failed = false

    override fun write(
        buffer: ShortArray,
        count: Int,
    ): Boolean =
        guarded {
            var from = 0
            while (from < count) {
                val index = codec.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    val target = requireNotNull(codec.getInputBuffer(index))
                    target.clear()
                    val shorts = target.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val part = minOf(shorts.remaining(), count - from)
                    shorts.put(buffer, from, part)
                    codec.queueInputBuffer(index, 0, part * BYTES_PER_SAMPLE, timeUs(), 0)
                    samplesIn += part
                    from += part
                }
                drain(untilEnd = false)
            }
        }

    override fun finish(): Boolean {
        val ended =
            guarded {
                var tries = 0
                var index = codec.dequeueInputBuffer(WAIT_US)
                while (index < 0 && tries++ < END_TRIES) {
                    drain(untilEnd = false)
                    index = codec.dequeueInputBuffer(WAIT_US)
                }
                check(index >= 0) { "the encoder takes no end" }
                codec.queueInputBuffer(index, 0, 0, timeUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(untilEnd = true)
            }
        // Even after a failed write the frames before it are a file worth closing.
        val closed =
            try {
                if (track >= 0) muxer.stop()
                track >= 0 && framesOut > 0
            } catch (e: IllegalStateException) {
                RostyLog.w(TAG, "the file could not be closed", e)
                false
            }
        if (!ended) RostyLog.event(TAG, "encoder_ended_early", "kept" to closed)
        release(codec, muxer)
        return closed
    }

    private fun timeUs(): Long = samplesIn * US_PER_S / CallCapture.SAMPLE_RATE

    private fun drain(untilEnd: Boolean) {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) WAIT_US else 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }

                index >= 0 -> {
                    idle = 0
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0 && track >= 0) {
                        muxer.writeSampleData(track, requireNotNull(codec.getOutputBuffer(index)), info)
                        framesOut++
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }

                else -> {
                    if (!untilEnd || ++idle > END_TRIES) return
                }
            }
        }
    }

    /** Runs [block] unless an earlier one failed; the codec and the muxer are of no use after an exception. */
    private inline fun guarded(block: () -> Unit): Boolean {
        if (failed) return false
        try {
            block()
        } catch (e: IllegalStateException) {
            RostyLog.w(TAG, "the encoder failed", e)
            failed = true
        } catch (e: IllegalArgumentException) {
            RostyLog.w(TAG, "the encoder refused a buffer", e)
            failed = true
        }
        return !failed
    }

    companion object : PcmSinks {
        const val BIT_RATE = 32_000
        private const val BYTES_PER_SAMPLE = 2
        private const val WAIT_US = 10_000L
        private const val US_PER_S = 1_000_000L

        /** One second of [WAIT_US] waits. */
        private const val END_TRIES = 100

        override fun open(file: File): PcmSink? {
            var codec: MediaCodec? = null
            var muxer: MediaMuxer? = null
            return try {
                val format =
                    MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, CallCapture.SAMPLE_RATE, 1).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CallCapture.SAMPLE_RATE * BYTES_PER_SAMPLE)
                    }
                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                codec.start()
                AacSink(codec, muxer)
            } catch (e: IOException) {
                RostyLog.w(TAG, "the recording file could not be opened", e)
                release(codec, muxer)
                null
            } catch (e: RuntimeException) {
                RostyLog.w(TAG, "the encoder could not be opened", e)
                release(codec, muxer)
                null
            }
        }

        private fun release(
            codec: MediaCodec?,
            muxer: MediaMuxer?,
        ) {
            codec?.release()
            try {
                muxer?.release()
            } catch (_: IllegalStateException) {
                // Released after a failed start: the file is closed anyway.
            }
        }
    }
}
