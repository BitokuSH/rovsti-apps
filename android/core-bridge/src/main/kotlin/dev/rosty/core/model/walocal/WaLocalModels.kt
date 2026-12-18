@file:OptIn(ExperimentalSerializationApi::class)

package dev.rosty.core.model.walocal

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The on-device people link (`rosty_wa_local`, AD-WA13): Contacts' own WhatsApp companion device that only looks up
 * people (names, pictures). Its state is sealed with [keyB64], a 32-byte key the app keeps under its Keystore key, in
 * `wa-local.bin` under [dir] (the app's `noBackupFilesDir`; left out: the core's data dir).
 */
@Serializable
data class WaLocalStoredRequest(
    @EncodeDefault(NEVER) val dir: String? = null,
    @SerialName("key_b64") val keyB64: String,
)

/** `wa_local.stored`: what the sealed file says, without touching the network. */
@Serializable
data class WaLocalStored(
    val linked: Boolean,
    @EncodeDefault(NEVER) val phone: String? = null,
    @SerialName("linked_ms") val linkedMs: Long,
    @SerialName("connected_ms") val connectedMs: Long,
)

/** `wa_local.open`: [pair] pairs a new device when none is stored (QR, or [pairPhone]'s code). */
@Serializable
data class WaLocalOpenRequest(
    @EncodeDefault(NEVER) val dir: String? = null,
    @SerialName("key_b64") val keyB64: String,
    val pair: Boolean = false,
    @SerialName("pair_phone") @EncodeDefault(NEVER) val pairPhone: String? = null,
)

@Serializable
data class WaLocalOpenAnswer(
    val handle: Long,
    val state: WaLocalState,
)

/**
 * Where a run stands; [state] is one of the constants below. `pairing` carries [qr] or [pairCode] and [validMs],
 * `connected` the account's [phone], `banned` [untilMs], `failed` [message].
 */
@Serializable
data class WaLocalState(
    val state: String,
    @EncodeDefault(NEVER) val qr: String? = null,
    @SerialName("pair_code") @EncodeDefault(NEVER) val pairCode: String? = null,
    @SerialName("valid_ms") @EncodeDefault(NEVER) val validMs: Long? = null,
    @EncodeDefault(NEVER) val phone: String? = null,
    @SerialName("until_ms") @EncodeDefault(NEVER) val untilMs: Long? = null,
    @EncodeDefault(NEVER) val message: String? = null,
) {
    /** The run ended; open again (or link again) to go on. */
    val terminal: Boolean get() = state == LOGGED_OUT || state == BANNED || state == FAILED

    companion object {
        const val CONNECTING = "connecting"
        const val PAIRING = "pairing"
        const val CONNECTED = "connected"
        const val LOGGED_OUT = "logged_out"
        const val BANNED = "banned"
        const val FAILED = "failed"
    }
}

/** `wa_local.wait`: blocks up to [waitMs] (at most 30 s) for the state to change. */
@Serializable
data class WaLocalWaitRequest(
    val handle: Long,
    @SerialName("wait_ms") val waitMs: Long = 0,
)

/** `wa_local.lookup` / `wa_local.profiles`. */
@Serializable
data class WaLocalJidsRequest(
    val handle: Long,
    val jids: List<String>,
)

/** `wa_local.picture`: the answer is a `PictureAnswer` whose `path` the caller reads and deletes. */
@Serializable
data class WaLocalPictureRequest(
    val handle: Long,
    val jid: String,
    @SerialName("known_id") @EncodeDefault(NEVER) val knownId: String? = null,
    @SerialName("out_dir") @EncodeDefault(NEVER) val outDir: String? = null,
)

@Serializable
data class WaLocalHandleRequest(
    val handle: Long,
)

@Serializable
data class WaLocalClosed(
    val closed: Boolean,
)

/** `wa_local.unlink`: with an open, connected [handle] WhatsApp is told too; the file is deleted either way. */
@Serializable
data class WaLocalUnlinkRequest(
    @EncodeDefault(NEVER) val handle: Long? = null,
    @EncodeDefault(NEVER) val dir: String? = null,
)

@Serializable
data class WaLocalUnlinked(
    @SerialName("told_whatsapp") val toldWhatsapp: Boolean,
)
