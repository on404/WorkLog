package io.github.on404.worklog

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.pm.ShortcutManagerCompat
import java.time.format.DateTimeFormatter

/**
 * The "Check in / out" app-icon shortcut: checks in or out right away, shows a short message
 * and closes, without opening the app. Not exported: only the launcher (through the system's
 * shortcut service, on the app's behalf) can start it, so other apps can't check you in or out.
 */
class ShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents && intent.action == ACTION_TOGGLE) {
            val c = applicationContext.localized()
            val time = DateTimeFormatter.ofPattern("HH:mm")
            val message = when (val r = WorkActions.toggle(c)) {
                is WorkActions.Result.CheckedIn ->
                    c.getString(R.string.snack_checked_in_plain, r.session.time.toLocalDateTime().format(time))
                is WorkActions.Result.CheckedOut -> c.getString(
                    R.string.snack_checked_out,
                    (r.session.checkOut ?: 0L).toLocalDateTime().format(time), formatDuration(r.session.duration())
                )
                WorkActions.Result.Unchanged -> null
            }
            message?.let { Toast.makeText(c, it, Toast.LENGTH_LONG).show() }
            ShortcutManagerCompat.reportShortcutUsed(this, "toggle")
        }
        finish()
    }

    companion object {
        const val ACTION_TOGGLE = "io.github.on404.worklog.action.SHORTCUT_TOGGLE"
    }
}
