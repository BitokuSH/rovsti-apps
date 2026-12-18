package dev.rosty.people.sync

import dev.rosty.core.Outcome
import dev.rosty.core.model.wa.PictureAnswer
import dev.rosty.core.model.wa.PictureBody
import dev.rosty.core.model.wa.WaProfile
import dev.rosty.core.model.wa.WaUser
import dev.rosty.core.ops.WaGateway

/**
 * Who answers the people sync's v2 steps (`lookup`, `profiles`, `picture`): the gateway ([GatewayExecutor]) or the
 * on-device link ([LocalPeopleSession]). Both answer the same shapes, so the planner does not know which one ran.
 */
interface PeopleExecutor {
    suspend fun lookupUsers(jids: List<String>): Outcome<List<WaUser>>

    suspend fun profiles(jids: List<String>): Outcome<List<WaProfile>>

    /** The full picture (S12); [knownId] lets the answer be `unchanged`. */
    suspend fun picture(
        jid: String,
        knownId: String?,
    ): Outcome<PictureAnswer>
}

/** [PeopleExecutor] over the gateway's routes. */
class GatewayExecutor(
    private val gateway: WaGateway,
) : PeopleExecutor {
    override suspend fun lookupUsers(jids: List<String>) = gateway.lookupUsers(jids)

    override suspend fun profiles(jids: List<String>) = gateway.profiles(jids)

    override suspend fun picture(
        jid: String,
        knownId: String?,
    ) = gateway.picture(PictureBody(jid, full = true, knownId = knownId))
}
