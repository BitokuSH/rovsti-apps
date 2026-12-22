@file:OptIn(ExperimentalSerializationApi::class)

package dev.rosty.core.model.phone

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// `call_recording.*`: recorded calls. See `crates/rosty_ffi/src/ops/phone/recording.rs`.

@Serializable
data class RecordingNameRequest(
    @SerialName("started_ms") val startedMs: Long,
    @SerialName("tz_offset_s") val tzOffsetS: Int,
    val incoming: Boolean,
    @EncodeDefault(NEVER) val taken: List<String> = emptyList(),
)

@Serializable
data class RecordingNameAnswer(
    val name: String,
)

/** One recording as the rules see it; [number] is empty for a withheld caller. */
@Serializable
data class RecordingRef(
    val name: String,
    @EncodeDefault(NEVER) val number: String = "",
    @SerialName("call_ms") val callMs: Long,
    @SerialName("size_bytes") @EncodeDefault(NEVER) val sizeBytes: Long = 0,
)

/** The user's limits; null means no limit. */
@Serializable
data class RecordingLimits(
    @SerialName("keep_days") @EncodeDefault(NEVER) val keepDays: Int? = null,
    @SerialName("max_bytes") @EncodeDefault(NEVER) val maxBytes: Long? = null,
)

/** [saved] is the recording that was just made: it is never deleted by the plan. */
@Serializable
data class RecordingPlanRequest(
    val recordings: List<RecordingRef>,
    val limits: RecordingLimits,
    @SerialName("now_ms") val nowMs: Long,
    @EncodeDefault(NEVER) val saved: String? = null,
)

@Serializable
data class RecordingPlanAnswer(
    val delete: List<String>,
    @SerialName("kept_bytes") val keptBytes: Long,
)

/** One call, or a Recents row of several calls to one number. */
@Serializable
data class CallSpan(
    @EncodeDefault(NEVER) val number: String = "",
    @SerialName("first_ms") val firstMs: Long,
    @SerialName("last_ms") val lastMs: Long,
)

@Serializable
data class RecordingsForCallsRequest(
    val recordings: List<RecordingRef>,
    val calls: List<CallSpan>,
)

/** One list of recording names per call, in request order. */
@Serializable
data class RecordingsForCallsAnswer(
    val names: List<List<String>>,
)
