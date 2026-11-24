package de.marcely.notifsyncer.overlay

import android.app.Notification
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Clock apps (Google Clock and others) draw timers and stopwatches in a layout of their own with a
 * live chronometer, instead of the standard fields: the text a notification carries stays at
 * whatever it was when posted, and the lap counter isn't in it at all. This reads the layout the
 * way the system UI does (inflating it) and takes out the live time and the other texts.
 *
 * Read on the device that has the clock app; the result travels to the other device in the
 * notification's extras (see [NotificationProperty.EXTRA_CLOCK_BASE] and friends).
 */
object ClockViews {
    private const val TAG = "ClockViews"

    /** What the clock app's layout shows. */
    data class Info(
        /** Wall-clock time the chronometer counts from (stopwatch) or to (timer); 0 if none. */
        val base: Long,
        val countDown: Boolean,
        /** The time keeps changing (not paused). */
        val running: Boolean,
        /** The chronometer's current text, e.g. "4:32", for a paused one. */
        val shownTime: String,
        /** The layout's other texts ("Lap 3", the timer's label), in layout order. */
        val details: List<String>
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, Info?>>()

    // The clock app's button titles tell running (Pause) from paused (Resume / Start).
    private val pauseWords = listOf(
        "pause", "anhalten", "pausa", "pausar", "пауза", "призупинити", "wstrzymaj", "duraklat", "pauzeren", "pauzeer",
        "一時停止", "暂停", "暫停", "일시정지", "일시 중지", "tạm dừng", "jeda", "tauko", "παύση"
    )
    private val resumeWords = listOf(
        "resume", "start", "continue", "fortsetzen", "weiter", "starten", "reprendre", "démarrer", "reanudar", "iniciar", "continuar",
        "riprendi", "avvia", "retomar", "hervatten", "продолжить", "возобновить", "продовжити", "старт", "wznów", "devam", "başlat",
        "再開", "開始", "继续", "繼續", "开始", "재개", "계속", "시작", "tiếp tục", "lanjutkan", "jatka", "συνέχεια"
    )

    /** Samsung puts the live chronometer of its "ongoing activity" (timer, stopwatch) in the extras. */
    private const val SAMSUNG_CHRONOMETER_VIEW = "android.ongoingActivityNoti.chronometerRemoteView"
    /** Samsung's second line for it: "10 m / 22:48" (duration / end), lap info. */
    private const val SAMSUNG_SECONDARY_INFO = "android.ongoingActivityNoti.secondaryInfo"

    /** Layouts that may hold the clock: the app's own views, and RemoteViews it put in the extras. */
    @Suppress("DEPRECATION")
    private fun layoutsOf(notification: Notification): List<RemoteViews> {
        val extras = notification.extras
        val fromExtras = extras?.keySet().orEmpty()
            // Samsung's chronometer view first, then any other.
            .sortedBy { if (it == SAMSUNG_CHRONOMETER_VIEW) 0 else 1 }
            .mapNotNull { key -> runCatching { extras?.get(key) as? RemoteViews }.getOrNull() }
        return fromExtras + listOfNotNull(notification.bigContentView, notification.contentView, notification.headsUpContentView)
    }

    /**
     * The layout's content for [sbn], or null if it has no clock layout. Cached per posting; reads
     * on the main thread (views must be created there), waiting briefly when called elsewhere.
     */
    fun get(context: Context, sbn: StatusBarNotification): Info? {
        if (!isClockPackage(sbn.packageName) || layoutsOf(sbn.notification).isEmpty()) return null
        val stamp = sbn.postTime
        cache[sbn.key]?.let { (cachedStamp, info) -> if (cachedStamp == stamp) return info }

        val info = if (Looper.myLooper() == Looper.getMainLooper()) {
            read(context, sbn.notification)
        } else {
            var result: Info? = null
            val latch = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                try { result = read(context, sbn.notification) } finally { latch.countDown() }
            }
            if (!latch.await(800, TimeUnit.MILLISECONDS)) return null
            result
        }
        cache[sbn.key] = stamp to info
        return info
    }

    fun forget(key: String) {
        cache.remove(key)
    }

    private fun read(context: Context, notification: Notification): Info? {
        // Texts the clock app put next to its layout (Samsung: "10 m / 22:48", lap info).
        val extraTexts = listOfNotNull(notification.extras?.getCharSequence(SAMSUNG_SECONDARY_INFO)?.toString())
        for (remoteViews in layoutsOf(notification)) {
            val root = inflate(context, remoteViews) ?: continue
            val chronometers = mutableListOf<Chronometer>()
            val texts = mutableListOf<String>()
            collect(root, chronometers, texts)
            val chronometer = chronometers.firstOrNull() ?: continue

            val actionTitles = notification.actions.orEmpty().mapNotNull { it.title?.toString()?.lowercase() }
            val hasPause = actionTitles.any { title -> pauseWords.any { it in title } }
            val hasResume = actionTitles.any { title -> resumeWords.any { title.startsWith(it) || title == it } }
            // A running clock offers Pause; a paused one Resume / Start.
            val running = hasPause || !hasResume
            val countDown = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) chronometer.isCountDown else false
            // The chronometer counts on SystemClock.elapsedRealtime(); the other device needs wall time.
            val wallBase = System.currentTimeMillis() + (chronometer.base - SystemClock.elapsedRealtime())
            val shownTime = chronometer.text?.toString().orEmpty()
            val others = (extraTexts + chronometers.drop(1).map { it.text?.toString().orEmpty() } + texts)
                .map { it.trim() }
                .filter { it.isNotBlank() && it != shownTime }
                .distinct()
            return Info(wallBase, countDown, running, shownTime, others)
        }
        return null
    }

    private fun inflate(context: Context, remoteViews: RemoteViews): View? = try {
        remoteViews.apply(context, FrameLayout(context))
    } catch (e: Exception) {
        Log.d(TAG, "Couldn't read the clock layout: ${e.message}")
        null
    }

    private fun collect(view: View, chronometers: MutableList<Chronometer>, texts: MutableList<String>) {
        if (view.visibility != View.VISIBLE) return
        when (view) {
            is Chronometer -> chronometers += view
            is TextView -> view.text?.toString()?.let { texts += it }
            is ViewGroup -> for (i in 0 until view.childCount) collect(view.getChildAt(i), chronometers, texts)
        }
    }
}

/**
 * Clock apps of any phone maker: Google / AOSP (deskclock), Samsung (clockpackage), Oppo / Realme /
 * OnePlus (alarmclock, deskclock), Vivo (BBKClock), HTC (worldclock), Huawei / Honor, Xiaomi, Asus,
 * Transsion, ... all have "clock" in their package name.
 */
fun isClockPackage(packageName: String): Boolean = "clock" in packageName.lowercase()
