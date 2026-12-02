package io.github.on404.worklog

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.time.LocalDateTime
import kotlin.math.min

/**
 * When the screen's clock needs to tick: every second only while the live timer is on screen,
 * otherwise once a minute (the clock shows hours and minutes). Lands just after the boundary.
 */
object Ticks {
    fun nextDelay(nowMillis: Long, secondsShown: Boolean): Long =
        if (secondsShown) 1000 - nowMillis % 1000 + 5 else 60_000 - nowMillis % 60_000 + 20
}

/**
 * Widgets used to wake the phone every 30 minutes. Now they never wake it: while you're at work
 * they refresh every 15 minutes when the phone is awake anyway (the timer itself runs on its own),
 * and once just after midnight for the new day. No widgets placed: no alarm at all.
 */
object WidgetRefresh {
    const val WHILE_WORKING_MS = 15 * 60_000L
    private const val REQUEST_CODE = 4300
    const val ACTION_REFRESH = "io.github.on404.worklog.action.REFRESH_WIDGETS"

    fun nextAt(now: LocalDateTime, atWork: Boolean, eco: Boolean = false): Long {
        val afterMidnight = now.toLocalDate().plusDays(1).atStartOfDay().plusMinutes(1).toEpochMillis()
        val every = if (eco) 2 * WHILE_WORKING_MS else WHILE_WORKING_MS
        return if (atWork) min(now.toEpochMillis() + every, afterMidnight) else afterMidnight
    }

    private fun intent(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, REQUEST_CODE, Intent(c, GoalAlarmReceiver::class.java).setAction(ACTION_REFRESH),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Returns when the next refresh is set for, or null when there are no widgets. */
    fun reschedule(c: Context, now: LocalDateTime = LocalDateTime.now()): Long? {
        val alarms = c.getSystemService(AlarmManager::class.java)
        if (!WidgetUpdater.hasWidgets(c)) {
            alarms.cancel(intent(c))
            return null
        }
        val atWork = WorkStore(c).all().activeSession(now.toEpochMillis()) != null
        val at = nextAt(now, atWork, Eco.isOn(c))
        // RTC (not RTC_WAKEUP): never wakes the phone, runs the next time it's awake
        alarms.set(AlarmManager.RTC, at, intent(c))
        return at
    }
}

/**
 * Battery saver mode: on when chosen in Settings, or while the phone's Battery Saver is on.
 * No animations, widgets refresh half as often, location is checked less often.
 */
object Eco {
    fun isOn(c: Context): Boolean = SettingsStore(c).profile.ecoMode || BatteryCheck.isPowerSaveOn(c)
}

/** Is Android allowed to hold back the app's reminders and widget updates to save battery? */
object BatteryCheck {
    enum class State {
        /** Not limited: reminders arrive on time. */
        UNRESTRICTED,
        /** Android's default: reminders can be a few minutes late while the phone sleeps. */
        OPTIMIZED,
        /** Background use blocked: reminders, the timer notification and widgets can stop. */
        RESTRICTED
    }

    fun state(c: Context): State {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            c.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        ) return State.RESTRICTED
        val pm = c.getSystemService(PowerManager::class.java)
        return if (pm?.isIgnoringBatteryOptimizations(c.packageName) == true) State.UNRESTRICTED else State.OPTIMIZED
    }

    fun isPowerSaveOn(c: Context): Boolean = c.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    /**
     * Opens the system screen where the user can change it. No special permission is used:
     * Android 12+ and a restricted app go to the app's page (Battery → Unrestricted),
     * Android 6-11 to the battery optimization list. Returns the hint to show.
     */
    fun openSettings(c: Context): Int {
        val appPage = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null))
        val useList = Build.VERSION.SDK_INT < Build.VERSION_CODES.S && state(c) != State.RESTRICTED
        if (useList) {
            try {
                c.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                return R.string.battery_hint_list
            } catch (e: ActivityNotFoundException) {
                // some phones don't have the list: the app's page works everywhere
            }
        }
        c.startActivity(appPage)
        return R.string.battery_hint_app
    }
}
