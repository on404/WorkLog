package io.github.on404.worklog

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Work Log on the car's screen (Android Auto): an "at work" switch, a break switch, today's goal and the week.
 * Android Auto draws the screen itself, from Google's driving-safe templates.
 *
 * Android Auto runs apps like this one only when they were installed from Google Play (a private test
 * track is enough): with the APK from GitHub the screen stays away. See play/android-auto.md.
 */
class WorkLogCarService : CarAppService() {
    /** Only Google's own car hosts may connect; any app on the phone can try. */
    @SuppressLint("PrivateResource")         // Google's list of its hosts, the way its guide says to use it
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext)
            .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
            .build()

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = WorkCarScreen(carContext)
    }
}

class WorkCarScreen(car: CarContext) : Screen(car), DefaultLifecycleObserver {
    private val handler = Handler(Looper.getMainLooper())
    private val everyMinute = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 60_000)
        }
    }

    init { lifecycle.addObserver(this) }

    override fun onStart(owner: LifecycleOwner) { handler.postDelayed(everyMinute, 60_000) }
    override fun onStop(owner: LifecycleOwner) { handler.removeCallbacks(everyMinute) }

    private val app get() = carContext.applicationContext.localized()

    override fun onGetTemplate(): Template = CarView.template(app, CarStatus.now(app), ::setAtWork, ::setBreak)

    private fun setAtWork(on: Boolean) = say(CarView.setAtWork(app, on))
    private fun setBreak(on: Boolean) = say(CarView.setBreak(app, on))

    private fun say(text: String?) {
        if (text != null) CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()
        invalidate()
    }
}

/** What the car screen says right now. */
data class CarStatus(
    val atWork: Boolean,
    val onBreak: Boolean,
    val work: String,
    val pause: String?,
    val today: String,
    val left: String,
    val week: String
) {
    companion object {
        fun now(c: Context, now: LocalDateTime = LocalDateTime.now()): CarStatus {
            val sessions = WorkStore(c).all()
            val settings = SettingsStore(c)
            val active = sessions.activeSession(now.toEpochMillis())
            val onBreak = active == null && settings.profile.onBreak
            val time = DateTimeFormatter.ofPattern("HH:mm")
            val week = computeWeek(sessions, settings.load(), now)
            val pausedAt = if (onBreak) sessions.mapNotNull { it.checkOut }.maxOrNull() else null
            return CarStatus(
                atWork = active != null,
                onBreak = onBreak,
                work = active?.checkIn?.let { c.getString(R.string.tile_since, it.toLocalDateTime().format(time)) }
                    ?: c.getString(R.string.tile_not_at_work),
                pause = pausedAt?.let { c.getString(R.string.tile_since, it.toLocalDateTime().format(time)) },
                today = TodayText.worked(c, week),
                left = TodayText.left(c, week, active != null, now),
                week = formatDuration(week.workedMillis) + " " + c.getString(R.string.week_of_target, formatDuration(week.targetMillis))
            )
        }
    }
}

object CarView {
    /**
     * The rows and their titles never change, only the text under them: Android Auto then counts a new
     * version as an update. Anything else would use up the five screens an app may show in a row.
     */
    fun template(c: Context, s: CarStatus, onWork: (Boolean) -> Unit, onBreak: (Boolean) -> Unit): ListTemplate {
        fun row(title: Int, vararg lines: String?) = Row.Builder().setTitle(c.getString(title)).apply {
            lines.forEach { if (!it.isNullOrEmpty()) addText(it) }
        }
        val list = ItemList.Builder()
            .addItem(row(R.string.tile_at_work, s.work).setToggle(Toggle.Builder { onWork(it) }.setChecked(s.atWork).build()).build())
            .addItem(row(R.string.take_break, s.pause).setToggle(Toggle.Builder { onBreak(it) }.setChecked(s.onBreak).build()).build())
            .addItem(row(R.string.today_goal, s.today, s.left).build())
            .addItem(row(R.string.week_title, s.week).build())
            .build()
        @Suppress("DEPRECATION")            // setHeader needs a newer Android Auto than some cars have
        return ListTemplate.Builder()
            .setTitle(c.getString(R.string.app_name))
            .setHeaderAction(Action.APP_ICON)
            .setSingleList(list)
            .build()
    }

    /** The "at work" switch. Returns what to say. */
    fun setAtWork(c: Context, on: Boolean): String? = say(c, if (on) WorkActions.checkIn(c) else WorkActions.checkOut(c))

    /** The "break" switch: a break checks out, ending it checks in again. */
    fun setBreak(c: Context, on: Boolean): String? =
        if (on) say(c, WorkActions.startBreak(c)) ?: c.getString(R.string.status_not_checked_in)
        else say(c, WorkActions.checkIn(c))

    private fun say(c: Context, r: WorkActions.Result): String? {
        val time = DateTimeFormatter.ofPattern("HH:mm")
        return when (r) {
            is WorkActions.Result.CheckedIn ->
                c.getString(R.string.snack_checked_in_plain, r.session.checkIn!!.toLocalDateTime().format(time))
            is WorkActions.Result.CheckedOut ->
                c.getString(R.string.snack_checked_out, r.session.checkOut!!.toLocalDateTime().format(time), formatDuration(r.session.duration()))
            WorkActions.Result.Unchanged -> null
        }
    }
}

/** Today's goal in words, the same on the main page and in the car. */
object TodayText {
    fun worked(c: Context, week: WeekStatus): String = when {
        !week.isWorkDayToday -> c.getString(R.string.today_day_off, formatDuration(week.workedTodayMillis))
        week.weekDoneBeforeToday -> c.getString(R.string.today_only, formatDuration(week.workedTodayMillis))
        else -> c.getString(R.string.today_of_goal, formatDuration(week.workedTodayMillis), formatDuration(week.todayTargetMillis))
    }

    fun left(c: Context, week: WeekStatus, atWork: Boolean, now: LocalDateTime): String = when {
        !week.isWorkDayToday -> c.getString(R.string.day_off)
        week.weekDoneBeforeToday -> c.getString(R.string.week_goal_reached_line)
        week.todayReached -> if (week.workedTodayMillis - week.todayTargetMillis >= 60_000)
            c.getString(R.string.widget_today_extra, formatDuration(week.workedTodayMillis - week.todayTargetMillis))
            else c.getString(R.string.today_goal_reached_line)
        // at work: when the goal is reached if work goes on without a break
        atWork -> c.getString(R.string.widget_today_left_at, formatDurationUp(week.todayLeftMillis),
            now.plusSeconds(week.todayLeftMillis / 1000).format(DateTimeFormatter.ofPattern("HH:mm")))
        else -> c.getString(R.string.today_left_line, formatDurationUp(week.todayLeftMillis))
    }
}
