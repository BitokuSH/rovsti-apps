package dev.rosty.people.sync

/** Who answers the people sync (AD-WA13); stored as these strings in Contacts' settings. */
object PeopleSyncSource {
    /** The user's gateway (the default; also what Phone always uses). */
    const val GATEWAY = "gateway"

    /** Contacts' own on-device link: nothing about people passes the gateway. */
    const val LOCAL = "local"

    /** No people sync. */
    const val OFF = "off"

    val all: List<String> = listOf(GATEWAY, LOCAL, OFF)
}
