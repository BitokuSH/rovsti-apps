package dev.rosty.phone.data

import dev.rosty.core.model.phone.CallLogEntry
import dev.rosty.core.model.phone.ExtraCall
import dev.rosty.core.model.phone.NumberKind
import dev.rosty.core.model.wa.CallSummary
import dev.rosty.platform.identity.CallerIds

/**
 * Names at display time (F29): the call log caches the name a dialer saw at call time, and nothing refreshes it while
 * Rosty is the default dialer, so the cache is stale or empty for most rows. Every row is matched to the current
 * contacts through [CallerIds]; a number no contact owns keeps the cached name, else gets the WhatsApp name. Before the
 * resolver can answer (contacts still loading) the names of the last run ([remembered], by raw number) stand in; without
 * them the entries stay as the log wrote them.
 */
suspend fun CallerIds.liveEntries(
    entries: List<CallLogEntry>,
    remembered: Map<String, String> = emptyMap(),
): List<CallLogEntry> {
    if (entries.isEmpty()) return entries
    learnKinds(entries.map { it.numberRaw }.distinct())
    if (!ready) {
        return entries.map { e ->
            when {
                kindOf(e.numberRaw) != NumberKind.Normal -> e.shownAsDialled()
                else -> remembered[e.numberRaw.trim()]?.ifEmpty { null }?.let { e.copy(cachedName = it) } ?: e
            }
        }
    }
    val found = resolve(entries.map { it.numberRaw })
    return entries.map { e ->
        val who = found[e.numberRaw.trim()]
        when {
            // A short code or an emergency number shows as dialled: no contact, no name the dialer cached (X.4.3a).
            kindOf(e.numberRaw) != NumberKind.Normal -> e.shownAsDialled()

            who?.contactId != null -> e.copy(cachedName = who.name ?: e.cachedName, contactId = who.contactId)

            // The log's contact link may point at a deleted or merged contact: the number decides.
            else -> e.copy(contactId = null, cachedName = e.cachedName ?: who?.waPushName?.takeIf { it.isNotBlank() })
        }
    }
}

private fun CallLogEntry.shownAsDialled() = copy(cachedName = null, contactId = null)

/** The WhatsApp calls Recents merges in, named by the contact that owns the number before the WhatsApp name (F28). */
suspend fun CallerIds.liveExtras(extras: List<ExtraCall>): List<ExtraCall> {
    if (extras.isEmpty()) return extras
    learnKinds(extras.map { it.numberRaw }.distinct())
    if (!ready) return extras
    val found = resolve(extras.map { it.numberRaw })
    return extras.map { x ->
        if (kindOf(x.numberRaw) != NumberKind.Normal) {
            x.copy(label = null)
        } else {
            found[x.numberRaw.trim()]?.name?.let { x.copy(label = it) } ?: x
        }
    }
}

/**
 * The gateway's WhatsApp calls with [CallSummary.peerName] set to the contact that owns the caller's number (F28):
 * the phone JID's number, then the contact, else the WhatsApp push name the gateway sent, else nothing (the screens
 * show the formatted number). A `@lid` peer is looked up by the number the gateway sent next to it (`peer_alt`); one it
 * could not map to a number has none and keeps its name.
 */
suspend fun CallerIds.liveCalls(calls: List<CallSummary>): List<CallSummary> {
    if (calls.isEmpty()) return calls
    val numbers = calls.mapNotNull { RecentsRepository.dialNumber(it) }
    if (numbers.isEmpty()) return calls
    val found = resolve(numbers)
    return calls.map { call ->
        val name = RecentsRepository.dialNumber(call)?.let { found[it]?.name }
        if (name != null && name != call.peerName) call.copy(peerName = name) else call
    }
}
