package dev.rosty.platform.system.permissions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * E3 AC6: the `uses-permission` lines, the HANDOFF `<permission>` declarations and the components it protects are
 * exactly those of the GPUI manifests. The committed `manifest/<app>.permissions.txt` files are also the expected sets
 * for each Kotlin app's merged-manifest test (E4.1, E5.1, E6.1, E7.1).
 */
class HandoffPermissionsTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val apps = listOf("phone", "messages", "contacts", "stops")

    private fun committed(app: String) =
        File("src/test/resources/manifest/$app.permissions.txt").readLines().filter { it.isNotBlank() }

    /** What the Kotlin apps added to the GPUI manifests (the GPUI app is deprecated and no longer changes). */
    private val addedSinceGpui =
        mapOf(
            "phone" to
                listOf(
                    // The call and the trip in the status bar chip and HyperOS's island (LiveUpdate).
                    "uses-permission android.permission.POST_PROMOTED_NOTIFICATIONS",
                    "uses-permission android.permission.FOREGROUND_SERVICE_MICROPHONE",
                    // E5.12: BootReceiver re-arms the call-back reminders; they are exact while this is granted.
                    "uses-permission android.permission.RECEIVE_BOOT_COMPLETED",
                    "uses-permission android.permission.SCHEDULE_EXACT_ALARM",
                    // X.1b: reads Contacts' people provider.
                    "uses-permission dev.rosty.permission.READ_PEOPLE",
                    // People sync v2 S11: the foreground people-sync worker (WorkManager's network check).
                    "uses-permission android.permission.ACCESS_NETWORK_STATE",
                    "uses-permission android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                    // WA-R2: the WhatsApp link shared between Rosty apps, and "Message" handed to Rosty Messages.
                    "uses-permission dev.rosty.permission.WA_LINK",
                    "uses-permission dev.rosty.permission.HANDOFF",
                    // WA vault round 5: androidx.biometric's prompt (plans/wa-vault.md 13.3).
                    "uses-permission android.permission.USE_BIOMETRIC",
                ),
            // E6.1: :design's haptics, Contacts' people provider (X.1) and WorkManager (the WhatsApp outbox, E6.4s).
            "messages" to
                listOf(
                    "uses-permission android.permission.VIBRATE",
                    "uses-permission dev.rosty.permission.READ_PEOPLE",
                    "uses-permission android.permission.FOREGROUND_SERVICE",
                    "uses-permission android.permission.WAKE_LOCK",
                    // WA-R2: the WhatsApp link shared between Rosty apps.
                    "uses-permission dev.rosty.permission.WA_LINK",
                    // E6-WA R3: WhatsApp voice notes recorded in the composer.
                    "uses-permission android.permission.RECORD_AUDIO",
                    // WA vault round 4: androidx.biometric's prompt (plans/wa-vault.md 13.2).
                    "uses-permission android.permission.USE_BIOMETRIC",
                    // E6-WA R5: one fix of my place for WhatsApp "Location" (the GPUI manifest removed them).
                    "uses-permission android.permission.ACCESS_FINE_LOCATION",
                    "uses-permission android.permission.ACCESS_COARSE_LOCATION",
                ),
            // X.1b: the people sync's WorkManager merges these.
            "contacts" to
                listOf(
                    "uses-permission android.permission.ACCESS_NETWORK_STATE",
                    // X.4: the card's Call capsule places the call at once (CallStarter).
                    "uses-permission android.permission.CALL_PHONE",
                    "uses-permission android.permission.FOREGROUND_SERVICE",
                    // People sync v2 S11: the sync runs as a foreground worker.
                    "uses-permission android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                    "uses-permission android.permission.RECEIVE_BOOT_COMPLETED",
                    "uses-permission android.permission.WAKE_LOCK",
                    // WA-R2: the WhatsApp link shared between Rosty apps.
                    "uses-permission dev.rosty.permission.WA_LINK",
                    // WA vault round 5: androidx.biometric's prompt (plans/wa-vault.md 13.3).
                    "uses-permission android.permission.USE_BIOMETRIC",
                ),
            // E7.10 (S10): the offline map area download runs as a dataSync foreground worker.
            // WA vault round 5: androidx.biometric's prompt (plans/wa-vault.md 13.3).
            "stops" to
                listOf(
                    // The call and the trip in the status bar chip and HyperOS's island (LiveUpdate).
                    "uses-permission android.permission.POST_PROMOTED_NOTIFICATIONS",
                    "uses-permission android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                    "uses-permission android.permission.USE_BIOMETRIC",
                    // WA vault round 7a: the link hand-over and the one unlock prompt of the four apps.
                    "uses-permission dev.rosty.permission.WA_LINK",
                ),
        )

    private fun fromManifest(app: String): List<String> {
        val file = File("src/test/resources/gpui-frozen/$app/AndroidManifest.xml")
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                file,
            )
        val all = doc.getElementsByTagName("*")
        val elements = (0 until all.length).map { all.item(it) as Element }

        fun Element.attr(name: String) = getAttributeNS(ns, name)
        val uses =
            elements
                .filter { it.tagName == "uses-permission" }
                .map {
                    "uses-permission ${it.attr(
                        "name",
                    )}"
                }.sorted()
        val declares =
            elements
                .filter { it.tagName == "permission" }
                .map { "declares ${it.attr("name")} ${it.attr("protectionLevel")}" }
                .plus(
                    if (app in
                        listOf("phone", "messages", "contacts")
                    ) {
                        listOf("declares $READ_PEOPLE signature", "declares $WA_LINK signature")
                    } else {
                        // WA vault round 7a: Stops declares the link permission too (not READ_PEOPLE).
                        listOf("declares $WA_LINK signature")
                    },
                ).sorted()
        val protects =
            elements
                .filter { it.attr("permission") == HANDOFF }
                .map { "protects ${it.tagName} ${it.attr("name")} $HANDOFF" }
                .sorted()
        return (uses + addedSinceGpui[app].orEmpty()).sorted() + declares + protects
    }

    @Test fun everyAppManifestEqualsItsCommittedList() {
        for (app in apps) assertEquals(app, committed(app), fromManifest(app))
    }

    @Test fun gpuiforgePermissionsAreAllInTheList() {
        for (app in apps) {
            val json = JSONObject(File("src/test/resources/gpui-frozen/$app/gpuiforge.json").readText())
            val forge = mutableSetOf<String>()

            fun walk(o: Any?) {
                when (o) {
                    is JSONObject -> {
                        o.keys().forEach { k ->
                            if (k ==
                                "permissions"
                            ) {
                                o.getJSONArray(k).let { a ->
                                    for (i in 0 until a.length()) {
                                        forge +=
                                            a.getString(i)
                                    }
                                }
                            } else {
                                walk(o.get(k))
                            }
                        }
                    }

                    is org.json.JSONArray -> {
                        for (i in 0 until o.length()) walk(o.get(i))
                    }
                }
            }
            walk(json)
            assertTrue("$app: gpuiforge.json declares no permissions", forge.isNotEmpty())
            val lines = committed(app).toSet()
            assertEquals(app, emptySet<String>(), forge.map { "uses-permission $it" }.toSet() - lines)
        }
    }

    @Test fun handoffIsDeclaredByContactsMessagesAndPhoneOnly() {
        val declaring = apps.filter { app -> committed(app).any { it.startsWith("declares $HANDOFF ") } }
        assertEquals(
            listOf("phone", "messages", "contacts"),
            declaring.sortedBy {
                listOf("phone", "messages", "contacts").indexOf(it)
            },
        )
        assertTrue(committed("stops").none { it.contains(HANDOFF) })
    }

    @Test fun handoffIsASignaturePermissionAndTheKotlinConstantMatches() {
        assertEquals(HANDOFF, dev.rosty.platform.system.Handoff.PERMISSION)
        for (app in listOf("phone", "messages", "contacts")) {
            assertTrue(
                app,
                "declares $HANDOFF signature" in committed(app),
            )
        }
    }

    @Test fun phoneAndMessagesProtectTheirWaHandoffAlias() {
        for (app in listOf("phone", "messages")) {
            assertTrue(
                app,
                "protects activity-alias ${dev.rosty.platform.system.Handoff.ALIAS_SUFFIX} $HANDOFF" in committed(app),
            )
        }
        // Contacts hands off but receives nothing; Stops does neither.
        assertTrue(committed("contacts").none { it.startsWith("protects ") })
        assertTrue("uses-permission $HANDOFF" in committed("contacts"))
    }

    private companion object {
        const val HANDOFF = "dev.rosty.permission.HANDOFF"
        const val READ_PEOPLE = "dev.rosty.permission.READ_PEOPLE"
        const val WA_LINK = "dev.rosty.permission.WA_LINK"
    }
}
