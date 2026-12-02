package io.github.on404.worklog

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Optional, off by default: check in when you arrive at a workplace and out when you leave.
 *
 * A workplace is a zone made of one or more spots (each a circle of the same size), so a campus
 * or a complex of buildings is covered as one place. You can have several workplaces, each
 * linked to a job. You are "at work" while you are inside any spot of any workplace; you are
 * checked out only when you have left all of them.
 *
 * Uses Google Play services geofencing. Only the spots are saved, on this phone; your location is
 * never stored or sent anywhere. Every automatic action shows a notification with Undo.
 */
object AutoCheckIn {
    private const val PREFS = "auto_check_in"
    const val NOTIFICATION_ID = 45
    /** Ignore leaving right after an automatic check-in (GPS jitter at the edge of the zone). */
    private const val DEBOUNCE_MS = 3 * 60_000L
    /** Walking between buildings of one complex can leave the zone briefly: continue the same entry. */
    private const val RESUME_MS = 10 * 60_000L
    const val MAX_PLACES = 10
    const val MAX_SPOTS = 10            // 10 x 10 stays within Android's 100 areas per app
    const val MIN_RADIUS = 50
    const val MAX_RADIUS = 1000

    data class Spot(val lat: Double, val lng: Double)
    data class Workplace(val id: Int, val name: String, val spots: List<Spot>, val radius: Int = 200, val job: Int = 0)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(c: Context): Boolean = prefs(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit { putBoolean("enabled", on) }

    // ---------------- workplaces ----------------

    fun places(c: Context): List<Workplace> {
        val p = prefs(c)
        val raw = p.getString("places", null)
        if (raw == null && p.contains("lat")) {       // 3.0-3.2: one place
            val old = Workplace(
                1, c.getString(R.string.workplace_default_name),
                listOf(Spot(java.lang.Double.longBitsToDouble(p.getLong("lat", 0)), java.lang.Double.longBitsToDouble(p.getLong("lng", 0)))),
                p.getInt("radius", 200).coerceIn(MIN_RADIUS, MAX_RADIUS)
            )
            savePlaces(c, listOf(old))
            p.edit { remove("lat"); remove("lng"); remove("radius") }
            return listOf(old)
        }
        return (raw ?: "").lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 5) return@mapNotNull null
            val id = f[0].toIntOrNull() ?: return@mapNotNull null
            val spots = f[4].split(';').mapNotNull { s ->
                val ll = s.split(',')
                val lat = ll.getOrNull(0)?.toDoubleOrNull()
                val lng = ll.getOrNull(1)?.toDoubleOrNull()
                if (lat == null || lng == null || !validLatLng(lat, lng)) null else Spot(lat, lng)
            }.take(MAX_SPOTS)
            Workplace(id, f[1], spots, (f[2].toIntOrNull() ?: 200).coerceIn(MIN_RADIUS, MAX_RADIUS), f[3].toIntOrNull() ?: 0)
        }.take(MAX_PLACES)
    }

    fun savePlaces(c: Context, list: List<Workplace>) = prefs(c).edit {
        putString("places", list.take(MAX_PLACES).joinToString("\n") { w ->
            listOf(
                w.id, w.name.replace('\t', ' ').replace('\n', ' ').take(40), w.radius, w.job,
                w.spots.take(MAX_SPOTS).joinToString(";") { String.format(Locale.US, "%.6f,%.6f", it.lat, it.lng) }
            ).joinToString("\t")
        })
    }

    /** Saves a workplace (id 0 = new). Returns its id. */
    fun upsert(c: Context, w: Workplace): Int {
        val list = places(c)
        val id = if (w.id == 0) (list.maxOfOrNull { it.id } ?: 0) + 1 else w.id
        val saved = w.copy(id = id)
        savePlaces(c, if (list.any { it.id == id }) list.map { if (it.id == id) saved else it } else list + saved)
        return id
    }

    fun remove(c: Context, id: Int) = savePlaces(c, places(c).filterNot { it.id == id })

    fun validLatLng(lat: Double, lng: Double) = lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)

    /** "32.0853, 34.7818" (as copied from a map app), also with spaces or degree signs. */
    fun parseCoordinates(text: String): Spot? {
        val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(text.replace(',', ' ').replace('°', ' ')).map { it.value.toDouble() }.toList()
        if (nums.size != 2) return null
        return if (validLatLng(nums[0], nums[1])) Spot(nums[0], nums[1]) else null
    }

    // ---------------- permissions and registration ----------------

    fun isAvailable(c: Context): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS

    fun hasForegroundPermission(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Android 10+ needs "Allow all the time" to notice arriving / leaving while the app is closed. */
    fun hasBackgroundPermission(c: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasSpots(c: Context) = places(c).any { it.spots.isNotEmpty() }

    fun isReady(c: Context) = isEnabled(c) && hasSpots(c) && hasForegroundPermission(c) && hasBackgroundPermission(c)

    private fun geofenceIntent(c: Context): PendingIntent {
        // Google Play services adds the event to this intent, so it must be mutable (explicit, our own receiver).
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(c, 4500, Intent(c, GeofenceReceiver::class.java), flags)
    }

    /** What is registered now, so an unchanged setup isn't sent to Google Play services again. */
    private fun setupKey(c: Context) = places(c).toString() + Eco.isOn(c)

    /** Sets up (or removes) the zones to match the settings. Safe to call any time. */
    @SuppressLint("MissingPermission") // checked in isReady()
    fun register(c: Context, force: Boolean = false) {
        if (!isAvailable(c)) return
        val client = LocationServices.getGeofencingClient(c)
        if (!isReady(c)) {
            client.removeGeofences(geofenceIntent(c))
            prefs(c).edit { remove("registered") }
            return
        }
        val key = setupKey(c)
        if (!force && prefs(c).getString("registered", null) == key) return
        // Battery saver mode: Android may batch location work longer
        val responsiveness = if (Eco.isOn(c)) 5 * 60_000 else 3 * 60_000
        val fences = places(c).flatMap { w ->
            w.spots.mapIndexed { i, s ->
                Geofence.Builder()
                    .setRequestId("w${w.id}_$i")
                    .setCircularRegion(s.lat, s.lng, w.radius.toFloat())
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                    .setNotificationResponsiveness(responsiveness)
                    .build()
            }
        }.take(100)
        if (fences.isEmpty()) return
        client.removeGeofences(geofenceIntent(c))
        // Zones changed: start from "outside"; Android tells us again when we arrive
        prefs(c).edit { remove("inside") }
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(0)       // no check-in just because you are there when you turn it on
            .addGeofences(fences)
            .build()
        try {
            client.addGeofences(request, geofenceIntent(c))
                .addOnSuccessListener { prefs(c).edit { putString("registered", key) } }
        } catch (e: SecurityException) {
            // permission was taken away: nothing to do until it is given again
        }
    }

    /** After a restart Android has forgotten the zones: register them again. */
    fun forgetRegistration(c: Context) = prefs(c).edit { remove("registered") }

    /** Finds where the phone is now (to add it as a spot). */
    @SuppressLint("MissingPermission") // only called after the permission was given
    fun currentLocation(c: Context, done: (Location?) -> Unit) {
        if (!hasForegroundPermission(c)) return done(null)
        val cts = CancellationTokenSource()
        LocationServices.getFusedLocationProviderClient(c)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
            .addOnSuccessListener { done(it) }
            .addOnFailureListener { done(null) }
    }

    // ---------------- arriving and leaving ----------------

    /** Single-zone form (also used by tests). */
    fun onTransition(c: Context, enter: Boolean, now: Long = System.currentTimeMillis()): Boolean =
        onTransition(c, enter, listOf("w0_0"), now)

    /**
     * Arrived at (enter) or left (exit) the spots [ids]. Checks in when you are inside any spot,
     * out when you have left all of them. Returns true if something changed.
     */
    fun onTransition(c: Context, enter: Boolean, ids: List<String>, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(c)
        val inside = (p.getStringSet("inside", emptySet()) ?: emptySet()).toMutableSet()
        if (enter) inside += ids else inside -= ids.toSet()
        p.edit { putStringSet("inside", inside) }

        val store = WorkStore(c)
        val active = store.activeSession()
        val lastAt = p.getLong("last_auto_at", 0)
        val lastKind = p.getString("undo_kind", "")
        val result: Pair<String, WorkSession>? = when {
            enter && active == null -> {
                // back within a few minutes of an automatic check-out (e.g. between buildings): same entry goes on
                val last = store.all().firstOrNull { it.id == p.getLong("undo_id", -1) }
                if (lastKind == "out" && now - lastAt in 0 until RESUME_MS && last != null && last.checkOut == lastAt) {
                    store.update(last.copy(checkOut = null))
                    AppSync.onDataChanged(c)
                    "resume" to last
                } else {
                    val job = places(c).firstOrNull { w -> ids.any { it.startsWith("w${w.id}_") } }?.job ?: 0
                    val s = store.put(WorkSession(0, now, null, job = job))
                    AppSync.onDataChanged(c)
                    "in" to s
                }
            }
            !enter && inside.isEmpty() && active != null && now - (active.checkIn ?: now) >= DEBOUNCE_MS -> {
                val r = WorkActions.checkOut(c, now)
                (r as? WorkActions.Result.CheckedOut)?.let { "out" to it.session }
            }
            else -> null
        }
        val (kind, session) = result ?: return false
        p.edit {
            putLong("last_auto_at", now)
            putLong("undo_id", session.id)
            putString("undo_kind", kind)
            putLong("undo_time", now)
        }
        if (kind != "resume") notify(c, kind == "in", session, now)
        return true
    }

    /** Undo the last automatic check-in / check-out, if it is still as it was. */
    fun undo(c: Context): Boolean {
        val p = prefs(c)
        val id = p.getLong("undo_id", -1)
        val time = p.getLong("undo_time", -1)
        val kind = p.getString("undo_kind", null)
        p.edit { remove("undo_id"); remove("undo_time"); remove("undo_kind") }
        Channels.cancel(c, NOTIFICATION_ID)
        val store = WorkStore(c)
        val s = store.all().firstOrNull { it.id == id } ?: return false
        val changed = when (kind) {
            "in" -> if (s.checkIn == time && s.checkOut == null) { store.delete(id); true } else false
            "out" -> if (s.checkOut == time) { store.update(s.copy(checkOut = null)); true } else false
            else -> false
        }
        if (changed) AppSync.onDataChanged(c)
        return changed
    }

    private fun notify(c: Context, checkedIn: Boolean, s: WorkSession, now: Long) {
        Channels.ensure(c)
        val time = now.toLocalDateTime().format(DateTimeFormatter.ofPattern("HH:mm"))
        val title = c.getString(if (checkedIn) R.string.auto_checked_in_title else R.string.auto_checked_out_title)
        val text = if (checkedIn) c.getString(R.string.auto_checked_in_text, time)
        else c.getString(R.string.auto_checked_out_text, time, formatDuration(s.duration(now)))
        val n = NotificationCompat.Builder(c, Channels.AUTO)
            .setSmallIcon(R.drawable.ic_stat_location)
            .setColor(ContextCompat.getColor(c, R.color.launcher_bg))
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(Channels.openApp(c, MainActivity.PAGE_ENTRIES))
            .addAction(0, c.getString(R.string.undo), Channels.action(c, WidgetActionReceiver.ACTION_UNDO_AUTO, 14))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(Channels.publicVersion(c, Channels.AUTO, R.drawable.ic_stat_location, title))
            .build()
        Channels.post(c, NOTIFICATION_ID, n)
    }
}

/** Google Play services calls this when you arrive at or leave a spot. Not exported. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext.localized()
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            // Location was turned off: Android removed the zones. Set them up again next time we can.
            if (event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) AutoCheckIn.register(c, force = true)
            return
        }
        if (!AutoCheckIn.isEnabled(c)) return
        val ids = event.triggeringGeofences?.map { it.requestId }.orEmpty()
        when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> AutoCheckIn.onTransition(c, enter = true, ids = ids)
            Geofence.GEOFENCE_TRANSITION_EXIT -> AutoCheckIn.onTransition(c, enter = false, ids = ids)
        }
    }
}
