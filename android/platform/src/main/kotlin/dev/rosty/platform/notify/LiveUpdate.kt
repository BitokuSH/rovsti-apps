package dev.rosty.platform.notify

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import dev.rosty.core.log.RostyLog
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.ceil

/**
 * Puts what is going on now (a call, a trip) in the bar at the top of the screen while the app is in the background: the
 * status bar chip of Android 16 and HyperOS's island around the camera. Two ways, sent together:
 *
 * - Android's Live Update: the notification asks to be promoted (`setRequestPromotedOngoing`, here as the extra, which
 *   older devices ignore). It needs the manifest permission `POST_PROMOTED_NOTIFICATIONS`, a title, `setOngoing`, a
 *   standard style (`CallStyle` is one) and no `setColorized`. HyperOS shows it in the island in a layout of its own:
 *   an icon on the left and ONE text on the right, the short text, or the whole title when there is none.
 * - HyperOS's own island data (`miui.focus.param`, dev.mi.com "Xiaomi Super Island"), the only way to say what stands on
 *   the left. Added where the system says that this app may use it ([mayUseIsland]).
 *
 * The island keeps the width of its widest text for a while, which leaves a hole beside a shorter one that follows. So
 * every text here is short and about as wide as the next one, from the first notification on.
 */
object LiveUpdate {
    internal const val PARAM = "miui.focus.param"
    internal const val PICS = "miui.focus.pics"
    internal const val PIC_FACE = "miui.focus.pic_face"
    private const val ISLAND_PROPERTY = "persist.sys.feature.island"
    private const val ISLAND_PROVIDER = "content://miui.statusbar.notification.public"
    private const val ISLAND_QUESTION = "canShowFocus"
    private const val MAX_TITLE = 60

    /** What fits beside the camera without the system shrinking or cutting it (Xiaomi: four Chinese characters). */
    private const val MAX_LABEL = 9

    /** The island leaves by itself after this many seconds; a call may last longer than its default of an hour. */
    private const val ISLAND_SECONDS = 43_200
    private const val COUNT_UP = 1
    private const val ASK_MS = 300L
    private const val SECOND_MS = 1_000L

    /**
     * A HyperOS with an island. The property is Xiaomi's documented answer, but not every build lets an app read it: with
     * Android 16 or later a Xiaomi phone has the island.
     */
    val hasIsland: Boolean by lazy {
        val told = readIsland()
        val xiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)
        RostyLog.i("live", "island property: $told, xiaomi: $xiaomi, android ${Build.VERSION.SDK_INT}")
        told || (xiaomi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA)
    }

    private val asker = Executors.newSingleThreadExecutor()

    @Volatile private var allowed: Boolean? = null

    /**
     * Call after the style and the title are set. [label] stands beside [face] on the left; on the right the time
     * running since [connectedMs] (null: not a timed thing; 0: not connected yet), else [short].
     */
    fun apply(
        context: Context,
        builder: Notification.Builder,
        title: String,
        text: String,
        face: Icon,
        label: String = shortName(title),
        connectedMs: Long? = null,
        short: String? = null,
        business: String = "call",
        island: Boolean = mayUseIsland(context),
    ): Notification.Builder {
        val extras = Bundle()
        extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        if (island) {
            extras.putBundle(PICS, Bundle().apply { putParcelable(PIC_FACE, face) })
            extras.putString(PARAM, islandParam(title, text, label, connectedMs, short, business))
        }
        if (short != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) builder.setShortCriticalText(short)
        return builder.addExtras(extras)
    }

    /**
     * The clock of a call for the right side of HyperOS's standard layout, "3:07": the system does not draw a running
     * one there, so the call re-posts its notification every second [isIslandSeen]. "0:00" until the call connects, so
     * the island keeps its width. Null where the system draws the clock itself.
     */
    fun clock(
        connectedMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): String? = if (hasIsland) clockOf(connectedMs, nowMs) else null

    internal fun clockOf(
        connectedMs: Long,
        nowMs: Long,
    ): String {
        val seconds = if (connectedMs <= 0) 0 else ((nowMs - connectedMs) / SECOND_MS).coerceAtLeast(0)
        val minutes = seconds / 60
        val tail = "%02d".format(Locale.ROOT, seconds % 60)
        return if (minutes <
            60
        ) {
            "$minutes:$tail"
        } else {
            "${minutes / 60}:${"%02d".format(Locale.ROOT, minutes % 60)}:$tail"
        }
    }

    /** How long until [clock] changes. */
    fun untilNextSecond(
        connectedMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Long = SECOND_MS - (nowMs - connectedMs).coerceAtLeast(0) % SECOND_MS

    /** False while the screen is off or the app itself is in front: then there is no island, and nothing to re-post for. */
    fun isIslandSeen(context: Context): Boolean {
        if (context.getSystemService(PowerManager::class.java)?.isInteractive != true) return false
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    /**
     * The name for the left side of HyperOS's standard layout. There is no text there, only the small icon, so the name is
     * drawn as one: white letters on nothing, as wide as they are. Null anywhere else: a status bar icon is a glyph.
     */
    fun nameIcon(name: String): Icon? {
        if (!hasIsland || Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return null
        val label = shortName(name)
        drawnName?.takeIf { it.first == label }?.let { return it.second }
        return Icon.createWithBitmap(drawName(label)).also { drawnName = label to it }
    }

    @Volatile private var drawnName: Pair<String, Icon>? = null

    internal fun drawName(label: String): Bitmap {
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = NAME_HEIGHT * NAME_TEXT
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
        val width = ceil(paint.measureText(label)).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(width, NAME_HEIGHT, Bitmap.Config.ARGB_8888)
        val metrics = paint.fontMetrics
        Canvas(out).drawText(label, 0f, NAME_HEIGHT / 2f - (metrics.ascent + metrics.descent) / 2f, paint)
        return out
    }

    private const val NAME_HEIGHT = 96
    private const val NAME_TEXT = 0.72f

    /**
     * Pure: [name] in the few characters that fit beside the camera: "Ayşe", "Ahmet Y.", "Kadıköy", "Abdurrah…", and
     * the end of a number ("…22 33").
     */
    fun shortName(name: String): String {
        val clean = name.trim()
        if (clean.length <= MAX_LABEL) return clean
        if (clean.none(Char::isLetter)) return "…" + clean.takeLast(NUMBER_TAIL).trim()
        val words = clean.split(Regex("\\s+"))
        val first = words.first()
        if (first.length > MAX_LABEL) return first.take(MAX_LABEL - 1) + "…"
        val initial = words.last().firstOrNull(Char::isLetter)?.takeIf { words.size > 1 }
        val withInitial = "$first $initial."
        return if (initial != null && withInitial.length <= MAX_LABEL) withInitial else first
    }

    private const val NUMBER_TAIL = 5

    /**
     * Whether HyperOS takes island data from this app. The system's answer is asked for off the main thread and waited
     * for only the first time; the person can change it in the notification settings, so every use asks again.
     */
    private fun mayUseIsland(context: Context): Boolean {
        if (!hasIsland) return false
        val app = context.applicationContext
        val asked =
            asker.submit<Boolean> {
                askIsland(app).also { answer ->
                    if (answer != allowed) RostyLog.i("live", "island data allowed: $answer")
                    allowed = answer
                }
            }
        return allowed ?: try {
            asked.get(ASK_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            false
        } catch (_: ExecutionException) {
            false
        }
    }

    private fun askIsland(context: Context): Boolean =
        try {
            context.contentResolver
                .call(
                    Uri.parse(ISLAND_PROVIDER),
                    ISLAND_QUESTION,
                    null,
                    Bundle().apply { putString("package", context.packageName) },
                )?.getBoolean(ISLAND_QUESTION, false) == true
        } catch (_: RuntimeException) {
            // No such provider, or not for us: the standard way stays.
            false
        }

    /** Pure: the island's data: [label] beside the face, across the camera the running clock or [short]. */
    internal fun islandParam(
        title: String,
        text: String,
        label: String,
        connectedMs: Long? = null,
        short: String? = null,
        business: String = "call",
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val name = title.take(MAX_TITLE)
        val face = JSONObject().put("type", 1).put("pic", PIC_FACE)
        val big =
            JSONObject().put(
                "imageTextInfoLeft",
                JSONObject().put("type", 1).put("picInfo", face).put("textInfo", JSONObject().put("title", label)),
            )
        when {
            connectedMs == null -> {
                big.put("textInfo", JSONObject().put("title", short ?: text))
            }

            connectedMs > 0 -> {
                val timer =
                    JSONObject()
                        .put("timerType", COUNT_UP)
                        .put("timerWhen", connectedMs)
                        .put("timerTotal", connectedMs)
                        .put("timerSystemCurrent", nowMs)
                big.put("sameWidthDigitInfo", JSONObject().put("timerInfo", timer))
            }

            else -> {
                // As wide as the clock that takes its place.
                big.put("sameWidthDigitInfo", JSONObject().put("digit", "00:00"))
            }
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
                .put("ticker", label)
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
