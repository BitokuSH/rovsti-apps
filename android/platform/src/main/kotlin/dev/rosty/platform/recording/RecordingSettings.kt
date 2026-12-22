package dev.rosty.platform.recording

import android.content.Context
import android.content.SharedPreferences
import dev.rosty.core.model.phone.RecordingLimits
import dev.rosty.platform.PlatformPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which calls record by themselves. */
enum class AutoRecord(
    internal val wire: String,
) {
    Off("off"),
    All("all"),
    Chosen("chosen"),
}

/**
 * The user's choices about call recording. Everything is off until [enabled], which needs the written notice accepted
 * ([noticeAcceptedMs]); see [RecordingSettingsStore.setEnabled].
 */
data class RecordingSettings(
    val enabled: Boolean = false,
    val noticeAcceptedMs: Long = 0,
    val auto: AutoRecord = AutoRecord.Off,
    /** The numbers [AutoRecord.Chosen] records, as the contact has them. */
    val chosen: List<String> = emptyList(),
    val limits: RecordingLimits = RecordingLimits(),
) {
    val noticeAccepted: Boolean get() = noticeAcceptedMs > 0
}

/**
 * [RecordingSettings] in preferences of their own: a call that wakes a cold process reads them without the Rust core,
 * and they stay out of the settings backup, so a restored phone asks for the notice again.
 */
class RecordingSettingsStore(
    private val prefs: SharedPreferences,
) {
    private val value = MutableStateFlow(read())

    val settings: StateFlow<RecordingSettings> = value.asStateFlow()

    /** Turns recording on or off. Turning it on without an accepted notice does nothing and answers false. */
    fun setEnabled(on: Boolean): Boolean {
        if (on && !value.value.noticeAccepted) return false
        update { it.copy(enabled = on) }
        return true
    }

    /** The user read and accepted the notice: recording is on from here. */
    fun acceptNotice(nowMs: Long) = update { it.copy(noticeAcceptedMs = nowMs.coerceAtLeast(1), enabled = true) }

    fun setAuto(auto: AutoRecord) = update { it.copy(auto = auto) }

    fun setChosen(numbers: List<String>) = update { it.copy(chosen = numbers.distinct()) }

    fun setLimits(limits: RecordingLimits) = update { it.copy(limits = limits) }

    @Synchronized
    private fun update(change: (RecordingSettings) -> RecordingSettings) {
        val next = change(value.value)
        if (next == value.value) return
        prefs
            .edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putLong(KEY_NOTICE, next.noticeAcceptedMs)
            .putString(KEY_AUTO, next.auto.wire)
            .putStringSet(KEY_CHOSEN, next.chosen.toSet())
            .putInt(KEY_DAYS, next.limits.keepDays ?: 0)
            .putLong(KEY_BYTES, next.limits.maxBytes ?: 0)
            .apply()
        value.value = next
    }

    private fun read(): RecordingSettings {
        val notice = prefs.getLong(KEY_NOTICE, 0)
        return RecordingSettings(
            enabled = notice > 0 && prefs.getBoolean(KEY_ENABLED, false),
            noticeAcceptedMs = notice,
            auto = AutoRecord.entries.firstOrNull { it.wire == prefs.getString(KEY_AUTO, null) } ?: AutoRecord.Off,
            chosen = prefs.getStringSet(KEY_CHOSEN, null).orEmpty().sorted(),
            limits =
                RecordingLimits(
                    keepDays = prefs.getInt(KEY_DAYS, 0).takeIf { it > 0 },
                    maxBytes = prefs.getLong(KEY_BYTES, 0).takeIf { it > 0 },
                ),
        )
    }

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_NOTICE = "notice_accepted_ms"
        private const val KEY_AUTO = "auto"
        private const val KEY_CHOSEN = "chosen"
        private const val KEY_DAYS = "keep_days"
        private const val KEY_BYTES = "max_bytes"

        fun of(context: Context): RecordingSettingsStore =
            RecordingSettingsStore(
                context.getSharedPreferences(PlatformPrefs.CALL_RECORDING, Context.MODE_PRIVATE),
            )
    }
}
