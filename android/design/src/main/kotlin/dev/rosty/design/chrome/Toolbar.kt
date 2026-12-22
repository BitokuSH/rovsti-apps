// Portions ported from glisse (https://github.com/0kzh/glisse), MIT License, Copyright (c) 2026 Kelvin Zhang
// The press fill follows glisse's glass button; the capsule is Convx's IosToolbarGroup
// (Ported from Convx (https://github.com/cosmictaserdev-creator/Convx), GPL-3.0, app/src/main/kotlin/com/convx/music/ui/ios/component/IosNavigationBar.kt);
// the grouping rules are Rosty's own.
package dev.rosty.design.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.rosty.design.R
import dev.rosty.design.controls.rememberPressFill
import dev.rosty.design.icons.RostyIcon
import dev.rosty.design.icons.RostyIcons
import dev.rosty.design.ios.component.IosToolbarGroup
import dev.rosty.design.overlay.ButtonMenuEntry
import dev.rosty.design.overlay.LocalOverlayOrNull
import dev.rosty.design.overlay.MenuItem
import dev.rosty.design.press.scalePress
import dev.rosty.design.theme.RostyText
import dev.rosty.design.theme.RostyTheme
import dev.rosty.design.theme.Sizes
import dev.rosty.design.theme.Spacing
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * One toolbar button. [label] is its accessibility name; [id] becomes the test tag `toolbar-<id>`. With a [menu] the tap
 * opens that menu over the page, anchored to the button (the page does not move), and [onClick] is not called.
 */
@Immutable
class ToolbarAction(
    val id: String,
    val icon: ImageVector,
    val label: String,
    val menu: ImmutableList<MenuItem>? = null,
    val onClick: () -> Unit,
)

/** Most actions shown as buttons; every further action goes to the overflow menu. */
const val MaxToolbarActions = 2

private val IconSize = 20.dp
private const val DISABLED_ALPHA = 0.38f

/**
 * A glass capsule that groups 44 dp buttons: Convx's [IosToolbarGroup] (a 44 dp tall capsule of liquid glass over the app
 * backdrop in a 48 dp layout box, so every button keeps a 48 dp tall touch target).
 */
@Composable
fun ToolbarCapsule(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    IosToolbarGroup(modifier, debugTag = "toolbar.capsule", content = content)
}

/** The gap between two capsules: it splits one group of buttons into two capsules. */
@Composable
fun ToolbarSpacer(modifier: Modifier = Modifier) {
    Spacer(modifier.width(Spacing.s))
}

/**
 * A 44 dp wide, 48 dp tall button for a [ToolbarCapsule]: no surface of its own (the capsule is the glass), a round
 * fill that lights up while pressed, and the scale press. Tagged `toolbar-<id>`.
 */
@Composable
fun ToolbarButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPressFill(source)
    val tokens = RostyTheme.glass
    Box(
        modifier
            .size(width = Sizes.button, height = Sizes.touch)
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_ALPHA }
            .scalePress(enabled)
            .semantics { contentDescription = label }
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(Sizes.button).drawBehind {
                val amount = press.value
                if (amount > 0f) drawCircle(tokens.glassActive.copy(alpha = tokens.glassActive.alpha * amount))
            },
            contentAlignment = Alignment.Center,
        ) {
            RostyIcon(icon, null, tint = tokens.foreground, size = IconSize)
        }
    }
}

/**
 * A text button for a [ToolbarCapsule] (Cancel, Select All): 48 dp tall, the accent colour, a round fill while pressed.
 * Tagged [tag] when given.
 */
@Composable
fun ToolbarTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bold: Boolean = false,
) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPressFill(source)
    val tokens = RostyTheme.glass
    Box(
        modifier
            .height(Sizes.touch)
            .scalePress(true)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .height(Sizes.button)
                .drawBehind {
                    val amount = press.value
                    if (amount > 0f) {
                        drawRoundRect(
                            tokens.glassActive.copy(alpha = tokens.glassActive.alpha * amount),
                            cornerRadius =
                                androidx.compose.ui.geometry
                                    .CornerRadius(size.height / 2f),
                        )
                    }
                }.padding(horizontal = Spacing.m + Spacing.xs),
            contentAlignment = Alignment.Center,
        ) {
            RostyText(
                label,
                style = if (bold) RostyTheme.type.headline else RostyTheme.type.body,
                color = RostyTheme.colors.accent,
                maxLines = 1,
            )
        }
    }
}

/**
 * The buttons at the trailing edge of a title bar: at most [MaxToolbarActions] of [actions] in one capsule and, when
 * there is an overflow, a second capsule with the ellipsis button. The overflow exists when more actions are given than
 * fit, or when [onOverflow] is set. Tapping the ellipsis calls [onOverflow] with the button's bounds in the window (the
 * anchor of the menu) and the actions that did not fit; without an [onOverflow] it opens a menu of those actions. One
 * action too many is shown as a third button instead.
 */
@Composable
fun Toolbar(
    actions: ImmutableList<ToolbarAction>,
    modifier: Modifier = Modifier,
    onOverflow: ((anchor: Rect, hidden: ImmutableList<ToolbarAction>) -> Unit)? = null,
) {
    // An ellipsis for a single action would take more room than the action itself, so that one is just shown.
    val fits = if (onOverflow == null && actions.size == MaxToolbarActions + 1) actions.size else MaxToolbarActions
    val shown = remember(actions, fits) { actions.take(fits) }
    val hidden = remember(actions, fits) { persistentListOf<ToolbarAction>().addAll(actions.drop(fits)) }
    val hasOverflow = hidden.isNotEmpty() || onOverflow != null
    if (shown.isEmpty() && !hasOverflow) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (shown.isNotEmpty()) {
            ToolbarCapsule {
                val overlays = LocalOverlayOrNull.current
                for (action in shown) {
                    var anchor by remember { mutableStateOf(Rect.Zero) }
                    val menu = action.menu
                    ToolbarButton(
                        icon = action.icon,
                        label = action.label,
                        onClick =
                            if (menu != null && overlays != null) {
                                {
                                    overlays.present(ButtonMenuEntry(anchor, menu))
                                    Unit
                                }
                            } else {
                                { action.onClick() }
                            },
                        modifier =
                            Modifier
                                .testTag("toolbar-${action.id}")
                                .onGloballyPositioned { anchor = it.boundsInWindow() },
                    )
                }
            }
        }
        if (shown.isNotEmpty() && hasOverflow) ToolbarSpacer()
        if (hasOverflow) {
            var anchor by remember { mutableStateOf(Rect.Zero) }
            val overlays = LocalOverlayOrNull.current
            ToolbarCapsule {
                ToolbarButton(
                    icon = RostyIcons.Ellipsis,
                    label = stringResource(R.string.design_more),
                    onClick = {
                        if (onOverflow != null) {
                            onOverflow(anchor, hidden)
                        } else {
                            overlays?.present(ButtonMenuEntry(anchor, overflowMenu(hidden)))
                        }
                    },
                    modifier =
                        Modifier
                            .testTag("toolbar-overflow")
                            .onGloballyPositioned { anchor = it.boundsInWindow() },
                )
            }
        }
    }
}

/** The actions that did not fit as menu rows; an action with a menu of its own adds that menu's rows as a group. */
private fun overflowMenu(hidden: ImmutableList<ToolbarAction>): ImmutableList<MenuItem> {
    val rows = mutableListOf<MenuItem>()
    for (action in hidden) {
        val menu = action.menu
        if (menu == null) {
            rows += MenuItem.Action(action.label, action.icon, onClick = action.onClick)
        } else {
            if (rows.isNotEmpty()) rows += MenuItem.Separator
            rows += menu
        }
    }
    return rows.toImmutableList()
}
