package dev.rosty.platform.notify

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Bundle
import org.json.JSONObject

/**
 * Puts an ongoing call in the bar at the top of the screen while the app is in the background: the status bar chip of
 * Android 16 and HyperOS's island around the camera.
 *
 * - Android's Live Update: the notification asks to be promoted (`setRequestPromotedOngoing`, here as the extra, which
 *   older devices ignore). It needs the manifest permission `POST_PROMOTED_NOTIFICATIONS`, a title, `setOngoing`, a
 *   standard style (`CallStyle` is one) and no `setColorized`. HyperOS shows promoted notifications in its island.
 * - HyperOS's own island data (`miui.focus.param`, dev.mi.com "Xiaomi Super Island"), for versions that do not read the
 *   Android request. Only added where the system says it has an island. Without the person's focus-notification switch
 *   the system shows the ordinary notification.
 */
object LiveCall {
    internal const val PARAM = "miui.focus.param"
    internal const val PICS = "miui.focus.pics"
    internal const val PIC_FACE = "miui.focus.pic_face"
    private const val ISLAND_PROPERTY = "persist.sys.feature.island"
    private const val MAX_TITLE = 60

    /** The island leaves by itself after this many seconds; a call may last longer than its default of an hour. */
    private const val ISLAND_SECONDS = 43_200
    private const val COUNT_UP = 1

    private val hasIsland: Boolean by lazy(::readIsland)

    /** Call after the style and the title are set. [connectedMs] is 0 until the call connects. */
    fun apply(
        builder: Notification.Builder,
        title: String,
        text: String,
        face: Icon,
        connectedMs: Long,
        island: Boolean = hasIsland,
    ): Notification.Builder {
        val extras = Bundle()
        extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        if (island) {
            extras.putBundle(PICS, Bundle().apply { putParcelable(PIC_FACE, face) })
            extras.putString(PARAM, islandParam(title, text, connectedMs))
        }
        return builder.addExtras(extras)
    }

    /** Pure: the caller's face and name on the left of the camera, the running time (or [text]) on the right. */
    internal fun islandParam(
        title: String,
        text: String,
        connectedMs: Long,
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
            big.put("textInfo", JSONObject().put("title", text))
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
                .put("business", "call")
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
