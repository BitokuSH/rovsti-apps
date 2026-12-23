package dev.rosty.platform.notify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import dev.rosty.design.list.avatarArgb
import dev.rosty.design.list.initialsOf

/**
 * The round avatar of a person without a photo, for notifications: the initials on the same colour the app's lists give
 * them, or a person's silhouette for a bare number. A call notification must always carry one: with none, the system
 * (HyperOS above all) shows the app's icon where the caller should be.
 */
object PersonIcon {
    private const val SIDE = 192
    private const val TEXT_RATIO = 0.4f

    /** [colorKey] is the contact's id when there is one, as in the lists. */
    fun of(
        name: String,
        colorKey: String = name,
    ): Icon = Icon.createWithBitmap(draw(name, colorKey))

    internal fun draw(
        name: String,
        colorKey: String,
    ): Bitmap {
        val out = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val half = SIDE / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = avatarArgb(colorKey) }
        canvas.drawCircle(half, half, half, paint)
        paint.color = Color.WHITE
        val initials = initialsOf(name)
        if (initials.isEmpty()) {
            canvas.clipPath(Path().apply { addCircle(half, half, half, Path.Direction.CW) })
            canvas.drawCircle(half, SIDE * 0.39f, SIDE * 0.16f, paint)
            canvas.drawOval(SIDE * 0.22f, SIDE * 0.62f, SIDE * 0.78f, SIDE * 1.18f, paint)
        } else {
            paint.textSize = SIDE * TEXT_RATIO
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            val bounds = Rect()
            paint.getTextBounds(initials, 0, initials.length, bounds)
            canvas.drawText(initials, half, half - bounds.exactCenterY(), paint)
        }
        return out
    }
}
