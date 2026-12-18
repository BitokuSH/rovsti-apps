package dev.rosty.core.ops

import dev.rosty.core.NativeRustCore
import dev.rosty.core.Outcome
import dev.rosty.core.RustCore
import dev.rosty.core.call
import dev.rosty.core.model.wa.PictureAnswer
import dev.rosty.core.model.wa.WaProfile
import dev.rosty.core.model.wa.WaUser
import dev.rosty.core.model.walocal.WaLocalClosed
import dev.rosty.core.model.walocal.WaLocalHandleRequest
import dev.rosty.core.model.walocal.WaLocalJidsRequest
import dev.rosty.core.model.walocal.WaLocalOpenAnswer
import dev.rosty.core.model.walocal.WaLocalOpenRequest
import dev.rosty.core.model.walocal.WaLocalPictureRequest
import dev.rosty.core.model.walocal.WaLocalState
import dev.rosty.core.model.walocal.WaLocalStored
import dev.rosty.core.model.walocal.WaLocalStoredRequest
import dev.rosty.core.model.walocal.WaLocalUnlinkRequest
import dev.rosty.core.model.walocal.WaLocalUnlinked
import dev.rosty.core.model.walocal.WaLocalWaitRequest
import kotlinx.serialization.builtins.ListSerializer

/**
 * The on-device people link (AD-WA13): Contacts' own WhatsApp companion device, used only to look people up. A run
 * ([open] .. [close]) holds a live WhatsApp connection; [lookup], [profiles] and [picture] answer the same shapes as
 * the gateway's routes, so the people sync planner needs no change.
 */
interface WaLocalOps {
    suspend fun stored(req: WaLocalStoredRequest): Outcome<WaLocalStored>

    suspend fun open(req: WaLocalOpenRequest): Outcome<WaLocalOpenAnswer>

    suspend fun waitState(req: WaLocalWaitRequest): Outcome<WaLocalState>

    suspend fun lookup(req: WaLocalJidsRequest): Outcome<List<WaUser>>

    suspend fun profiles(req: WaLocalJidsRequest): Outcome<List<WaProfile>>

    suspend fun picture(req: WaLocalPictureRequest): Outcome<PictureAnswer>

    suspend fun close(req: WaLocalHandleRequest): Outcome<WaLocalClosed>

    suspend fun unlink(req: WaLocalUnlinkRequest): Outcome<WaLocalUnlinked>

    companion object {
        /** The Rust op behind each method. */
        val ops: List<String> =
            listOf(
                "wa_local.stored",
                "wa_local.open",
                "wa_local.wait",
                "wa_local.lookup",
                "wa_local.profiles",
                "wa_local.picture",
                "wa_local.close",
                "wa_local.unlink",
            )
    }
}

/** [WaLocalOps] over a [RustCore]. */
class NativeWaLocalOps(
    private val core: RustCore = NativeRustCore(),
) : WaLocalOps {
    override suspend fun stored(req: WaLocalStoredRequest) =
        core.call("wa_local.stored", req, WaLocalStoredRequest.serializer(), WaLocalStored.serializer())

    override suspend fun open(req: WaLocalOpenRequest) =
        core.call("wa_local.open", req, WaLocalOpenRequest.serializer(), WaLocalOpenAnswer.serializer())

    override suspend fun waitState(req: WaLocalWaitRequest) =
        core.call("wa_local.wait", req, WaLocalWaitRequest.serializer(), WaLocalState.serializer())

    override suspend fun lookup(req: WaLocalJidsRequest) =
        core.call("wa_local.lookup", req, WaLocalJidsRequest.serializer(), ListSerializer(WaUser.serializer()))

    override suspend fun profiles(req: WaLocalJidsRequest) =
        core.call("wa_local.profiles", req, WaLocalJidsRequest.serializer(), ListSerializer(WaProfile.serializer()))

    override suspend fun picture(req: WaLocalPictureRequest) =
        core.call("wa_local.picture", req, WaLocalPictureRequest.serializer(), PictureAnswer.serializer())

    override suspend fun close(req: WaLocalHandleRequest) =
        core.call("wa_local.close", req, WaLocalHandleRequest.serializer(), WaLocalClosed.serializer())

    override suspend fun unlink(req: WaLocalUnlinkRequest) =
        core.call("wa_local.unlink", req, WaLocalUnlinkRequest.serializer(), WaLocalUnlinked.serializer())
}
