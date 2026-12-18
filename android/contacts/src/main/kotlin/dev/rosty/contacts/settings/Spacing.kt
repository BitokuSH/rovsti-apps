@file:Suppress("ktlint:standard:filename")

package dev.rosty.contacts.settings

import androidx.compose.ui.unit.dp

/** Dimensions of the Contacts settings pages (convention: raw dp only in `Spacing.kt`). */
internal object SettingsMetrics {
    val CheckSlot = 22.dp
    val Gap = 8.dp
    val ValueMax = 150.dp

    /** Space under a footer, so the next group title does not touch it. */
    val AfterFooter = 16.dp

    /** The people sync's progress bar under its status line. */
    val ProgressHeight = 4.dp
    val ProgressGap = 6.dp

    /** The on-device link's pairing block: the QR card and the gaps around it. */
    val QrSide = 240.dp
    val PairingGap = 12.dp
}
