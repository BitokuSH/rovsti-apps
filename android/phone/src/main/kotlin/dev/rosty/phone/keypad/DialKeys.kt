package dev.rosty.phone.keypad

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import dev.rosty.design.glass.GlassPreset
import dev.rosty.design.glass.isGlassReal
import dev.rosty.design.glass.rostyGlass
import dev.rosty.design.glass.stainedGlass
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.ios.component.IosText
import dev.rosty.design.ios.foundation.LocalIosBackdrop
import dev.rosty.design.press.glassPress
import dev.rosty.design.theme.RostyTheme
import dev.rosty.phone.DELETE_CLEAR_MS
import dev.rosty.phone.DELETE_REPEAT_AFTER_MS
import dev.rosty.phone.DELETE_REPEAT_MS
import dev.rosty.phone.KEY_HOLD_MS
import dev.rosty.phone.KeypadMetrics
import kotlinx.coroutines.withTimeoutOrNull

/** The twelve keys, row by row, with the letters under each (the letters are the keys' own, not translated). */
internal val KeyRows: List<List<Pair<Char, String>>> =
    listOf(
        listOf('1' to "", '2' to "ABC", '3' to "DEF"),
        listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
        listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"),
        listOf('*' to "", '0' to "+", '#' to ""),
    )

/** Test tags of the keypad. */
object KeypadTags {
    const val Root = "keypad"
    const val Field = "dial-field"
    const val Call = "keypad-call"
    const val Delete = "keypad-delete"
    const val AddContact = "keypad-add-contact"
    const val More = "keypad-more"
    const val Suggestions = "keypad-suggestions"

    fun key(c: Char) = "key-$c"

    fun suggestion(index: Int) = "suggestion-$index"
}

/**
 * What a key reports. [down] runs the moment the finger lands (the digit is typed, the tone and the haptic play, as on a
 * hardware keypad); [hold] runs once if the finger stays [KEY_HOLD_MS] (the key's second function) and is null for keys
 * without one.
 */
private fun Modifier.keyGesture(
    down: () -> Unit,
    hold: (() -> Unit)?,
): Modifier =
    pointerInput(hold != null) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            down()
            if (hold == null) {
                waitForUpOrCancellation()
            } else {
                var lifted = false
                withTimeoutOrNull(KEY_HOLD_MS) {
                    waitForUpOrCancellation()
                    lifted = true
                }
                if (!lifted) {
                    hold()
                    waitForUpOrCancellation()
                }
            }
        }
    }

/**
 * What a key is made of: liquid glass where there is something behind it to bend (the Keypad's [KeypadGlow]), and the
 * [flat] iOS key colour elsewhere: inside a sheet, with reduce transparency, on a device without the effect.
 */
@Composable
private fun Modifier.keySurface(
    flat: Color,
    debugTag: String,
): Modifier =
    if (LocalIosBackdrop.current != null && isGlassReal()) {
        rostyGlass(GlassPreset.Button, CircleShape, debugTag)
    } else {
        clip(CircleShape).background(flat)
    }

/** A digit key: a circle with the digit and its letters. Presses only transform it; its size never changes. */
@Composable
internal fun DigitKey(
    char: Char,
    letters: String,
    diameter: Dp,
    showLetters: Boolean,
    voicemail: ImageVector?,
    onDown: (Char) -> Unit,
    onHold: ((Char) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = RostyTheme.colors
    val density = LocalDensity.current
    // The key's text follows its size, not the font scale: a bigger system font must not make the key's digit spill.
    val digitSize: TextUnit = with(density) { (diameter * KeypadMetrics.DigitRatio).toSp() }
    val lettersSize: TextUnit = with(density) { (diameter * KeypadMetrics.LettersRatio).toSp() }
    val describe = if (letters.isEmpty() || !letters[0].isLetter()) char.toString() else "$char $letters"
    Box(
        modifier
            .size(diameter)
            .glassPress()
            .keySurface(
                flat =
                    when {
                        // Inside a glass sheet: a clear wash, so the sheet's own glass shows through the key.
                        isGlassReal() -> colors.labelPrimary.copy(alpha = SHEET_KEY_ALPHA)

                        colors.isDark -> DialColors.KeyDark

                        else -> DialColors.KeyLight
                    },
                debugTag = "keypad.key",
            ).keyGesture({ onDown(char) }, onHold?.let { h -> { h(char) } })
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = describe
                onClick {
                    onDown(char)
                    true
                }
                if (onHold != null) {
                    onLongClick {
                        onHold(char)
                        true
                    }
                }
            }.testTag(KeypadTags.key(char)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val digit =
                RostyTheme.type.title1.copy(
                    fontSize = digitSize,
                    lineHeight = digitSize,
                    textAlign = TextAlign.Center,
                )
            IosText(
                char.toString(),
                color = colors.labelPrimary,
                style = digit.copy(fontWeight = FontWeight.Normal),
            )
            // The 1 looks like every other key: its digit large, the tape where the others have their letters.
            if (showLetters && voicemail != null) {
                // As high as a line of letters, so the digit stands level with its neighbours.
                Box(
                    Modifier.height(with(density) { lettersSize.toDp() }).wrapContentHeight(unbounded = true),
                    contentAlignment = Alignment.Center,
                ) {
                    RostyIcon(voicemail, null, tint = colors.labelSecondary, size = diameter * VOICEMAIL_RATIO)
                }
            } else if (showLetters && letters.isNotEmpty()) {
                IosText(
                    letters,
                    color = colors.labelSecondary,
                    style =
                        RostyTheme.type.caption2.copy(
                            fontSize = lettersSize,
                            lineHeight = lettersSize,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = LETTER_SPACING,
                        ),
                )
            }
        }
    }
}

private const val SHEET_KEY_ALPHA = 0.10f
private const val VOICEMAIL_RATIO = 0.20f
private val LETTER_SPACING =
    androidx.compose.ui.unit
        .TextUnit(1.5f, androidx.compose.ui.unit.TextUnitType.Sp)

/** The green call key. A tap calls; holding it opens the menu (one row per SIM, WhatsApp, Message). */
@Composable
internal fun CallKey(
    diameter: Dp,
    description: String,
    onCall: () -> Unit,
    onMenu: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RostyTheme.colors
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val menu by rememberUpdatedState(onMenu)
    Box(
        modifier
            .size(diameter)
            .onGloballyPositioned { bounds = it.boundsInWindow() }
            .glassPress()
            .stainedGlass(
                if (colors.isDark) DialColors.CallDark else DialColors.CallLight,
                CircleShape,
                "keypad.call",
                outerShadow = true,
            ).pointerInput(onCall) {
                detectTapGestures(onTap = { onCall() }, onLongPress = { menu(bounds) })
            }.semantics {
                role = Role.Button
                contentDescription = description
                onClick {
                    onCall()
                    true
                }
                onLongClick {
                    menu(bounds)
                    true
                }
            }.testTag(KeypadTags.Call),
        contentAlignment = Alignment.Center,
    ) {
        // A filled white handset in both themes, as on iOS (the theme's onAccent is dark in dark mode).
        RostyIcon(RostyIcons.PhoneFill, null, tint = Color.White, size = KeypadMetrics.CallGlyph)
    }
}

/**
 * The delete key: a bare glyph. A tap takes the character before the caret; held, it repeats ([DELETE_REPEAT_MS] after
 * [DELETE_REPEAT_AFTER_MS]) and, if kept down for [DELETE_CLEAR_MS], clears the number (with Undo).
 */
@Composable
internal fun DeleteKey(
    diameter: Dp,
    description: String,
    onDelete: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RostyTheme.colors
    Box(
        modifier
            .size(diameter)
            .glassPress()
            .pointerInput(onDelete, onClear) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onDelete()
                    var elapsed = 0L
                    var wait = DELETE_REPEAT_AFTER_MS
                    while (true) {
                        var lifted = false
                        withTimeoutOrNull(wait) {
                            waitForUpOrCancellation()
                            lifted = true
                        }
                        if (lifted) break
                        elapsed += wait
                        wait = DELETE_REPEAT_MS
                        if (elapsed >= DELETE_CLEAR_MS) {
                            onClear()
                            waitForUpOrCancellation()
                            break
                        }
                        onDelete()
                    }
                }
            }.semantics {
                role = Role.Button
                contentDescription = description
                onClick {
                    onDelete()
                    true
                }
                onLongClick {
                    onClear()
                    true
                }
            }.testTag(KeypadTags.Delete),
        contentAlignment = Alignment.Center,
    ) {
        RostyIcon(
            dev.rosty.design.icons.RostyIcons.Backspace,
            null,
            tint = colors.labelPrimary,
            size = KeypadMetrics.DeleteGlyph,
        )
    }
}

/** Dial pad colours: iOS keypad keys and the call button's system green (light and dark appearances). */
private object DialColors {
    val KeyLight = Color(0xFFE5E5EA)
    val KeyDark = Color(0xFF333336)
    val CallLight = Color(0xFF34C759)
    val CallDark = Color(0xFF30D158)
}
