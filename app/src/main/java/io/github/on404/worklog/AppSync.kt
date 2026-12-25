package io.github.on404.worklog

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.core.os.ConfigurationCompat
import java.util.Locale

/**
 * One place that brings everything up to date after entries or settings change:
 * goal alarm, "forgot to check out" reminder, the timer notification, widgets and location.
 */
object AppSync {
    fun onDataChanged(context: Context, forceWidgets: Boolean = false) {
        val c = context.applicationContext.localized()
        GoalScheduler.reschedule(c)
        ReminderScheduler.reschedule(c)
        WorkNotifications.updateOngoing(c)
        WidgetUpdater.updateAll(c, forceWidgets)
        WidgetRefresh.reschedule(c)
        WearSync.push(c)
        SmartReminders.reschedule(c)
    }
}

/** Check in / out from anywhere: the app, a widget, the Quick Settings tile, a shortcut or a notification. */
object WorkActions {
    sealed class Result {
        data class CheckedIn(val session: WorkSession) : Result()
        data class CheckedOut(val session: WorkSession) : Result()
        /** Nothing to do, e.g. "check out" when not checked in. */
        data object Unchanged : Result()
    }

    fun toggle(context: Context, now: Long = System.currentTimeMillis()): Result =
        if (WorkStore(context).activeSession() == null) checkIn(context, now) else checkOut(context, now)

    fun checkIn(context: Context, now: Long = System.currentTimeMillis()): Result {
        val store = WorkStore(context)
        if (store.activeSession() != null) return Result.Unchanged
        val settings = SettingsStore(context)
        val profile = settings.profile
        val s = store.checkIn(now, profile.currentJob)
        if (profile.onBreak) settings.saveProfile(profile.copy(onBreak = false))
        AppSync.onDataChanged(context)
        return Result.CheckedIn(s)
    }

    fun checkOut(context: Context, now: Long = System.currentTimeMillis()): Result {
        val s = WorkStore(context).checkOut(now) ?: return Result.Unchanged
        AppSync.onDataChanged(context)
        return Result.CheckedOut(s)
    }

    /** A break: checks out and remembers it, so the next check-in ends the break. */
    fun startBreak(context: Context, now: Long = System.currentTimeMillis()): Result {
        val r = checkOut(context, now)
        if (r is Result.CheckedOut) {
            val settings = SettingsStore(context)
            settings.saveProfile(settings.profile.copy(onBreak = true))
        }
        return r
    }
}

// ---------------- Language ----------------

/** The language the app shows, as a BCP-47 tag ("" = follow the phone). */
object AppLanguage {
    const val SYSTEM = ""
    const val ENGLISH = "en"
    const val HEBREW = "he"

    fun isHebrew(locale: Locale) = locale.language == "he" || locale.language == "iw"
}

/**
 * Android 13+ applies the app's own language everywhere. On Android 6-12 only activities get it
 * (through AppCompat), so receivers, widgets and notifications wrap their context with it.
 */
fun Context.localized(): Context {
    val tag = SettingsStore(this).language
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || tag.isEmpty()) {
        Durations.useLocale(appLocale())
        return this
    }
    val locale = Locale.forLanguageTag(tag)
    val config = Configuration(resources.configuration)
    config.setLocale(locale)
    config.setLayoutDirection(locale)
    val wrapped = createConfigurationContext(config)
    Durations.useLocale(locale)
    return wrapped
}

/** The locale this context's resources use (the app's language, not always the phone's). */
fun Context.appLocale(): Locale =
    ConfigurationCompat.getLocales(resources.configuration)[0] ?: Locale.getDefault()

/**
 * A weekday's name for charts and short labels. Hebrew uses the letter form ("א׳"),
 * the system's Hebrew "narrow" names are not usable.
 */
fun dayLabel(day: java.time.DayOfWeek, locale: Locale, narrow: Boolean = false): String =
    if (AppLanguage.isHebrew(locale)) day.getDisplayName(java.time.format.TextStyle.SHORT, locale).removePrefix("יום").trim()
    else day.getDisplayName(if (narrow) java.time.format.TextStyle.NARROW else java.time.format.TextStyle.SHORT, locale)

fun Context.isRtl(): Boolean =
    resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
