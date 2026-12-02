package de.marcely.notifsyncer.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.util.Log

/**
 * DriveBy-Auto shows navigation apps on car screens of its own, often two of them side by side on a
 * launcher's virtual displays. Their maps are no activities we could start a link on, so the
 * destination is offered to its command provider, the one its voice assistant hooks use. It knows
 * which of its screens are on show and which one a destination belongs to.
 *
 * The provider only listens to assistants and root, and only while "Assistant commands in car
 * apps" is on there.
 */
object DriveByAuto {

    const val PACKAGE = "de.marcely.testauto"

    private const val TAG = "DriveByAuto"

    // As in DriveBy-Auto's VoiceCommandProvider.
    private const val AUTHORITY = "$PACKAGE.commands"
    private const val METHOD = "command"
    private const val EXTRA_INTENT = "intent"
    private const val EXTRA_SINCE = "since"

    private const val MAPS_PACKAGE = "com.google.android.apps.maps"

    enum class Answer {
        /** One of its car screens navigates there now. */
        TAKEN,
        /** None of its screens on show has a use for it. */
        LEFT,
        /** It is not listening: the setting is off there. */
        NOT_LISTENING,
        /** Not installed, too old to have the provider, or not reachable. */
        UNAVAILABLE,
    }

    fun isInstalled(context: Context): Boolean = context.packageManager.resolveContentProvider(AUTHORITY, 0) != null

    /** Offers the `geo:` address [destination]. Blocks; [runSu] runs a command as root and returns its output. */
    fun offer(destination: String, runSu: (String) -> String): Answer {
        // First without naming an app: the navigation screen on show takes it, whichever app it is.
        val open = ask(destination, null, runSu)
        if (open != Answer.LEFT) return open
        // None navigates: asking for Maps by name lets a free window switch to it.
        return ask(destination, MAPS_PACKAGE, runSu)
    }

    private fun ask(destination: String, packageName: String?, runSu: (String) -> String): Answer {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(destination)).setPackage(packageName)
        val output = runSu(
            "content call --user ${Process.myUid() / 100_000} --uri content://$AUTHORITY --method $METHOD" +
                " --extra ${quote("$EXTRA_INTENT:s:${bindingValue(intent.toUri(Intent.URI_INTENT_SCHEME))}")}" +
                // Nothing of ours came up over the screens, so only those on show count.
                " --extra $EXTRA_SINCE:l:0"
        )
        Log.i(TAG, "Offered destination (app ${packageName ?: "any"}): ${output.trim()}")
        return answerOf(output)
    }

    fun answerOf(output: String): Answer = when {
        "handled=true" in output -> Answer.TAKEN
        "handled=false" in output -> Answer.LEFT
        "Result: Bundle[" in output -> Answer.NOT_LISTENING
        else -> Answer.UNAVAILABLE
    }

    /** `content` splits a binding at its colons, also those of the value, unless they are escaped. */
    fun bindingValue(text: String): String = text.replace(":", "\\:")

    fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"
}
