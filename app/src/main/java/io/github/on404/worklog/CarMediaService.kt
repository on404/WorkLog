package io.github.on404.worklog

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.service.media.MediaBrowserService
import java.security.MessageDigest

/**
 * Work Log in the car without Google Play: Android Auto runs media apps from "Unknown sources", so this shows
 * check in, check out and break as the items of a media app. It plays nothing and never takes the sound.
 *
 * Only in the "car" build, for personal use (see play/android-auto.md). It is not declared in the normal app.
 */
class CarMediaService : MediaBrowserService() {
    private lateinit var session: MediaSession
    private val handler = Handler(Looper.getMainLooper())
    private val everyMinute = object : Runnable {
        override fun run() {
            refresh(null)
            handler.postDelayed(this, 60_000)
        }
    }

    private val app get() = applicationContext.localized()

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "WorkLogCar")
        session.setCallback(object : MediaSession.Callback() {
            // Only a tap on one of our own items or buttons does something. Android Auto sends "play" by itself
            // when the car connects, and steering wheels have a play button: neither may check anyone in.
            override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = act(mediaId)
            override fun onCustomAction(action: String, extras: Bundle?) = act(action)
            override fun onPlay() = refresh(null)
        }, handler)
        sessionToken = session.sessionToken
        refresh(null)
        handler.postDelayed(everyMinute, 60_000)
    }

    override fun onDestroy() {
        handler.removeCallbacks(everyMinute)
        session.release()
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? =
        if (clientUid == Process.myUid() || CarMedia.isAndroidAuto(this, clientPackageName)) BrowserRoot(CarMedia.ROOT, null) else null

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        result.sendResult(CarMedia.children(app, parentId).toMutableList())
    }

    private fun act(id: String?) {
        val said = CarMedia.act(app, id)
        session.isActive = true
        refresh(said)
    }

    /** The "now playing" page shows the status, with check in / out and break as its buttons. */
    private fun refresh(said: String?) {
        val c = app
        val s = CarStatus.now(c)
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "status")
            .putString(MediaMetadata.METADATA_KEY_TITLE, said ?: CarMedia.status(c, s))
            .putString(MediaMetadata.METADATA_KEY_ARTIST, s.today)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, s.left)
            .build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_FROM_MEDIA_ID)
            .setState(PlaybackState.STATE_PAUSED, 0, 0f)
            .apply {
                CarMedia.actions(c, s).forEach { a ->
                    addCustomAction(PlaybackState.CustomAction.Builder(a.id, a.title, a.icon).build())
                }
            }
            .build())
        notifyChildrenChanged(CarMedia.TAB)
    }
}

object CarMedia {
    const val ROOT = "root"
    const val TAB = "work"
    const val IN = "in"
    const val OUT = "out"
    const val BREAK = "break"
    private const val ANDROID_AUTO = "com.google.android.projection.gearhead"

    class Act(val id: String, val title: String, val icon: Int)

    /** What can be done now. Each says exactly what it does, so a tap on an old list can't do the opposite. */
    fun actions(c: Context, s: CarStatus): List<Act> = when {
        s.atWork -> listOf(
            Act(OUT, c.getString(R.string.action_check_out), R.drawable.ic_logout),
            Act(BREAK, c.getString(R.string.take_break), R.drawable.ic_coffee))
        s.onBreak -> listOf(Act(IN, c.getString(R.string.car_end_break), R.drawable.ic_login))
        else -> listOf(Act(IN, c.getString(R.string.action_check_in), R.drawable.ic_login))
    }

    fun status(c: Context, s: CarStatus): String = when {
        s.atWork -> c.getString(R.string.tile_at_work) + " · " + s.work
        s.onBreak -> c.getString(R.string.take_break) + (s.pause?.let { " · $it" } ?: "")
        else -> s.work
    }

    fun children(c: Context, parent: String): List<MediaItem> {
        fun item(id: String, title: String, text: String?, flag: Int) =
            MediaItem(MediaDescription.Builder().setMediaId(id).setTitle(title).setSubtitle(text).build(), flag)
        if (parent == ROOT) return listOf(item(TAB, c.getString(R.string.app_name), null, MediaItem.FLAG_BROWSABLE))
        if (parent != TAB) return emptyList()
        val s = CarStatus.now(c)
        return actions(c, s).mapIndexed { i, a -> item(a.id, a.title, if (i == 0) status(c, s) else null, MediaItem.FLAG_PLAYABLE) } +
            item("today", s.today, s.left, MediaItem.FLAG_PLAYABLE) +
            item("week", c.getString(R.string.week_title), s.week, MediaItem.FLAG_PLAYABLE)
    }

    /** Does what was tapped and returns what to say; the other items only show the status. */
    fun act(c: Context, id: String?): String? = when (id) {
        IN -> CarView.setAtWork(c, true)
        OUT -> CarView.setAtWork(c, false)
        BREAK -> CarView.setBreak(c, true)
        else -> null
    }

    /** Is this really Google's Android Auto? By its signature, from the car library's own list. */
    @SuppressLint("PrivateResource")
    fun isAndroidAuto(c: Context, pkg: String): Boolean = pkg == ANDROID_AUTO && signers(c, pkg).any { it in knownSigners(c) }

    @SuppressLint("PrivateResource")
    fun knownSigners(c: Context): Set<String> =
        c.resources.getStringArray(androidx.car.app.R.array.hosts_allowlist_sample)
            .map { line -> line.split(",").map { it.trim() } }
            .filter { ANDROID_AUTO in it }
            .flatMap { parts -> parts.filter { it != ANDROID_AUTO }.map { it.replace(":", "").replace(" ", "").lowercase() } }
            .toSet()

    @Suppress("DEPRECATION")
    @SuppressLint("PackageManagerGetSignatures")
    private fun signers(c: Context, pkg: String): List<String> = runCatching {
        val pm = c.packageManager
        val all = if (Build.VERSION.SDK_INT >= 28)
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        all.orEmpty().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        }
    }.getOrDefault(emptyList())
}
