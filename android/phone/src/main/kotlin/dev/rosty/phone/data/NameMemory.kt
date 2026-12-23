package dev.rosty.phone.data

import dev.rosty.core.log.RostyLog
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * The names Recents showed last, by raw number, so that a cold start draws names at once instead of numbers that turn
 * into names when the contacts are read. A number nobody owns is kept too, with an empty name: it is known, and the first
 * frame need not wait for it. Contact names only, never WhatsApp's, which stay in memory (`plans/wa-vault.md` 13.5).
 * Never throws; a file that cannot be read counts as empty.
 */
interface NameMemory {
    fun load(): Map<String, String>

    fun save(names: Map<String, String>)
}

/** [NameMemory] as one small JSON file in the app's private, never backed up storage. */
class FileNameMemory(
    private val file: File,
) : NameMemory {
    override fun load(): Map<String, String> =
        try {
            if (!file.exists()) {
                emptyMap()
            } else {
                val json = JSONObject(file.readText())
                json.keys().asSequence().associateWith { json.getString(it) }
            }
        } catch (e: IOException) {
            RostyLog.w(TAG, "names of the last run: not read", e)
            emptyMap()
        } catch (e: JSONException) {
            RostyLog.w(TAG, "names of the last run: not readable", e)
            emptyMap()
        }

    override fun save(names: Map<String, String>) {
        try {
            val part = File(file.path + ".part")
            part.writeText(JSONObject(names).toString())
            if (!part.renameTo(file)) part.delete()
        } catch (e: IOException) {
            RostyLog.w(TAG, "names of the last run: not written", e)
        }
    }

    private companion object {
        const val TAG = "contacts"
    }
}
