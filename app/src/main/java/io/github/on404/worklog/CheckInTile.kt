package io.github.on404.worklog

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import java.time.format.DateTimeFormatter

/**
 * Quick Settings tile (Android 7+): tap to check in or out from the notification shade.
 * On a locked phone it asks to unlock first, so nobody else can check you in or out.
 */
@RequiresApi(Build.VERSION_CODES.N)
class CheckInTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        WorkActions.toggle(applicationContext.localized())
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val c = applicationContext.localized()
        val active = WorkStore(c).activeSession()
        val start = active?.checkIn
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        if (start != null) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = c.getString(R.string.tile_at_work)
            val since = c.getString(R.string.tile_since, start.toLocalDateTime().format(DateTimeFormatter.ofPattern("HH:mm")))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = since
            tile.contentDescription = c.getString(R.string.tile_desc_out, since)
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = c.getString(R.string.tile_check_in)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = c.getString(R.string.tile_not_at_work)
            tile.contentDescription = c.getString(R.string.tile_desc_in)
        }
        tile.updateTile()
    }

    companion object {
        /** Android 13+: ask the system to add the tile (shows a system dialog). */
        fun requestAdd(context: Context, onResult: (Boolean) -> Unit) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return onResult(false)
            val sbm = context.getSystemService(StatusBarManager::class.java) ?: return onResult(false)
            sbm.requestAddTileService(
                ComponentName(context, CheckInTileService::class.java),
                context.getString(R.string.tile_check_in),
                Icon.createWithResource(context, R.drawable.ic_tile),
                context.mainExecutor
            ) { result ->
                onResult(
                    result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                        result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                )
            }
        }
    }
}
