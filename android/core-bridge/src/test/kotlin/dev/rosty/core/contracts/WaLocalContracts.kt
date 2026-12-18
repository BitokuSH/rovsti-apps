package dev.rosty.core.contracts

import dev.rosty.core.model.core.ErrEnvelope
import dev.rosty.core.model.core.OkEnvelope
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
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

/**
 * Fixture stem to model for `wa_local.*`. The fixtures run without WhatsApp, so the main cases of the ops that need
 * an open run are their errors (`not_linked`, `not_open`).
 */
object WaLocalContracts : ContractModels {
    override val models: Map<String, KSerializer<*>> =
        buildMap {
            op<WaLocalStoredRequest, WaLocalStored>("wa_local.stored", err = listOf("bad_key"))
            op<WaLocalOpenRequest, WaLocalOpenAnswer>("wa_local.open", mainIsError = true)
            op<WaLocalWaitRequest, WaLocalState>("wa_local.wait", mainIsError = true)
            op<WaLocalJidsRequest, List<WaUser>>("wa_local.lookup", mainIsError = true)
            op<WaLocalJidsRequest, List<WaProfile>>("wa_local.profiles", mainIsError = true)
            op<WaLocalPictureRequest, PictureAnswer>("wa_local.picture", mainIsError = true)
            op<WaLocalHandleRequest, WaLocalClosed>("wa_local.close")
            op<WaLocalUnlinkRequest, WaLocalUnlinked>("wa_local.unlink")
        }

    private inline fun <reified Req, reified Ans> MutableMap<String, KSerializer<*>>.op(
        op: String,
        err: List<String> = emptyList(),
        mainIsError: Boolean = false,
    ) {
        put("$op.request", serializer<Req>())
        put("$op.answer", if (mainIsError) ErrEnvelope.serializer() else OkEnvelope.serializer(serializer<Ans>()))
        for (label in err) {
            put("$op.$label.request", serializer<Req>())
            put("$op.$label.answer", ErrEnvelope.serializer())
        }
    }
}
