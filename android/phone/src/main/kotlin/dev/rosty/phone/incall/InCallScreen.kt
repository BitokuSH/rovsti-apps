package dev.rosty.phone.incall

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.rosty.core.model.phone.AudioRoute
import dev.rosty.design.chrome.BackdropScope
import dev.rosty.design.controls.CallControlButton
import dev.rosty.design.glass.GlassPreset
import dev.rosty.design.glass.rostyGlass
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.list.Avatar
import dev.rosty.design.list.avatarColor
import dev.rosty.design.media.AnimatedChromeMesh
import dev.rosty.design.media.CallAura
import dev.rosty.design.media.CallBackdrop
import dev.rosty.design.media.CallPhotoState
import dev.rosty.design.media.rememberCallAuraPalette
import dev.rosty.design.media.rememberCallPhotoState
import dev.rosty.design.overlay.AnchorHolder
import dev.rosty.design.overlay.captureAnchor
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Spacing
import dev.rosty.design.transition.isTransitionActive
import dev.rosty.design.transition.rostySharedBounds
import dev.rosty.phone.DECLINE_RED
import dev.rosty.phone.InCallMetrics
import dev.rosty.phone.call.OnAura
import dev.rosty.phone.call.OnAuraSecondary
import dev.rosty.phone.incoming.AuraMode
import dev.rosty.phone.incoming.AvatarKey
import dev.rosty.phone.incoming.CallNameText
import dev.rosty.phone.wa.WaAudioLabel
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/** The nodes the tests and the accessibility checks find. */
object InCallTags {
    const val Screen = "incall-screen"
    const val Aura = "incall-aura"
    const val Avatar = "incall-avatar"
    const val Name = "incall-name"
    const val Number = "incall-number"
    const val Status = "incall-status"
    const val WaAudio = "incall-wa-audio"
    const val WaPresence = "incall-wa-presence"
    const val Timer = "incall-timer"
    const val Sim = "incall-sim"
    const val Collapse = "incall-collapse"
    const val Record = "incall-record"
    const val RecordTime = "incall-record-time"
    const val Mute = "incall-mute"
    const val Keypad = "incall-keypad"
    const val Audio = "incall-audio"
    const val AddCall = "incall-add-call"
    const val Hold = "incall-hold"
    const val Note = "incall-note"
    const val End = "incall-end"
    const val Digits = "incall-digits"
    const val Paste = "incall-paste"
    const val Remembered = "incall-remembered"
    const val Hide = "incall-hide"
    const val RouteList = "incall-route-list"
    const val Mini = "incall-mini"
    const val MiniEnd = "incall-mini-end"

    fun key(c: Char) = "incall-key-$c"

    fun route(id: String) = "incall-route-$id"
}

/** Counts the recompositions of [InCallContent] and of the timer text (the tests prove the timer is alone). */
internal object InCallProbe {
    val content = AtomicInteger()
    val timer = AtomicInteger()
}

/**
 * The timer text for [call], one string per second: the core writes it ([format]), `produceState` ticks it on the frame
 * of each second boundary. It is a [State] so only the text that reads it recomposes (see [TimerText]).
 */
@Composable
fun rememberCallTimer(
    call: InCallCall?,
    now: () -> Long,
    format: suspend (Long) -> String,
): State<String> {
    val latestNow by rememberUpdatedState(now)
    val latestFormat by rememberUpdatedState(format)
    val live = call != null && call.connectTimeMs > 0 && call.phase != CallPhase.Ended
    return produceState("", call?.callId, call?.connectTimeMs, live) {
        val connect = call?.connectTimeMs ?: 0L
        if (!live) {
            value = ""
            return@produceState
        }
        while (true) {
            val ms = (latestNow() - connect).coerceAtLeast(0)
            value = latestFormat(ms / MS_PER_S)
            delay(MS_PER_S - ms % MS_PER_S)
        }
    }
}

/** The one text that changes every second. It reads [timer] itself, so a tick recomposes this and nothing else. */
@Composable
internal fun TimerText(
    timer: State<String>,
    modifier: Modifier = Modifier,
) {
    SideEffect { InCallProbe.timer.incrementAndGet() }
    RostyText(
        timer.value,
        modifier = modifier,
        style = RostyTheme.type.title2.copy(fontFeatureSettings = "tnum"),
        color = OnAura,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}

/**
 * The In-Call screen of one call: the aura of the contact's colour, the avatar that flew in from Incoming, the name and
 * the timer, then either the 3 x 2 grid of controls or the tone keypad, and the End button.
 */
@Composable
fun InCallContent(
    ui: InCallUi,
    strings: InCallStrings,
    timer: State<String>,
    onAction: (InCallAction) -> Unit,
    onAudio: (Rect) -> Unit,
    onTimerMenu: (Rect) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    aura: AuraMode = AuraMode(),
    /** The caller's photo model (a contacts URI); null shows the aura alone. */
    photo: Any? = null,
    /** A touch and hold on End with two calls or a conference: the "End all" menu. */
    onEndMenu: (Rect) -> Unit = {},
    /** The Record button; null hides it (recording is off, or this call cannot be recorded). */
    record: RecordUi? = null,
    recordTimer: State<String> = NoTime,
    onRecord: (Int) -> Unit = {},
) {
    SideEffect { InCallProbe.content.incrementAndGet() }
    val call = ui.call
    val transition by rememberUpdatedState(isTransitionActive())
    val seed = call?.let { avatarColor(it.avatarKey) } ?: Color.Black
    val palette = rememberCallAuraPalette(if (call != null) seed.toArgb() else null)
    val photoState = rememberCallPhotoState()
    // The aura, the mesh and the photo are recorded into this screen's own backdrop; the frosted discs (chrome) sample it.
    BackdropScope(
        modifier =
            modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag(InCallTags.Screen)
                .semantics { liveRegion = LiveRegionMode.Polite },
        baseBg = Color.Black,
        chrome = {
            if (call != null) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                        .padding(horizontal = InCallMetrics.SidePad),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TopRow(ui, strings, record, recordTimer, onRecord, onAction, onCollapse)
                    if (ui.keypad.open) {
                        KeypadHeader(ui, call, strings, onAction, Modifier.weight(1f))
                    } else {
                        CallerBlock(ui, call, strings, timer, photoState, onAction, onTimerMenu, Modifier.weight(1f))
                    }
                    if (ui.keypad.open) {
                        TonePanel(ui, strings, onAction)
                    } else {
                        ControlGrid(ui, strings, onAction, onAudio)
                    }
                    Spacer(Modifier.height(InCallMetrics.EndTop))
                    EndButton(ui, strings, onAction, onEndMenu)
                    Spacer(Modifier.height(InCallMetrics.BottomPad))
                }
            }
        },
    ) {
        CallAura(
            palette = palette,
            modifier = Modifier.testTag(InCallTags.Aura),
            // Still under the tone keypad: a dozen glass keys over a moving wash would be redrawn on every frame.
            running = aura.running && !ui.held && !ui.keypad.open,
            paused = { transition },
            fixedPhase = aura.phase,
        )
        AnimatedChromeMesh(
            modifier = Modifier.fillMaxWidth().height(InCallMetrics.MeshHeight),
            paused = { transition },
            primaryColor = seed,
            secondaryColor = Color(INDIGO),
            alpha = MESH_ALPHA,
            fixedPhase = aura.phase,
        )
        // The photo fades in over the aura once it has loaded; the first frame is the aura.
        CallBackdrop(photo = photo, state = photoState, cacheKey = call?.contactId?.toString())
    }
}

private val NoTime: State<String> = mutableStateOf("")

/**
 * The collapse button and, at the end, Record; with a second call the Held card fills the space between them (the row's
 * height never changes).
 */
@Composable
private fun TopRow(
    ui: InCallUi,
    strings: InCallStrings,
    record: RecordUi?,
    recordTimer: State<String>,
    onRecord: (Int) -> Unit,
    onAction: (InCallAction) -> Unit,
    onCollapse: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        CallControlButton(
            onClick = onCollapse,
            size = InCallMetrics.TopBar,
            touchTarget = Spacing.gutter * 3,
            debugTag = "call.collapse",
            modifier =
                Modifier
                    .testTag(InCallTags.Collapse)
                    .semantics(mergeDescendants = true) { contentDescription = strings.collapse },
        ) { glyph ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RostyIcon(
                    RostyIcons.Back,
                    null,
                    modifier = Modifier.rotate(CHEVRON_DOWN),
                    tint = glyph,
                    size = InCallMetrics.TopIcon,
                )
            }
        }
        ui.multi.held?.let { held ->
            HeldCard(
                held,
                strings,
                enabled = ui.multi.swap.enabled,
                onSwap = { onAction(InCallAction.Swap) },
                modifier = Modifier.weight(1f),
            )
        }
        if (record != null && ui.live) {
            if (ui.multi.held == null) Spacer(Modifier.weight(1f))
            RecordButton(
                record,
                strings,
                recordTimer,
                compact = ui.multi.held != null,
                onClick = { onRecord(record.callId) },
            )
        }
    }
}

@Composable
private fun CallerBlock(
    ui: InCallUi,
    call: InCallCall,
    strings: InCallStrings,
    timer: State<String>,
    photoState: CallPhotoState,
    onAction: (InCallAction) -> Unit,
    onTimerMenu: (Rect) -> Unit,
    modifier: Modifier,
) {
    val anchor = remember { AnchorHolder() }
    val swap = rememberSwapProgress(call.callId, ui.multi.twoCalls)
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(InCallMetrics.LabelTop))
        Identity(ui, call, strings, photoState, onAction, Modifier.swapCross(swap))
        Spacer(Modifier.height(InCallMetrics.NameGap))
        StatusLine(ui, call, strings, timer, anchor, onTimerMenu)
        if (ui.multi.conference) {
            Spacer(Modifier.height(InCallMetrics.NameGap * 2))
            val count = ui.multi.participants.size
            PeoplePill(
                ui.multi.summary ?: strings.people(count),
                strings,
                onClick = { onAction(InCallAction.OpenConference) },
            )
        }
        call.sim?.let {
            Spacer(Modifier.height(InCallMetrics.NameGap * 2))
            SimPill(it.label, it.colorArgb)
        }
    }
}

/** The avatar (or the conference's avatars), the name, the number and the WhatsApp line: the block a swap carries. */
@Composable
private fun Identity(
    ui: InCallUi,
    call: InCallCall,
    strings: InCallStrings,
    photoState: CallPhotoState,
    onAction: (InCallAction) -> Unit,
    modifier: Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        // The avatar fades out as the photo fades in and is gone once the photo shows; its space stays.
        val avatarGone by photoState.avatarGone
        if (ui.multi.conference) {
            ConferenceAvatars(ui.multi.participants, call.title)
        } else if (avatarGone) {
            Spacer(Modifier.size(InCallMetrics.Avatar))
        } else {
            Avatar(
                name = call.title,
                modifier =
                    Modifier
                        .testTag(InCallTags.Avatar)
                        .rostySharedBounds(AvatarKey)
                        .graphicsLayer { alpha = 1f - photoState.alpha.value },
                size = InCallMetrics.Avatar,
                colorKey = call.avatarKey,
                onAura = true,
            )
        }
        Spacer(Modifier.height(InCallMetrics.AvatarGap))
        // Touch and hold on the name block copies the number (U17).
        Column(
            Modifier
                .pointerInput(call.number) { detectTapGestures(onLongPress = { onAction(InCallAction.CopyNumber) }) }
                .semantics {
                    onLongClick(label = strings.copyNumber) {
                        onAction(InCallAction.CopyNumber)
                        true
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CallNameText(
                call.title,
                modifier = Modifier.fillMaxWidth().testTag(InCallTags.Name).semantics { heading() },
                color = OnAura,
            )
            call.subtitle?.let {
                Spacer(Modifier.height(InCallMetrics.NameGap))
                RostyText(
                    it,
                    modifier = Modifier.testTag(InCallTags.Number),
                    style = RostyTheme.type.body,
                    color = OnAuraSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (call.whatsapp) {
            Spacer(Modifier.height(InCallMetrics.NameGap))
            WaAudioLabel(strings.waAudio, OnAuraSecondary, Modifier.testTag(InCallTags.WaAudio))
            strings.waPresence(ui.waPresence, ui.waPresenceNowMs)?.let {
                Spacer(Modifier.height(InCallMetrics.NameGap))
                RostyText(
                    it,
                    modifier = Modifier.testTag(InCallTags.WaPresence),
                    style = RostyTheme.type.footnote,
                    color = OnAuraSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * With the tone keypad open (F23) the header shrinks to a compact block at the top: the name on one Light 22 sp line and
 * the digits sent so far in their own row under it, 8 dp apart. No fixed heights: the rows size to their text, and the
 * block eases to its new size with the standard spring.
 */
@Composable
private fun KeypadHeader(
    ui: InCallUi,
    call: InCallCall,
    strings: InCallStrings,
    onAction: (InCallAction) -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier.fillMaxWidth().animateContentSize(spring(dampingRatio = 0.85f, stiffness = 400f)),
        verticalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CallNameText(
            call.title,
            modifier = Modifier.fillMaxWidth().testTag(InCallTags.Name).semantics { heading() },
            color = OnAura,
            compact = true,
        )
        DigitLine(ui.keypad.digits, strings) { onAction(InCallAction.CopyDigits) }
    }
}

/** Calling... / the running timer / On hold / the ended summary. A tap on the timer opens its menu (U37). */
@Composable
private fun StatusLine(
    ui: InCallUi,
    call: InCallCall,
    strings: InCallStrings,
    timer: State<String>,
    anchor: AnchorHolder,
    onTimerMenu: (Rect) -> Unit,
) {
    val ended = ui.ended
    when {
        ended != null -> {
            RostyText(
                strings.summary(call.title, ended, named = call.title != call.number),
                modifier = Modifier.testTag(InCallTags.Status),
                style = RostyTheme.type.title3,
                color = OnAura,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }

        call.phase == CallPhase.Holding -> {
            RostyText(
                strings.held,
                modifier = Modifier.testTag(InCallTags.Status),
                style = RostyTheme.type.title3,
                color = OnAura,
                maxLines = 1,
            )
        }

        call.connectTimeMs <= 0 -> {
            RostyText(
                strings.calling,
                modifier = Modifier.testTag(InCallTags.Status),
                style = RostyTheme.type.title3,
                color = OnAuraSecondary,
                maxLines = 1,
            )
        }

        else -> {
            Box(
                Modifier
                    .captureAnchor(anchor)
                    .testTag(InCallTags.Timer)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onTimerMenu(anchor.rect) }
                    .padding(horizontal = Spacing.m, vertical = Spacing.xs),
            ) {
                TimerText(timer)
            }
        }
    }
}

/** The SIM the call runs on: a coloured dot and its short label. Only drawn with two or more SIMs. */
@Composable
private fun SimPill(
    label: String,
    colorArgb: Int,
) {
    Row(
        Modifier
            .testTag(InCallTags.Sim)
            .height(InCallMetrics.ChipHeight)
            .rostyGlass(GlassPreset.CallControl, CircleShape, "call.sim")
            .padding(horizontal = InCallMetrics.ChipPadX)
            .semantics(mergeDescendants = true) { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Box(Modifier.size(InCallMetrics.ChipDot).clip(CircleShape).background(Color(colorArgb)))
        RostyText(label, style = RostyTheme.type.footnote, color = OnAura, maxLines = 1)
    }
}

/** Mute, Keypad, Audio / Add call, Hold, Note: three circles to a row, a caption under each. */
@Composable
private fun ControlGrid(
    ui: InCallUi,
    strings: InCallStrings,
    onAction: (InCallAction) -> Unit,
    onAudio: (Rect) -> Unit,
) {
    val enabled = ui.live
    val wa = ui.whatsapp
    val audioAnchor = remember { AnchorHolder() }
    // On a WhatsApp call the core says what works: Keypad, Hold, Add call and Note are dimmed and answer a tap with a toast.
    val noWa = wa == null
    val unavailable = { onAction(InCallAction.Unavailable) }
    Column(verticalArrangement = Arrangement.spacedBy(InCallMetrics.RowGap)) {
        Row(horizontalArrangement = Arrangement.spacedBy(InCallMetrics.ControlGap)) {
            ControlButton(
                icon = if (ui.muted) RostyIcons.MicSlash else RostyIcons.Mic,
                label = if (ui.muted) strings.unmute else strings.mute,
                tag = InCallTags.Mute,
                active = ui.muted,
                enabled = enabled && (wa?.mute ?: true),
            ) { onAction(InCallAction.ToggleMute) }
            ControlButton(
                icon = RostyIcons.Keypad,
                label = strings.keypad,
                tag = InCallTags.Keypad,
                enabled = enabled && (wa?.keypad ?: true),
                disabledReason = strings.waUnavailable,
                dimmed = !noWa && wa?.keypad != true,
                onDimmedTap = unavailable,
            ) { onAction(InCallAction.ToggleKeypad) }
            ControlButton(
                icon = audioIcon(ui.route),
                label = strings.audio,
                tag = InCallTags.Audio,
                active = ui.route == AudioRoute.Speaker,
                enabled = enabled && (wa?.speaker ?: true),
                anchor = audioAnchor,
            ) { if (ui.routeOpensList) onAudio(audioAnchor.rect) else onAction(InCallAction.ToggleRoute) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(InCallMetrics.ControlGap)) {
            val multi = ui.multi
            // Add call: the core dims it with its reason (two calls, carrier, emergency...); a tap then says why.
            val addReason = if (noWa) multi.addCall.reason else strings.waUnavailable
            ControlButton(
                icon = RostyIcons.Plus,
                label = strings.addCall,
                tag = InCallTags.AddCall,
                enabled = enabled && addReason == null,
                disabledReason = addReason,
                dimmed = addReason != null,
                onDimmedTap = { if (noWa) onAction(InCallAction.Dimmed(addReason.orEmpty())) else unavailable() },
            ) { onAction(InCallAction.OpenAddCall) }
            if (noWa && multi.twoCalls) {
                // Two calls: Hold becomes Swap, and Merge takes the Note slot.
                ControlButton(
                    icon = RostyIcons.Swap,
                    label = strings.swap,
                    tag = MultiCallTags.Swap,
                    enabled = enabled && multi.swap.enabled,
                    disabledReason = multi.swap.reason,
                    dimmed = !multi.swap.enabled,
                    onDimmedTap = { onAction(InCallAction.Dimmed(multi.swap.reason.orEmpty())) },
                ) { onAction(InCallAction.Swap) }
                ControlButton(
                    icon = RostyIcons.Merge,
                    label = strings.merge,
                    tag = MultiCallTags.Merge,
                    enabled = enabled && multi.merge.enabled,
                    disabledReason = multi.merge.reason,
                    dimmed = !multi.merge.enabled,
                    onDimmedTap = { onAction(InCallAction.Dimmed(multi.merge.reason.orEmpty())) },
                ) { onAction(InCallAction.Merge) }
            } else {
                ControlButton(
                    icon = RostyIcons.Pause,
                    label = if (ui.held) strings.resume else strings.hold,
                    tag = InCallTags.Hold,
                    active = ui.held,
                    enabled = enabled && (ui.canHold || ui.held) && (wa?.hold ?: true),
                    disabledReason = strings.waUnavailable,
                    dimmed = !noWa && wa?.hold != true,
                    onDimmedTap = unavailable,
                ) { onAction(InCallAction.ToggleHold) }
                ControlButton(
                    icon = RostyIcons.Pencil,
                    label = if (ui.hasNote) strings.noteSaved else strings.note,
                    tag = InCallTags.Note,
                    active = ui.hasNote,
                    enabled = enabled && ui.call?.number?.isNotBlank() == true && noWa,
                    disabledReason = strings.waUnavailable,
                    dimmed = !noWa,
                    onDimmedTap = unavailable,
                ) { onAction(InCallAction.OpenNote) }
            }
        }
    }
}

internal fun audioIcon(route: AudioRoute): ImageVector =
    when (route) {
        AudioRoute.Speaker -> RostyIcons.Speaker

        AudioRoute.Bluetooth -> RostyIcons.Bluetooth

        AudioRoute.WiredHeadset -> RostyIcons.Headphones

        // Earpiece and speaker share the speaker glyph (iOS); the active state alone tells them apart (F26).
        else -> RostyIcons.Speaker
    }

/**
 * A frosted circle with a caption under it. An [active] control (muted, on hold, speaker on) turns solid white with a
 * dark glyph, as on iOS; a disabled one dims to 45 % and says why to a screen reader.
 */
@Composable
private fun ControlButton(
    icon: ImageVector,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    disabledReason: String? = null,
    anchor: AnchorHolder? = null,
    /** A control the call does not have (WhatsApp): dimmed like a disabled one, but a tap runs [onDimmedTap]. */
    dimmed: Boolean = false,
    onDimmedTap: () -> Unit = {},
    onClick: () -> Unit,
) {
    Column(
        modifier.width(InCallMetrics.Control + Spacing.l),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CallControlButton(
            onClick = if (dimmed) onDimmedTap else onClick,
            enabled = enabled || dimmed,
            active = active,
            dimmed = dimmed,
            size = InCallMetrics.Control,
            debugTag = "call.control",
            modifier =
                Modifier
                    .then(if (anchor != null) Modifier.captureAnchor(anchor) else Modifier)
                    .testTag(tag)
                    .semantics(mergeDescendants = true) {
                        contentDescription = label
                        if (active) stateDescription = label
                        if ((!enabled || dimmed) && disabledReason != null) stateDescription = disabledReason
                    },
        ) { glyph ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RostyIcon(icon, null, tint = glyph, size = InCallMetrics.ControlIcon)
            }
        }
        Spacer(Modifier.height(InCallMetrics.CaptionGap))
        RostyText(
            label,
            style = RostyTheme.type.footnote,
            color = if (enabled && !dimmed) OnAura else OnAuraSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EndButton(
    ui: InCallUi,
    strings: InCallStrings,
    onAction: (InCallAction) -> Unit,
    onEndMenu: (Rect) -> Unit,
) {
    val anchor = remember { AnchorHolder() }
    val several = ui.multi.twoCalls || ui.multi.conference
    CallControlButton(
        onClick = { onAction(InCallAction.End) },
        onLongClick = if (several) ({ onEndMenu(anchor.rect) }) else null,
        enabled = ui.live,
        size = InCallMetrics.End,
        solid = Color(DECLINE_RED),
        modifier =
            Modifier
                .captureAnchor(anchor)
                .testTag(InCallTags.End)
                .semantics(mergeDescendants = true) { contentDescription = strings.end },
    ) { glyph ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            RostyIcon(
                RostyIcons.PhoneFill,
                null,
                modifier = Modifier.rotate(HANG_UP),
                tint = glyph,
                size = InCallMetrics.EndIcon,
            )
        }
    }
}

private const val MS_PER_S = 1000L
private const val CHEVRON_DOWN = -90f
private const val HANG_UP = 135f
private const val INDIGO = 0xFF5E5CE6
private const val MESH_ALPHA = 0.28f
