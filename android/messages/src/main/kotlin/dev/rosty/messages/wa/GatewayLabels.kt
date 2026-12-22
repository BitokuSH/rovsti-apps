package dev.rosty.messages.wa

import dev.rosty.core.model.wa.MediaKind
import dev.rosty.messages.inbox.InboxWords

/**
 * The gateway writes what an attachment without a caption is in English and in brackets ("[Photo]", from
 * `rosty_wa_proto::meta::media_preview`), because it does not know the phone's language. A quote or a notification
 * replaces exactly that label by the app's own word; any other text is what a person wrote and stays.
 */
internal object GatewayLabels {
    private val kinds =
        mapOf(
            "[Photo]" to MediaKind.Image,
            "[Video]" to MediaKind.Video,
            "[Voice message]" to MediaKind.Audio,
            "[Document]" to MediaKind.Document,
            "[Sticker]" to MediaKind.Sticker,
        )

    /** The attachment [text] stands for, or null when it is ordinary text. */
    fun kindOf(text: String): MediaKind? = kinds[text]

    /** [text], or [word] of the attachment it stands for. */
    fun localized(
        text: String,
        word: (MediaKind) -> String,
    ): String = kindOf(text)?.let(word) ?: text

    fun localized(
        text: String,
        words: InboxWords,
    ): String = localized(text) { if (it == MediaKind.Audio) words.voice(null) else words.media(it, null) }
}
