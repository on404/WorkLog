package io.github.on404.worklog.wear

import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.protolayout.TypeBuilders
import androidx.wear.protolayout.expression.DynamicBuilders
import com.google.common.util.concurrent.ListenableFuture
import java.time.Instant

/**
 * The WorkLog tile: at work or not, today's hours, and a round button that checks in / out
 * on the phone. While at work today's hours count up on the watch itself (no redraws needed);
 * otherwise it is redrawn only when the phone sends news.
 */
class WorkTile : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        Watch.helloIfNeeded(this)
        val s = Watch.status(this)
        val now = System.currentTimeMillis()
        val line1 = when {
            !s.known -> getString(R.string.open_phone)
            s.atWork -> getString(R.string.at_work_since, Watch.time(this, s.since))
            else -> getString(R.string.not_at_work)
        }
        val line2 = if (s.known) getString(R.string.today, Watch.duration(s.today + s.running(now))) else ""
        val todayText = if (s.atWork) liveToday(s, now) else text(line2, 13f, 0xFFB0B0B0.toInt(), bold = false)
        val color = getColor(if (s.atWork) R.color.check_out else R.color.check_in)

        val button = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(76f)).setHeight(dp(76f))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(color))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(38f)).build())
                            .build()
                    )
                    .setClickable(
                        ModifiersBuilders.Clickable.Builder()
                            .setId("toggle")
                            .setOnClick(
                                ActionBuilders.LaunchAction.Builder()
                                    .setAndroidActivity(
                                        ActionBuilders.AndroidActivity.Builder()
                                            .setPackageName(packageName)
                                            .setClassName(WatchActivity::class.java.name)
                                            .addKeyToExtraMapping(
                                                WatchActivity.EXTRA_TOGGLE,
                                                ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build()
                                            )
                                            .build()
                                    )
                                    .build()
                            )
                            .build()
                    )
                    .setSemantics(
                        ModifiersBuilders.Semantics.Builder()
                            .setContentDescription(getString(if (s.atWork) R.string.check_out else R.string.check_in))
                            .build()
                    )
                    .build()
            )
            .addContent(text(getString(if (s.atWork) R.string.btn_out else R.string.btn_in), 16f, 0xFFFFFFFF.toInt(), bold = true))
            .build()

        val column = LayoutElementBuilders.Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(line1, 14f, 0xFFFFFFFF.toInt(), bold = false))
            .addContent(todayText)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(8f)).build())
            .addContent(button)
            .build()

        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(column)
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES)
            .setFreshnessIntervalMillis(0L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
            .build()
        return CallbackToFutureAdapter.getFuture { it.set(tile); "tile" }
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        val res = ResourceBuilders.Resources.Builder().setVersion(RESOURCES).build()
        return CallbackToFutureAdapter.getFuture { it.set(res); "resources" }
    }

    /** "Today 3:20" that keeps counting on the watch: check-in time + what was done before today's entry. */
    private fun liveToday(s: Watch.Status, now: Long): LayoutElementBuilders.LayoutElement {
        val doneMin = (s.today / 60_000).toInt()
        val minutes = DynamicBuilders.DynamicInstant.withSecondsPrecision(Instant.ofEpochMilli(s.since))
            .durationUntil(DynamicBuilders.DynamicInstant.platformTimeWithSecondsPrecision())
            .toIntMinutes()
            .plus(doneMin)
        val mins = minutes.rem(60)
        val twoDigits = DynamicBuilders.DynamicString.onCondition(mins.lt(10))
            .use(DynamicBuilders.DynamicString.constant("0").concat(mins.format()))
            .elseUse(mins.format())
        val clock = minutes.div(60).format()
            .concat(DynamicBuilders.DynamicString.constant(":"))
            .concat(twoDigits)
        val label = getString(R.string.today, "")
        return LayoutElementBuilders.Row.Builder()
            .addContent(text(label, 13f, 0xFFB0B0B0.toInt(), bold = false))
            .addContent(
                LayoutElementBuilders.Text.Builder()
                    .setText(TypeBuilders.StringProp.Builder(Watch.duration(s.today + s.running(now))).setDynamicValue(clock).build())
                    .setLayoutConstraintsForDynamicText(TypeBuilders.StringLayoutConstraint.Builder("00:00").build())
                    .setFontStyle(
                        LayoutElementBuilders.FontStyle.Builder()
                            .setSize(sp(13f))
                            .setColor(argb(0xFFB0B0B0.toInt()))
                            .build()
                    )
                    .build()
            )
            .build()
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) =
        LayoutElementBuilders.Text.Builder()
            .setText(value)
            .setMaxLines(2)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                    .build()
            )
            .build()

    companion object {
        private const val RESOURCES = "1"
    }
}
