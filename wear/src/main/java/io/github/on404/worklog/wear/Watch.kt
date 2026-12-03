package io.github.on404.worklog.wear

import android.content.Context
import androidx.core.content.edit
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.Wearable
import java.text.DateFormat
import java.util.Date

/** What the phone last told us, plus talking to the phone. All entries live on the phone. */
object Watch {
    private const val PATH_TOGGLE = "/worklog/toggle"
    private const val PATH_HELLO = "/worklog/hello"
    const val PATH_STATUS = "/worklog/status"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("status", Context.MODE_PRIVATE)

    data class Status(
        val known: Boolean, val since: Long, val today: Long, val week: Long, val weekTarget: Long
    ) {
        val atWork get() = since > 0
        fun running(now: Long) = if (since > 0) (now - since).coerceAtLeast(0) else 0
    }

    fun status(c: Context): Status {
        val p = prefs(c)
        return Status(p.contains("since"), p.getLong("since", 0), p.getLong("today", 0), p.getLong("week", 0), p.getLong("weekTarget", 0))
    }

    fun save(c: Context, since: Long, today: Long, week: Long, weekTarget: Long) {
        prefs(c).edit {
            putLong("since", since); putLong("today", today); putLong("week", week); putLong("weekTarget", weekTarget)
        }
        refreshTile(c)
    }

    fun refreshTile(c: Context) {
        TileService.getUpdater(c).requestUpdate(WorkTile::class.java)
        TodayComplication.refresh(c)
    }

    /** Check in / out on the phone. Shown at once here; the phone's answer corrects it if needed. */
    fun toggle(c: Context, done: (Boolean) -> Unit) {
        send(c, PATH_TOGGLE) { ok ->
            if (ok) {
                val s = status(c)
                val now = System.currentTimeMillis()
                if (s.atWork) save(c, 0, s.today + s.running(now), s.week + s.running(now), s.weekTarget)
                else save(c, now, s.today, s.week, s.weekTarget)
            }
            done(ok)
        }
    }

    /** Lets the phone know a watch is here (it sends nothing until then). At most every 10 minutes. */
    fun helloIfNeeded(c: Context) {
        if (status(c).known) return
        val last = prefs(c).getLong("hello", 0)
        if (System.currentTimeMillis() - last < 10 * 60_000) return
        prefs(c).edit { putLong("hello", System.currentTimeMillis()) }
        send(c, PATH_HELLO) {}
    }

    private fun send(c: Context, path: String, done: (Boolean) -> Unit) {
        val app = c.applicationContext
        Wearable.getNodeClient(app).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) return@addOnSuccessListener done(false)
                var left = nodes.size
                var any = false
                nodes.forEach { n ->
                    Wearable.getMessageClient(app).sendMessage(n.id, path, ByteArray(0))
                        .addOnCompleteListener { t ->
                            if (t.isSuccessful) any = true
                            if (--left == 0) done(any)
                        }
                }
            }
            .addOnFailureListener { done(false) }
    }

    fun duration(ms: Long): String {
        val m = ms / 60_000
        return String.format(java.util.Locale.US, "%d:%02d", m / 60, m % 60)
    }

    fun time(c: Context, at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
}
