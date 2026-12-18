package dev.rosty.people.sync

import dev.rosty.core.Outcome
import dev.rosty.core.RustError
import dev.rosty.core.log.RostyLog
import dev.rosty.core.model.wa.PictureAnswer
import dev.rosty.core.model.wa.WaProfile
import dev.rosty.core.model.wa.WaUser
import dev.rosty.core.model.walocal.WaLocalHandleRequest
import dev.rosty.core.model.walocal.WaLocalJidsRequest
import dev.rosty.core.model.walocal.WaLocalOpenRequest
import dev.rosty.core.model.walocal.WaLocalPictureRequest
import dev.rosty.core.model.walocal.WaLocalState
import dev.rosty.core.model.walocal.WaLocalStored
import dev.rosty.core.model.walocal.WaLocalStoredRequest
import dev.rosty.core.model.walocal.WaLocalWaitRequest
import dev.rosty.core.ops.WaLocalOps
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The on-device people link (AD-WA13, `_bmad-output/kotlin-ui/plans/wa-local-people.md`): Contacts' own WhatsApp
 * companion device, which only looks people up, so names and pictures never pass the gateway.
 */
interface LocalPeopleLink {
    /** What the sealed file says (nothing goes to the network); null when it cannot be read (no key, a Rust error). */
    suspend fun stored(): WaLocalStored?

    /** A run that connects on its first request; the caller always [LocalPeopleSession.close]s it. */
    fun session(): LocalPeopleSession
}

/** A [PeopleExecutor] over one `wa_local.open` .. `wa_local.close` run. */
interface LocalPeopleSession : PeopleExecutor {
    /** The run connected (or tried to): something went to WhatsApp. */
    val used: Boolean

    /** Connects without asking anything (keep-alive: WhatsApp drops a companion that stays away for weeks). */
    suspend fun connect(): Outcome<Unit>

    /** Ends the run (the device state is saved). Fine to call twice or without a connection. */
    suspend fun close()
}

/** [LocalPeopleLink] over the `wa_local.*` ops; [key] is the sealing key ([dev.rosty.platform]'s WaLocalKeys). */
class WaLocalPeopleLink(
    private val ops: WaLocalOps,
    private val dir: String,
    private val key: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) : LocalPeopleLink {
    override suspend fun stored(): WaLocalStored? {
        val keyB64 = key() ?: return null
        return when (val out = ops.stored(WaLocalStoredRequest(dir, keyB64))) {
            is Outcome.Ok -> {
                out.value
            }

            is Outcome.Err -> {
                RostyLog.event(TAG, "stored_failed", "kind" to out.error.javaClass.simpleName, "code" to out.error.code)
                null
            }
        }
    }

    override fun session(): LocalPeopleSession = Session()

    private inner class Session : LocalPeopleSession {
        private var opened: Outcome<Long>? = null
        private var handle: Long? = null

        override val used: Boolean get() = opened != null

        override suspend fun connect(): Outcome<Unit> =
            when (val out = connected()) {
                is Outcome.Ok -> Outcome.Ok(Unit)
                is Outcome.Err -> out
            }

        override suspend fun lookupUsers(jids: List<String>): Outcome<List<WaUser>> =
            withHandle { ops.lookup(WaLocalJidsRequest(it, jids)) }

        override suspend fun profiles(jids: List<String>): Outcome<List<WaProfile>> =
            withHandle { ops.profiles(WaLocalJidsRequest(it, jids)) }

        override suspend fun picture(
            jid: String,
            knownId: String?,
        ): Outcome<PictureAnswer> = withHandle { ops.picture(WaLocalPictureRequest(it, jid, knownId)) }

        override suspend fun close() {
            val open = handle ?: return
            handle = null
            ops.close(WaLocalHandleRequest(open))
        }

        private suspend fun <T> withHandle(call: suspend (Long) -> Outcome<T>): Outcome<T> =
            when (val out = connected()) {
                is Outcome.Ok -> call(out.value)
                is Outcome.Err -> out
            }

        private suspend fun connected(): Outcome<Long> = opened ?: open().also { opened = it }

        private suspend fun open(): Outcome<Long> {
            val keyB64 = key() ?: return Outcome.Err(RustError.Auth("no key for the local link", code("sealed")))
            val begun =
                when (val out = ops.open(WaLocalOpenRequest(dir = dir, keyB64 = keyB64, pair = false))) {
                    is Outcome.Ok -> out.value
                    is Outcome.Err -> return out
                }
            handle = begun.handle
            var state = begun.state
            val deadline = clock() + CONNECT_MS
            while (state.state != WaLocalState.CONNECTED) {
                val left = deadline - clock()
                if (state.terminal || state.state == WaLocalState.PAIRING || left <= 0) {
                    RostyLog.event(TAG, "connect_failed", "state" to state.state)
                    return Outcome.Err(stateError(state))
                }
                state =
                    when (val out = ops.waitState(WaLocalWaitRequest(begun.handle, minOf(left, WAIT_MS)))) {
                        is Outcome.Ok -> out.value
                        is Outcome.Err -> return out
                    }
            }
            RostyLog.event(TAG, "connected")
            return Outcome.Ok(begun.handle)
        }

        /** A run that did not connect, worded like the gateway's errors so the runner's `failure` maps it. */
        private fun stateError(state: WaLocalState): RustError =
            when (state.state) {
                WaLocalState.LOGGED_OUT -> {
                    RustError.Auth("the local link was removed in WhatsApp", code("logged_out"))
                }

                WaLocalState.BANNED -> {
                    val retry = ((state.untilMs ?: 0) - clock()).coerceAtLeast(0)
                    RustError.Invalid(
                        "WhatsApp blocked the local link for a while",
                        JsonObject(
                            mapOf(
                                "code" to JsonPrimitive("rate_limited"),
                                "source" to JsonPrimitive("whatsapp"),
                                "retry_after_ms" to JsonPrimitive(retry),
                            ),
                        ),
                    )
                }

                else -> {
                    RustError.Invalid("the local link is not connected (${state.state})", code("not_connected"))
                }
            }
    }

    private fun code(code: String) = JsonObject(mapOf("code" to JsonPrimitive(code)))

    companion object {
        private const val TAG = "wa_local"

        /** How long a run may take to connect. */
        const val CONNECT_MS = 45_000L

        /** One `wa_local.wait` call (the op's own bound is 30 s). */
        private const val WAIT_MS = 10_000L
    }
}
