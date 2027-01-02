package de.marcely.notifsyncer.overlay.ui

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import de.marcely.notifsyncer.utils.HeadUnits
import java.io.File

/**
 * Plays the listening tones in a process of their own, on FYT head units only (see [ToneHelper]).
 *
 * These units watch which process plays a sound. One they don't know is taken for a music app: they
 * switch to the source "third-party app" and never back, so the radio or Bluetooth music stays off.
 * They leave alone what is on their ignore list, which has every name containing "com.fyt.". That
 * is why the process is called [PROCESS_SUFFIX]; the name must stay as it is.
 *
 * Nothing else of the app runs in there: MessengerApp skips its setup.
 */
class ToneService : Service() {
    private val messenger by lazy {
        Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                val type = SoundType.entries.getOrNull(msg.what) ?: return
                playTone(type, usage = msg.arg1, volume = msg.arg2 / 100f)
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder? = messenger.binder

    companion object {
        /** As in the manifest. */
        const val PROCESS_SUFFIX = ":com.fyt.tones"

        fun message(type: SoundType, usage: Int, volume: Float): Message =
            Message.obtain(null, type.ordinal, usage, (volume * 100).toInt())

        /** Whether this is the process of the tones rather than the app's own. */
        fun isOwnProcess(): Boolean {
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Application.getProcessName()
            } else try {
                File("/proc/self/cmdline").readText().substringBefore('\u0000')
            } catch (_: Exception) {
                return false
            }
            return name.endsWith(PROCESS_SUFFIX)
        }
    }
}

/**
 * The app's side of [ToneService]. Its process runs only while somebody [hold]s it, which a voice
 * reply does from its start to its end. Main thread only.
 */
object ToneHelper {
    private const val TAG = "ToneHelper"
    /** Starting the process takes a moment; longer than this, the tone is left out. */
    private const val READY_TIMEOUT_MS = 1_000L
    /** The closing tone is still to be heard when the last holder lets go. */
    private const val UNBIND_DELAY_MS = 2_000L

    private class Waiting(val then: () -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val holders = mutableSetOf<String>()
    private val waiting = mutableListOf<Waiting>()
    private var connection: ServiceConnection? = null
    private var messenger: Messenger? = null
    private var isFyt: Boolean? = null

    /** False everywhere but on FYT units: the app then plays the tones itself. */
    fun isNeeded(context: Context): Boolean =
        isFyt ?: HeadUnits.isFyt(context).also { isFyt = it }

    val isReady: Boolean get() = messenger != null

    /** Starts the process ahead of the first tone. Does nothing where it isn't needed. */
    fun hold(context: Context, holder: String) {
        if (!isNeeded(context)) return
        holders += holder
        bind(context.applicationContext)
    }

    fun release(context: Context, holder: String) {
        if (!holders.remove(holder) || holders.isNotEmpty()) return
        val app = context.applicationContext
        main.postDelayed({ if (holders.isEmpty()) unbind(app) }, UNBIND_DELAY_MS)
    }

    /** Runs [then] once tones can be played, or after a moment if they can't. */
    fun whenReady(then: () -> Unit) {
        if (isReady || connection == null) {
            then()
            return
        }
        val entry = Waiting(then)
        waiting += entry
        main.postDelayed({ if (waiting.remove(entry)) then() }, READY_TIMEOUT_MS)
    }

    /** False if the process isn't there. The app must not play the tone itself instead. */
    fun play(type: SoundType, usage: Int, volume: Float): Boolean {
        val target = messenger ?: return false
        return try {
            target.send(ToneService.message(type, usage, volume))
            true
        } catch (e: Exception) {
            Log.w(TAG, "The tone could not be played", e)
            false
        }
    }

    private fun bind(app: Context) {
        if (connection != null) return
        val created = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (connection !== this) return
                messenger = service?.let(::Messenger)
                val ready = waiting.toList()
                waiting.clear()
                ready.forEach { it.then() }
            }

            /** The process is gone. Android starts it again while it is bound. */
            override fun onServiceDisconnected(name: ComponentName?) {
                if (connection === this) messenger = null
            }
        }
        connection = created
        val bound = try {
            app.bindService(Intent(app, ToneService::class.java), created, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            Log.w(TAG, "The tone process could not be started", e)
            false
        }
        if (!bound) unbind(app)
    }

    private fun unbind(app: Context) {
        val current = connection ?: return
        connection = null
        messenger = null
        try { app.unbindService(current) } catch (_: Exception) {}
    }
}
