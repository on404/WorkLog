package io.github.on404.worklog.wear

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import java.time.Instant

/**
 * Today's hours on the watch face. While at work the watch face counts the time up by itself,
 * so nothing has to wake up to refresh it.
 */
class TodayComplication : ComplicationDataSourceService() {

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        listener.onComplicationData(build(request.complicationType, Watch.status(this), System.currentTimeMillis()))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        build(type, Watch.Status(true, 0, 3 * 3_600_000L + 20 * 60_000L, 20 * 3_600_000L, 42 * 3_600_000L), 0)

    private fun build(type: ComplicationType, s: Watch.Status, now: Long): ComplicationData? {
        val title = PlainComplicationText.Builder(getString(R.string.complication_title)).build()
        val desc = PlainComplicationText.Builder(getString(R.string.complication_desc)).build()
        val total = s.today + s.running(now)
        // at work: count up from (check-in − what was done earlier today)
        val text = if (s.atWork)
            TimeDifferenceComplicationText.Builder(TimeDifferenceStyle.STOPWATCH, CountUpTimeReference(Instant.ofEpochMilli(s.since - s.today))).build()
        else PlainComplicationText.Builder(if (s.known) Watch.duration(total) else "–").build()
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text, desc).setTitle(title).build()
            ComplicationType.RANGED_VALUE -> {
                val goal = (s.weekTarget / 5).coerceAtLeast(3_600_000L)
                RangedValueComplicationData.Builder((total.toFloat() / 60_000f).coerceAtMost(goal / 60_000f), 0f, goal / 60_000f, desc)
                    .setText(text).setTitle(title).build()
            }
            else -> null
        }
    }

    companion object {
        fun refresh(c: Context) = try {
            ComplicationDataSourceUpdateRequester.create(c, ComponentName(c, TodayComplication::class.java)).requestUpdateAll()
        } catch (e: Exception) { }
    }
}
