package dev.rosty.platform.recording

import dev.rosty.platform.files.MediaShare
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Deleting a recording also deletes the copies made for the share sheet, and nothing else that was shared. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForgetSharedTest {
    @Test fun onlyTheCopiesOfTheDeletedRecordingGo() {
        val context = RuntimeEnvironment.getApplication()
        val shared = MediaShare.dir(context)
        val names = listOf("10-call-1-in.m4a", "11-call-1-in.m4a", "12-call-2-in.m4a", "13-card.png")
        for (name in names) File(shared, name).writeText("x")
        MediaShare.forget(context, listOf("call-1-in.m4a"))
        assertEquals(names.drop(2).toSet(), shared.list()?.toSet())
    }
}
