package dev.rosty.contacts.people

import android.content.SharedPreferences
import dev.rosty.core.Outcome
import dev.rosty.core.log.RostyLog
import dev.rosty.core.model.qr.QrEncodeRequest
import dev.rosty.core.model.qr.QrMatrix
import dev.rosty.core.model.walocal.WaLocalHandleRequest
import dev.rosty.core.model.walocal.WaLocalOpenRequest
import dev.rosty.core.model.walocal.WaLocalState
import dev.rosty.core.model.walocal.WaLocalStored
import dev.rosty.core.model.walocal.WaLocalUnlinkRequest
import dev.rosty.core.model.walocal.WaLocalWaitRequest
import dev.rosty.core.ops.QrOps
import dev.rosty.core.ops.WaLocalOps
import dev.rosty.people.sync.LocalPeopleLink
import dev.rosty.people.sync.LocalPeopleSession
import dev.rosty.people.sync.PeopleSyncSource
import dev.rosty.people.sync.WaLocalPeopleLink
import dev.rosty.platform.wa.local.WaLocalKeySource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The link flow of the "Names and Photos From" page. */
sealed interface LocalLinkStep {
    /** Nothing under way. */
    data object Idle : LocalLinkStep

    /** Opening the connection, before WhatsApp sends the first code. */
    data object Starting : LocalLinkStep

    /** Waiting for the user: scan [qr] in WhatsApp > Linked devices, or enter [code] there ("Link with phone number"). */
    data class Pairing(
        val qr: QrMatrix?,
        val code: String?,
    ) : LocalLinkStep

    /** Ended without a link; [reason] is a `WaLocalState` state (`logged_out`, `banned`, `failed`) or `error`. */
    data class Failed(
        val reason: String,
    ) : LocalLinkStep

    /** Telling WhatsApp to remove the device. */
    data object Unlinking : LocalLinkStep
}

/** What the page shows. */
data class LocalPeopleUi(
    /** A [PeopleSyncSource]. */
    val source: String = PeopleSyncSource.GATEWAY,
    /** The on-device link, null while unknown or when there is none. */
    val stored: WaLocalStored? = null,
    val step: LocalLinkStep = LocalLinkStep.Idle,
)

/**
 * Contacts' on-device people link (AD-WA13, `_bmad-output/kotlin-ui/plans/wa-local-people.md`): the source setting
 * ([PeopleSyncSource], in [prefs]), the link and unlink flows of the settings page, and the [LocalPeopleLink] the
 * people sync runner uses. Every Rust call waits for [ready] (`Rust.init`).
 */
class LocalPeople(
    private val ops: WaLocalOps,
    private val qr: QrOps,
    private val dir: String,
    private val keys: WaLocalKeySource,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val ready: suspend () -> Unit,
    /** A link just finished, or the source changed: the sync starts a run with the new source. */
    private val onSourceChanged: (String) -> Unit = {},
    /** Before an unlink: the sync stops, so its run does not hold the device. */
    private val beforeUnlink: suspend () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) : LocalPeopleLink {
    private val link = WaLocalPeopleLink(ops, dir, keys::keyB64, clock)
    private val sourceFlow = MutableStateFlow(readSource())
    private val linkedFlow = MutableStateFlow(false)
    private val state = MutableStateFlow(LocalPeopleUi(source = sourceFlow.value))

    @Volatile private var flow: Job? = null

    /** The chosen [PeopleSyncSource]. */
    val source: StateFlow<String> = sourceFlow.asStateFlow()

    /** An on-device link is stored. */
    val linked: StateFlow<Boolean> = linkedFlow.asStateFlow()

    val ui: StateFlow<LocalPeopleUi> = state.asStateFlow()

    override suspend fun stored(): WaLocalStored? {
        ready()
        return link.stored().also(::remember)
    }

    override fun session(): LocalPeopleSession = link.session()

    /** Re-reads the stored link (the page opens). */
    fun refresh() {
        scope.launch { stored() }
    }

    fun setSource(source: String) {
        if (source !in PeopleSyncSource.all || source == sourceFlow.value) return
        prefs.edit().putString(KEY_SOURCE, source).apply()
        sourceFlow.value = source
        state.update { it.copy(source = source) }
        RostyLog.event(TAG, "source", "source" to source)
        onSourceChanged(source)
    }

    /** Links this phone: a QR code, or with [phone] (any format; digits are kept) a code to enter in WhatsApp. */
    fun link(phone: String? = null) {
        flow?.cancel()
        flow =
            scope.launch {
                state.update { it.copy(step = LocalLinkStep.Starting) }
                var handle: Long? = null
                try {
                    ready()
                    val key = keys.keyB64() ?: return@launch fail("error")
                    val pairPhone = phone?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }
                    val begun =
                        when (val out = ops.open(WaLocalOpenRequest(dir, key, pair = true, pairPhone = pairPhone))) {
                            is Outcome.Ok -> out.value
                            is Outcome.Err -> return@launch fail("error")
                        }
                    handle = begun.handle
                    var current = begun.state
                    var shownQr: String? = null
                    var matrix: QrMatrix? = null
                    while (true) {
                        when {
                            current.state == WaLocalState.CONNECTED -> {
                                ops.close(WaLocalHandleRequest(begun.handle))
                                handle = null
                                stored()
                                RostyLog.event(TAG, "linked")
                                state.update { it.copy(step = LocalLinkStep.Idle) }
                                if (sourceFlow.value == PeopleSyncSource.LOCAL) {
                                    onSourceChanged(PeopleSyncSource.LOCAL)
                                } else {
                                    setSource(PeopleSyncSource.LOCAL)
                                }
                                return@launch
                            }

                            current.terminal -> {
                                return@launch fail(current.state)
                            }

                            current.state == WaLocalState.PAIRING -> {
                                if (current.qr != shownQr) {
                                    shownQr = current.qr
                                    matrix = current.qr?.let { encode(it) }
                                }
                                state.update { it.copy(step = LocalLinkStep.Pairing(matrix, current.pairCode)) }
                            }
                        }
                        current =
                            when (val out = ops.waitState(WaLocalWaitRequest(begun.handle, WAIT_MS))) {
                                is Outcome.Ok -> out.value
                                is Outcome.Err -> return@launch fail("error")
                            }
                    }
                } finally {
                    handle?.let { open -> withContext(NonCancellable) { ops.close(WaLocalHandleRequest(open)) } }
                }
            }
    }

    /** Stops a link under way (the page's Cancel, or it closed). */
    fun cancelLink() {
        flow?.cancel()
        flow = null
        state.update { if (it.step is LocalLinkStep.Unlinking) it else it.copy(step = LocalLinkStep.Idle) }
    }

    /**
     * Unlinks this phone: WhatsApp is told when it can be reached (else the device stays in Linked devices until
     * removed there), the sealed file and its key go, and the source falls back to the gateway.
     */
    fun unlink() {
        flow?.cancel()
        flow =
            scope.launch {
                state.update { it.copy(step = LocalLinkStep.Unlinking) }
                try {
                    beforeUnlink()
                    ready()
                    val told = tellWhatsApp()
                    if (!told) ops.unlink(WaLocalUnlinkRequest(dir = dir))
                    keys.forget()
                    RostyLog.event(TAG, "unlinked", "told_whatsapp" to told)
                } finally {
                    withContext(NonCancellable) {
                        linkedFlow.value = false
                        state.update { it.copy(stored = null, step = LocalLinkStep.Idle) }
                        if (sourceFlow.value == PeopleSyncSource.LOCAL) setSource(PeopleSyncSource.GATEWAY)
                    }
                }
            }
    }

    /** Connects the stored device and removes it in WhatsApp; false when it could not connect. */
    private suspend fun tellWhatsApp(): Boolean {
        val key = keys.keyB64() ?: return false
        val begun = (ops.open(WaLocalOpenRequest(dir, key)) as? Outcome.Ok)?.value ?: return false
        var current = begun.state
        val deadline = clock() + UNLINK_CONNECT_MS
        while (current.state != WaLocalState.CONNECTED && !current.terminal && clock() < deadline) {
            current = (ops.waitState(WaLocalWaitRequest(begun.handle, WAIT_MS)) as? Outcome.Ok)?.value ?: break
        }
        val out = ops.unlink(WaLocalUnlinkRequest(handle = begun.handle, dir = dir))
        ops.close(WaLocalHandleRequest(begun.handle))
        return (out as? Outcome.Ok)?.value?.toldWhatsapp == true
    }

    private fun fail(reason: String) {
        RostyLog.event(TAG, "link_failed", "reason" to reason)
        state.update { it.copy(step = LocalLinkStep.Failed(reason)) }
    }

    private suspend fun encode(text: String): QrMatrix? =
        (qr.encode(QrEncodeRequest(text)) as? Outcome.Ok)?.value?.let(QrMatrix::fromAnswer)

    private fun remember(stored: WaLocalStored?) {
        val linked = stored?.linked == true
        linkedFlow.value = linked
        state.update { it.copy(stored = stored?.takeIf { linked }) }
    }

    private fun readSource(): String =
        prefs.getString(KEY_SOURCE, null)?.takeIf { it in PeopleSyncSource.all } ?: PeopleSyncSource.GATEWAY

    companion object {
        /** The prefs file of the source setting. */
        const val PREFS = "people-source"
        private const val KEY_SOURCE = "source"
        private const val TAG = "wa_local"
        private const val WAIT_MS = 25_000L
        private const val UNLINK_CONNECT_MS = 20_000L
    }
}
