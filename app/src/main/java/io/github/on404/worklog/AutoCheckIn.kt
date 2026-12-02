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

/**
 * Optional, off by default: check in when you arrive at your workplace and out when you leave.
 * Uses Google Play services geofencing. Only the workplace position is saved, on this phone;
 * your location is never stored or sent anywhere. Every automatic action shows a notification
 * with an Undo button.
 */
object AutoCheckIn {
    private const val PREFS = "auto_check_in"
    private const val GEOFENCE_ID = "workplace"
    const val NOTIFICATION_ID = 45
    /** Ignore a leave/arrive right after an automatic action (GPS jitter at the edge of the area). */
    private const val DEBOUNCE_MS = 3 * 60_000L
    val RADII = listOf(100, 200, 400)

    data class Place(val lat: Double, val lng: Double, val radius: Int)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(c: Context): Boolean = prefs(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit { putBoolean("enabled", on) }

    fun place(c: Context): Place? {
        val p = prefs(c)
        if (!p.contains("lat")) return null
        return Place(
            java.lang.Double.longBitsToDouble(p.getLong("lat", 0)),
            java.lang.Double.longBitsToDouble(p.getLong("lng", 0)),
            p.getInt("radius", 200)
        )
    }

    fun savePlace(c: Context, place: Place) = prefs(c).edit {
        putLong("lat", java.lang.Double.doubleToRawLongBits(place.lat))
        putLong("lng", java.lang.Double.doubleToRawLongBits(place.lng))
        putInt("radius", place.radius)
    }

    fun setRadius(c: Context, radius: Int) {
        val p = place(c) ?: return
        savePlace(c, p.copy(radius = radius))
    }

    fun isAvailable(c: Context): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS

    fun hasForegroundPermission(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Android 10+ needs "Allow all the time" to notice arriving / leaving while the app is closed. */
    fun hasBackgroundPermission(c: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isReady(c: Context) = isEnabled(c) && place(c) != null && hasForegroundPermission(c) && hasBackgroundPermission(c)

    private fun geofenceIntent(c: Context): PendingIntent {
        // Google Play services adds the event to this intent, so it must be mutable (explicit, our own receiver).
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(c, 4500, Intent(c, GeofenceReceiver::class.java), flags)
    }

    /** Sets up (or removes) the workplace area to match the settings. Safe to call any time. */
    @SuppressLint("MissingPermission") // checked in isReady()
    fun register(c: Context) {
        if (!isAvailable(c)) return
        val client = LocationServices.getGeofencingClient(c)
        if (!isReady(c)) {
            client.removeGeofences(geofenceIntent(c))
            return
        }
        val p = place(c) ?: return
        val fence = Geofence.Builder()
            .setRequestId(GEOFENCE_ID)
            .setCircularRegion(p.lat, p.lng, p.radius.toFloat())
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
            // up to 3 minutes' delay lets Android batch location work: much less battery
            .setNotificationResponsiveness(3 * 60_000)
            .build()
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(0)       // no check-in just because you are there when you turn it on
            .addGeofence(fence)
            .build()
        try {
            client.addGeofences(request, geofenceIntent(c))
        } catch (e: SecurityException) {
            // permission was taken away: nothing to do until it is given again
        }
    }

    /** Finds where the phone is now (to save it as the workplace). */
    @SuppressLint("MissingPermission") // only called after the permission was given
    fun currentLocation(c: Context, done: (Location?) -> Unit) {
        if (!hasForegroundPermission(c)) return done(null)
        val cts = CancellationTokenSource()
        LocationServices.getFusedLocationProviderClient(c)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
            .addOnSuccessListener { done(it) }
            .addOnFailureListener { done(null) }
    }

    /**
     * Arrived at (enter = true) or left the workplace. Checks in / out if that makes sense,
     * and shows what happened with an Undo button. Returns true if something changed.
     */
    fun onTransition(c: Context, enter: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(c)
        if (now - p.getLong("last_auto_at", 0) in 0 until DEBOUNCE_MS) return false
        val store = WorkStore(c)
        val active = store.activeSession()
        val result = when {
            enter && active == null -> WorkActions.checkIn(c, now)
            !enter && active != null && now - (active.checkIn ?: now) >= DEBOUNCE_MS -> WorkActions.checkOut(c, now)
            else -> WorkActions.Result.Unchanged
        }
        val session = when (result) {
            is WorkActions.Result.CheckedIn -> result.session
            is WorkActions.Result.CheckedOut -> result.session
            WorkActions.Result.Unchanged -> return false
        }
        p.edit {
            putLong("last_auto_at", now)
            putLong("undo_id", session.id)
            putBoolean("undo_was_in", enter)
            putLong("undo_time", now)
        }
        notify(c, enter, session, now)
        return true
    }

    /** Undo the last automatic check-in / check-out, if it is still as it was. */
    fun undo(c: Context): Boolean {
        val p = prefs(c)
        val id = p.getLong("undo_id", -1)
        val time = p.getLong("undo_time", -1)
        val wasIn = p.getBoolean("undo_was_in", true)
        p.edit { remove("undo_id"); remove("undo_time") }
        Channels.cancel(c, NOTIFICATION_ID)
        val store = WorkStore(c)
        val s = store.all().firstOrNull { it.id == id } ?: return false
        val changed = if (wasIn) {
            if (s.checkIn == time && s.checkOut == null) { store.delete(id); true } else false
        } else {
            if (s.checkOut == time) { store.update(s.copy(checkOut = null)); true } else false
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

/** Google Play services calls this when you arrive at or leave the workplace. Not exported. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext.localized()
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            // Location was turned off: Android removed the area. Set it up again next time we can.
            if (event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) AutoCheckIn.register(c)
            return
        }
        if (!AutoCheckIn.isEnabled(c)) return
        when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> AutoCheckIn.onTransition(c, enter = true)
            Geofence.GEOFENCE_TRANSITION_EXIT -> AutoCheckIn.onTransition(c, enter = false)
        }
    }
}
