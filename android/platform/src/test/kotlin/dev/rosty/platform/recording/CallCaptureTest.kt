package dev.rosty.platform.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The source chain: only a source that gives sound counts, silence never becomes a file. */
class CallCaptureTest {
    @get:Rule val folder = TemporaryFolder()

    @get:Rule val timeout: Timeout = Timeout.seconds(20)

    private val inputs = FakeInputs()
    private val sinks = FakeSinks()
    private val phases = CopyOnWriteArrayList<CapturePhase>()
    private var space = true

    private fun capture(file: File = File(folder.root, "a.part")) =
        CallCapture(
            file = file,
            inputs = inputs,
            sinks = sinks,
            hasSpace = { space },
            onPhase = { phase, _ -> phases += phase },
            retryMs = 5,
        )

    /** Runs [capture] until [until], then stops it. */
    private fun run(
        capture: CallCapture = capture(),
        until: () -> Boolean,
    ): CaptureResult {
        lateinit var result: CaptureResult
        val worker = thread { result = capture.run() }
        while (!until()) Thread.sleep(1)
        capture.stop()
        worker.join()
        return result
    }

    @Test fun theCallLineIsUsedWhenItGivesSound() {
        inputs.sources = mapOf(CaptureSource.VoiceCall to FakeSource(0, 0, 900, then = 900))
        val result = run { CapturePhase.Recording in phases }
        assertEquals(CaptureSource.VoiceCall, result.source)
        assertTrue(result.playable)
        assertEquals(listOf(CaptureSource.VoiceCall), inputs.opened.toList())
        assertEquals("the silent start is kept too", true, result.durationMs >= 300)
        assertEquals(0, inputs.open)
    }

    @Test fun aRefusedLineFallsBackToVoiceRecognition() {
        inputs.sources = mapOf(CaptureSource.VoiceRecognition to FakeSource(then = 200))
        val result = run { CapturePhase.Recording in phases }
        assertEquals(CaptureSource.VoiceRecognition, result.source)
        assertEquals(listOf(CaptureSource.VoiceCall, CaptureSource.VoiceRecognition), inputs.opened.toList())
    }

    @Test fun aSilentLineFallsThroughToTheMicrophone() {
        inputs.sources =
            mapOf(
                CaptureSource.VoiceCall to FakeSource(),
                CaptureSource.VoiceRecognition to FakeSource(),
                CaptureSource.Mic to FakeSource(then = 50),
            )
        val result = run { CapturePhase.Recording in phases }
        assertEquals(CaptureSource.Mic, result.source)
        assertEquals(CaptureSource.entries, inputs.opened.toList())
    }

    @Test fun silenceEverywhereSavesNothingAndSaysSo() {
        inputs.sources = CaptureSource.entries.associateWith { FakeSource() }
        val file = File(folder.root, "b.part")
        val result = run(capture(file)) { CapturePhase.NoAudio in phases }
        assertNull(result.source)
        assertFalse(result.playable)
        assertEquals(0, result.durationMs)
        assertFalse(file.exists())
        assertFalse(CapturePhase.Recording in phases)
    }

    @Test fun soundThatComesLaterIsRecorded() {
        inputs.sources = emptyMap()
        val result =
            run {
                if (CapturePhase.NoAudio in phases) {
                    inputs.sources = mapOf(CaptureSource.Mic to FakeSource(then = 300))
                }
                CapturePhase.Recording in phases
            }
        assertEquals(CaptureSource.Mic, result.source)
        assertTrue(result.playable)
    }

    @Test fun aSourceThatBreaksIsOpenedAgainIntoTheSameFile() {
        inputs.sources = mapOf(CaptureSource.Mic to FakeSource(500, 500, -6))
        val result = run { inputs.opened.count { it == CaptureSource.Mic } >= 3 }
        assertEquals(1, sinks.finished.size)
        assertTrue(result.durationMs >= 400)
    }

    @Test fun aPauseLetsTheMicrophoneGo() {
        inputs.sources = mapOf(CaptureSource.Mic to FakeSource(then = 500))
        val capture = capture()
        var released = false
        val result =
            run(capture) {
                when {
                    CapturePhase.Paused in phases && !released -> {
                        released = inputs.open == 0
                        if (released) {
                            phases.clear()
                            capture.setPaused(false)
                        }
                        false
                    }

                    released -> {
                        CapturePhase.Recording in phases
                    }

                    else -> {
                        if (CapturePhase.Recording in phases) capture.setPaused(true)
                        false
                    }
                }
            }
        assertTrue(released)
        assertEquals(1, sinks.finished.size)
        assertTrue(result.playable)
    }

    @Test fun aFullDiskEndsItWithWhatItHas() {
        inputs.sources = mapOf(CaptureSource.Mic to FakeSource(then = 500))
        space = false
        val result = capture().run()
        assertTrue(result.playable)
        assertTrue(result.durationMs > 0)
    }

    @Test fun anEncoderThatFailsEndsItWithoutAFile() {
        inputs.sources = mapOf(CaptureSource.Mic to FakeSource(then = 500))
        sinks.works = false
        val file = File(folder.root, "c.part")
        val result = capture(file).run()
        assertFalse(result.playable)
        assertEquals(CaptureSource.Mic, result.source)
        assertFalse(file.exists())
    }
}
