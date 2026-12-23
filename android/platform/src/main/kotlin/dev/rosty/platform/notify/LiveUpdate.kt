package dev.rosty.platform.notify

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import org.json.JSONObject

/**
 * Puts what is going on now (a call, a trip) in the bar at the top of the screen while the app is in the background: the
 * status bar chip of Android 16 and HyperOS's island around the camera.
 *
 * - Android's Live Update: the notification asks to be promoted (`setRequestPromotedOngoing`, here as the extra, which
 *   older devices ignore). It needs the manifest permission `POST_PROMOTED_NOTIFICATIONS`, a title, `setOngoing`, a
 *   standard style (`CallStyle` is one) and no `setColorized`. HyperOS shows promoted notifications in its island.
 * - HyperOS's own island data (`miui.focus.param`, dev.mi.com "Xiaomi Super Island"), for versions that do not read the
 *   Android request. Only added where the system says it has an island and Android itself cannot promote: HyperOS 4
 *   (Android 17) takes the standard request, and there the two never compete. Xiaomi grants this data per app, so
 *   without that grant the system shows the ordinary notification.
 */
object LiveUpdate {
    internal const val PARAM = "miui.focus.param"
    internal const val PICS = "miui.focus.pics"
    internal const val PIC_FACE = "miui.focus.pic_face"
    private const val ISLAND_PROPERTY = "persist.sys.feature.island"
    private const val MAX_TITLE = 60

    /** The island leaves by itself after this many seconds; a call may last longer than its default of an hour. */
    private const val ISLAND_SECONDS = 43_200
    private const val COUNT_UP = 1

    private val hasIsland: Boolean by lazy(::readIsland)

    /**
     * Call after the style and the title are set. The island shows [title] beside [face] and, across the camera, the
     * time running since [connectedMs], or [short] (a few characters: "14 min"), or [text] while there is neither.
     */
    fun apply(
        context: Context,
        builder: Notification.Builder,
        title: String,
        text: String,
        face: Icon,
        connectedMs: Long = 0L,
        short: String? = null,
        business: String = "call",
        island: Boolean = !canPromote(context) && hasIsland,
    ): Notification.Builder {
        val extras = Bundle()
        extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        if (island) {
            extras.putBundle(PICS, Bundle().apply { putParcelable(PIC_FACE, face) })
            extras.putString(PARAM, islandParam(title, text, connectedMs, short, business))
        }
        if (short != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) builder.setShortCriticalText(short)
        return builder.addExtras(extras)
    }

    /** Whether Android's own Live Updates work here: Android 16 and up, unless the person switched them off for the app. */
    private fun canPromote(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            context.getSystemService(NotificationManager::class.java)?.canPostPromotedNotifications() == true

    /** Pure: the face and the title on the left of the camera, the running time, [short] or [text] on the right. */
    internal fun islandParam(
        title: String,
        text: String,
        connectedMs: Long,
        short: String? = null,
        business: String = "call",
    ): String {
        val name = title.take(MAX_TITLE)
        val face = JSONObject().put("type", 1).put("pic", PIC_FACE)
        val big =
            JSONObject().put(
                "imageTextInfoLeft",
                JSONObject().put("type", 1).put("picInfo", face).put("textInfo", JSONObject().put("title", name)),
            )
        if (connectedMs > 0) {
            val timer =
                JSONObject()
                    .put("timerType", COUNT_UP)
                    .put("timerWhen", connectedMs)
                    .put("timerTotal", connectedMs)
                    .put("timerSystemCurrent", connectedMs)
            big.put("sameWidthDigitInfo", JSONObject().put("timerInfo", timer))
        } else {
            big.put("textInfo", JSONObject().put("title", short ?: text))
        }
        val island =
            JSONObject()
                .put("islandProperty", 1)
                .put("islandTimeout", ISLAND_SECONDS)
                .put("bigIslandArea", big)
                .put("smallIslandArea", JSONObject().put("picInfo", face))
        val body =
            JSONObject()
                .put("protocol", 1)
                .put("business", business)
                .put("islandFirstFloat", false)
                .put("enableFloat", false)
                .put("updatable", true)
                .put("ticker", name)
                .put("tickerPic", PIC_FACE)
                .put("param_island", island)
                .put("baseInfo", JSONObject().put("type", 2).put("title", name).put("content", text))
        return JSONObject().put("param_v2", body).toString()
    }

    /** Xiaomi documents this very call as the way to ask; every other device has no such property. */
    @SuppressLint("PrivateApi")
    private fun readIsland(): Boolean =
        try {
            Class
                .forName("android.os.SystemProperties")
                .getDeclaredMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(null, ISLAND_PROPERTY, false) == true
        } catch (_: ReflectiveOperationException) {
            false
        }
}
