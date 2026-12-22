package dev.rosty.phone.incall

import android.content.res.Resources
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.rosty.core.model.phone.RowKind
import dev.rosty.core.model.wa.HeaderPresence
import dev.rosty.core.model.wa.HeaderPresenceKind
import dev.rosty.phone.R

/** Every word of the In-Call screen, the route list, the mini pill and the post-call pills, read once per configuration. */
@Immutable
class InCallStrings(
    private val res: Resources,
) {
    val calling: String = res.getString(R.string.incall_status_calling)
    val held: String = res.getString(R.string.incall_status_held)
    val ended: String = res.getString(R.string.incall_status_ended)
    val record: String = res.getString(R.string.rec_button)
    val recordPaused: String = res.getString(R.string.rec_paused)
    val recordSilent: String = res.getString(R.string.rec_no_sound)
    val recordStart: String = res.getString(R.string.rec_start)
    val recordStop: String = res.getString(R.string.rec_stop)
    val collapse: String = res.getString(R.string.incall_collapse)
    val expand: String = res.getString(R.string.incall_expand)
    val mute: String = res.getString(R.string.incall_mute)
    val unmute: String = res.getString(R.string.incall_unmute)
    val keypad: String = res.getString(R.string.incall_keypad)
    val audio: String = res.getString(R.string.incall_audio)
    val addCall: String = res.getString(R.string.incall_add_call)
    val addCallLater: String = res.getString(R.string.incall_add_call_later)
    val hold: String = res.getString(R.string.incall_hold)
    val resume: String = res.getString(R.string.incall_resume)
    val note: String = res.getString(R.string.incall_note)
    val noteSaved: String = res.getString(R.string.incall_note_saved)
    val copyNumber: String = res.getString(R.string.incall_copy_number)
    val end: String = res.getString(R.string.incall_end)
    val hideKeypad: String = res.getString(R.string.incall_hide_keypad)
    val stopTones: String = res.getString(R.string.incall_tones_stop)
    val digitsHint: String = res.getString(R.string.incall_digits_hint)
    val routeTitle: String = res.getString(R.string.incall_route_title)
    val routeSelected: String = res.getString(R.string.incall_route_selected)
    val routeUnavailable: String = res.getString(R.string.incall_route_unavailable)
    val timerCopy: String = res.getString(R.string.incall_timer_copy)
    val timerShare: String = res.getString(R.string.incall_timer_share)
    val noteTitle: String = res.getString(R.string.incall_note_title)
    val notePlaceholder: String = res.getString(R.string.incall_note_placeholder)
    val noteSave: String = res.getString(R.string.incall_note_save)
    val postCallBlockAction: String = res.getString(R.string.postcall_block_action)
    val postCallUndo: String = res.getString(R.string.postcall_undo)
    val postCallBlockFailed: String = res.getString(R.string.postcall_block_failed)
    val waAudio: String = res.getString(R.string.wa_audio)
    val waUnavailable: String = res.getString(R.string.incall_notice_wa_unavailable)
    val swap: String = res.getString(R.string.incall_swap)
    val merge: String = res.getString(R.string.incall_merge)
    val conference: String = res.getString(R.string.incall_conference)
    val heldCardHint: String = res.getString(R.string.incall_held_card_hint)
    val endAll: String = res.getString(R.string.incall_end_all)
    val confTitle: String = res.getString(R.string.incall_conf_title)
    val confSplit: String = res.getString(R.string.incall_conf_split)
    val confDrop: String = res.getString(R.string.incall_conf_drop)
    val confOpen: String = res.getString(R.string.incall_conf_open)
    val addTitle: String = res.getString(R.string.incall_add_title)
    val addTabKeypad: String = res.getString(R.string.incall_add_tab_keypad)
    val addTabFavorites: String = res.getString(R.string.incall_add_tab_favorites)
    val addTabContacts: String = res.getString(R.string.incall_add_tab_contacts)
    val addNumberHint: String = res.getString(R.string.incall_add_number_hint)
    val addDial: String = res.getString(R.string.incall_add_dial)
    val addNone: String = res.getString(R.string.incall_add_none)
    val addDelete: String = res.getString(R.string.incall_add_delete)
    val postCallAddNote: String = res.getString(R.string.postcall_add_note)

    fun people(count: Int): String = res.getString(R.string.incall_people, count)

    /**
     * E6-WA R5: the presence line under a ringing WhatsApp call. Typing or recording counts as online here; a last
     * seen reads relative to [nowMs] ("5 minutes ago"); nothing known or a hidden last seen shows nothing.
     */
    fun waPresence(
        line: HeaderPresence,
        nowMs: Long,
    ): String? =
        when (line.kind) {
            HeaderPresenceKind.None -> {
                null
            }

            HeaderPresenceKind.LastSeen -> {
                line.atMs?.let {
                    val ago = DateUtils.getRelativeTimeSpanString(it, nowMs, DateUtils.MINUTE_IN_MILLIS).toString()
                    res.getString(R.string.incall_wa_last_seen, ago)
                }
            }

            else -> {
                res.getString(R.string.incall_wa_online)
            }
        }

    fun heldCard(who: String): String = res.getString(R.string.incall_held_card_desc, who)

    fun sendTones(tones: String): String = res.getString(R.string.incall_tones_send, tones)

    fun blockMessage(who: String): String = res.getString(R.string.postcall_block_message, who)

    fun blocked(who: String): String = res.getString(R.string.postcall_blocked, who)

    fun mini(
        name: String,
        status: String,
    ): String = res.getString(R.string.mini_call_title, name, status)

    /** "Call with Anna, 4:32" / "Call ended, 4:32" / "Call with Anna ended" for a call that never connected. */
    fun summary(
        title: String,
        ended: EndedUi,
        named: Boolean,
    ): String =
        when {
            !ended.connected -> res.getString(R.string.incall_summary_not_connected, title)
            named -> res.getString(R.string.incall_summary_with, title, ended.elapsed)
            else -> res.getString(R.string.incall_summary_ended, ended.elapsed)
        }

    fun route(row: RouteRowUi): String =
        row.label.ifBlank {
            when (row.kind) {
                RowKind.Speaker -> res.getString(R.string.incall_route_speaker)
                RowKind.Phone -> res.getString(R.string.incall_route_phone)
                else -> row.kind.name
            }
        }

    fun say(notice: InCallNotice): String =
        res.getString(
            when (notice) {
                InCallNotice.NumberCopied -> R.string.incall_notice_number_copied
                InCallNotice.NoNumber -> R.string.incall_notice_no_number
                InCallNotice.TimerCopied -> R.string.incall_notice_timer_copied
                InCallNotice.TonesCopied -> R.string.incall_notice_tones_copied
                InCallNotice.TonesSent -> R.string.incall_notice_tones_sent
                InCallNotice.NoteSaved -> R.string.incall_notice_note_saved
                InCallNotice.NoteFailed -> R.string.incall_notice_note_failed
                InCallNotice.RouteFailed -> R.string.incall_notice_route_failed
                InCallNotice.CommandFailed -> R.string.incall_notice_command_failed
                InCallNotice.WaUnavailable -> R.string.incall_notice_wa_unavailable
            },
        )

    companion object {
        @Composable
        fun current(): InCallStrings {
            val context = LocalContext.current
            val configuration = LocalConfiguration.current
            return remember(context, configuration) { InCallStrings(context.resources) }
        }
    }
}
