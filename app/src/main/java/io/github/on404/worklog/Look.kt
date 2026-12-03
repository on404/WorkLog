package io.github.on404.worklog

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.color.DynamicColors

/**
 * The app's colours. Normally the WorkLog purple; with "Colours from my wallpaper" (Android 12+)
 * every coloured part — header, cards, chips, progress, calendar, charts, page dots, widgets —
 * takes the phone's wallpaper colours. Green / red for in / out keep their meaning.
 */
object Look {
    fun isOn(c: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SettingsStore(c).profile.wallpaperColors

    /** Call before super.onCreate. */
    fun apply(a: AppCompatActivity) {
        if (!isOn(a)) return
        DynamicColors.applyToActivityIfAvailable(a)                   // Material parts: switches, buttons, dialogs
        a.theme.applyStyle(R.style.ThemeOverlay_WorkLog_Wallpaper, true)   // the app's own colours
    }

    /** A context with the app's colours, for drawing outside an activity (widgets). */
    fun themed(c: Context): Context = ContextThemeWrapper(c.applicationContext, R.style.Theme_WorkLog).also {
        if (isOn(c)) it.theme.applyStyle(R.style.ThemeOverlay_WorkLog_Wallpaper, true)
    }

    fun color(c: Context, @AttrRes attr: Int, fallback: Int): Int {
        val v = TypedValue()
        return if (c.theme.resolveAttribute(attr, v, true)) {
            if (v.resourceId != 0) ContextCompat.getColor(c, v.resourceId) else v.data
        } else ContextCompat.getColor(c, fallback)
    }

    fun accent(c: Context) = color(c, R.attr.wlAccent, R.color.accent_text)

    /** The main page's coloured header (the gradient is set here: older Androids can't theme it in XML). */
    fun header(v: View) {
        if (!isOn(v.context)) return
        val r = 32 * v.resources.displayMetrics.density
        v.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(color(v.context, R.attr.wlHeaderStart, R.color.header_start), color(v.context, R.attr.wlHeaderEnd, R.color.header_end))
        ).apply { cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) }
    }

    /** Widgets: background, big numbers and progress bars in the wallpaper colours. */
    fun widget(c: Context, v: RemoteViews) {
        if (!isOn(c) || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val t = themed(c)
        val accent = color(t, R.attr.wlAccent, R.color.accent_text)
        val track = ColorStateList.valueOf(color(t, R.attr.wlTrack, R.color.ring_track))
        v.setColorStateList(android.R.id.background, "setBackgroundTintList", ColorStateList.valueOf(color(t, R.attr.wlCard, R.color.card)))
        for (id in intArrayOf(R.id.w_today_big, R.id.w_entries_total, R.id.w_month_percent, R.id.w_week_worked)) v.setTextColor(id, accent)
        for (id in intArrayOf(R.id.w_today_progress, R.id.w_month_progress, R.id.w_week_progress)) {
            v.setColorStateList(id, "setProgressTintList", ColorStateList.valueOf(accent))
            v.setColorStateList(id, "setProgressBackgroundTintList", track)
        }
        v.setColorStateList(R.id.w_today_progress_done, "setProgressBackgroundTintList", track)
    }
}
