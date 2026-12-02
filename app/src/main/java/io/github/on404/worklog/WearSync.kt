package io.github.on404.worklog

import android.content.Context
import androidx.core.content.edit
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.time.LocalDateTime

/**
 * Keeps the Wear OS tile up to date. Nothing is sent until a watch with WorkLog has said hello,
 * and only when what the watch shows has changed — no work at all for people without a watch.
 * Both apps carry the same name and signature, so Android only lets this app's watch half talk to it.
 */
object WearSync {
    const val PATH_STATUS = "/worklog/status"
    const val PATH_TOGGLE = "/worklog/toggle"
    const val PATH_HELLO = "/worklog/hello"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("wear", Context.MODE_PRIVATE)

    fun hasWatch(c: Context) = prefs(c).getBoolean("seen", false)

    fun onWatchSeen(c: Context) {
        prefs(c).edit { putBoolean("seen", true); remove("last") }
        push(c)
    }

    fun push(c: Context) {
        if (!hasWatch(c)) return
        try {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) != ConnectionResult.SUCCESS) return
            val sessions = WorkStore(c).all()
            val active = sessions.activeSession()
            val week = computeWeek(sessions, SettingsStore(c).load(), LocalDateTime.now())
            val since = active?.checkIn ?: 0L
            // Everything but the running time: the watch counts the seconds itself
            val doneToday = week.workedTodayMillis - (active?.duration() ?: 0L)
            val doneWeek = week.workedMillis - (active?.duration() ?: 0L)
            val key = "$since|${doneToday / 60_000}|${doneWeek / 60_000}|${week.targetMillis}|${week.todayTargetMillis}"
            if (prefs(c).getString("last", "") == key) return
            prefs(c).edit { putString("last", key) }
            val req = PutDataMapRequest.create(PATH_STATUS).apply {
                dataMap.putLong("since", since)
                dataMap.putLong("today", doneToday.coerceAtLeast(0))
                dataMap.putLong("week", doneWeek.coerceAtLeast(0))
                dataMap.putLong("weekTarget", week.targetMillis)
                dataMap.putLong("todayTarget", week.todayTargetMillis)
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(c).putDataItem(req)
        } catch (e: Exception) {
            // a watch is a bonus: never let it disturb the phone app
        }
    }
}

/** Messages from the watch: "hello" (a watch is there) and "toggle" (check in / out from the tile). */
class WearListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val c = applicationContext
        when (event.path) {
            WearSync.PATH_HELLO -> WearSync.onWatchSeen(c)
            WearSync.PATH_TOGGLE -> {
                if (!WearSync.hasWatch(c)) WearSync.onWatchSeen(c)
                WorkActions.toggle(c)           // brings the phone, widgets and watch up to date
            }
        }
    }
}
