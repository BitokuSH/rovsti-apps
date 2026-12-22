package dev.rosty.phone.keypad

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import dev.rosty.design.theme.RostyTheme

/**
 * The light behind the keys. Glass over an even page looks like a grey disc, so soft pools of colour lie under the pad
 * for the keys to bend; the number and the suggestions above stay on the plain page. It does not move: the pad must
 * answer a finger at once, so nothing here costs a frame.
 */
@Composable
internal fun KeypadGlow(modifier: Modifier = Modifier) {
    val strength = if (RostyTheme.colors.isDark) DARK_STRENGTH else LIGHT_STRENGTH
    Spacer(
        modifier.fillMaxSize().drawWithCache {
            val pools =
                Pools.map { pool ->
                    val middle = Offset(size.width * pool.x, size.height * pool.y)
                    val radius = size.width * pool.radius
                    Brush.radialGradient(
                        0f to pool.color.copy(alpha = strength),
                        MID_STOP to pool.color.copy(alpha = strength * MID_SHARE),
                        1f to pool.color.copy(alpha = 0f),
                        center = middle,
                        radius = radius,
                    )
                }
            onDrawBehind { for (brush in pools) drawRect(brush) }
        },
    )
}

/** A pool of [color]; the place and the radius are shares of the page (the radius of its width). */
private class Pool(
    val color: Color,
    val x: Float,
    val y: Float,
    val radius: Float,
)

private val Pools =
    listOf(
        Pool(Color(0xFF0A84FF), x = 0.12f, y = 0.50f, radius = 0.62f),
        Pool(Color(0xFFAF52DE), x = 0.92f, y = 0.58f, radius = 0.58f),
        Pool(Color(0xFF32ADE6), x = 0.30f, y = 0.78f, radius = 0.50f),
        Pool(Color(0xFF34C759), x = 0.58f, y = 0.88f, radius = 0.48f),
    )

private const val LIGHT_STRENGTH = 0.34f
private const val DARK_STRENGTH = 0.50f
private const val MID_STOP = 0.5f
private const val MID_SHARE = 0.38f
