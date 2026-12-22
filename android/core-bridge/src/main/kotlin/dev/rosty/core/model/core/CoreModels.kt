@file:OptIn(ExperimentalSerializationApi::class)

package dev.rosty.core.model.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Models of the `core.*` ops (E2.7). They mirror `crates/rosty_ffi/fixtures/core.*.json`; ContractFixturesTest decodes
// every fixture strictly into these and re-encodes it, so a field renamed on one side fails a test on the other.

/** `core.version` answer and the `init` answer. */
@Serializable
data class VersionInfo(
    val version: String,
    val abi: Int,
)

/** `core.data_dir` answer: what `init` stored. */
@Serializable
data class DataDirInfo(
    @SerialName("data_dir") val dataDir: String,
    @SerialName("cache_dir") val cacheDir: String,
    @SerialName("app_id") val appId: String,
    val sdk: Int,
)

/** `core.echo` request and answer: the bridge returns its request unchanged. */
@Serializable
data class EchoProbe(
    val text: String,
    val numbers: List<Int>,
    val nested: EchoNested,
)

@Serializable
data class EchoNested(
    val flag: Boolean,
    val note: String?,
)

/** `core.fail` request: asks the core to answer an error of [kind] (error-mapping tests). */
@Serializable
data class FailRequest(
    val kind: String,
    val message: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val detail: JsonElement? = null,
)

/** The `err` object of an envelope. */
@Serializable
data class ErrorBody(
    val kind: String,
    val message: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val detail: JsonElement? = null,
)

/** The envelope of a successful call: `{"ok": value}`. */
@Serializable
data class OkEnvelope<T>(
    val ok: T,
)

/** The envelope of a failed call: `{"err": {...}}`. */
@Serializable
data class ErrEnvelope(
    val err: ErrorBody,
)

/** `core.set_language`: the language the core writes its sentences in, as a tag (`tr-TR`). */
@Serializable
data class SetLanguageRequest(
    val tag: String,
)

/** The language the core now writes: `en` or `tr`. */
@Serializable
data class SetLanguageAnswer(
    val language: String,
)

/** `core.logs_drain` request: the Rust log lines after [afterSeq], at most [max] (Rust caps it at 500). */
@Serializable
data class LogsDrainRequest(
    @SerialName("after_seq") val afterSeq: Long,
    val max: Int,
)

/** One Rust log line, already masked by `rosty_core::redact`. */
@Serializable
data class RustLogLine(
    val seq: Long,
    @SerialName("time_ms") val timeMs: Long,
    /** `error`, `warn`, `info`, `debug` or `trace`. */
    val level: String,
    /** The Rust module path, e.g. `rosty::sync`. */
    val target: String,
    val text: String,
)

/** `core.logs_drain` answer: [dropped] lines after the asked seq were lost; ask after [lastSeq] next time. */
@Serializable
data class LogsDrainAnswer(
    val entries: List<RustLogLine>,
    val dropped: Long,
    @SerialName("last_seq") val lastSeq: Long,
)
