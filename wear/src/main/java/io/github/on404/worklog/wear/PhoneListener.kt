package io.github.on404.worklog.wear

import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/** The phone sent a new status: keep it and redraw the tile. */
class PhoneListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        events.forEach { e ->
            if (e.type == DataEvent.TYPE_CHANGED && e.dataItem.uri.path == Watch.PATH_STATUS) {
                val m = DataMapItem.fromDataItem(e.dataItem).dataMap
                Watch.save(this, m.getLong("since"), m.getLong("today"), m.getLong("week"), m.getLong("weekTarget"))
            }
        }
    }
}
