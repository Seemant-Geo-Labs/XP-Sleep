package com.seemantgeolabs.xpsleep.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.seemantgeolabs.xpsleep.core.Battery
import java.io.Closeable

fun Intent.battery(): Battery? {
    if (!getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return null
    val status = getIntExtra(BatteryManager.EXTRA_STATUS, 0)
    val plugged = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    val charging = plugged && (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
    return Battery.read(getIntExtra(BatteryManager.EXTRA_LEVEL, -1), getIntExtra(BatteryManager.EXTRA_SCALE, -1), charging)
}

/** The system sends a sticky initial reading and updates; no polling or extra wake-up alarm. */
class BatteryMonitor(private val context: Context, private val change: (Battery) -> Unit) : Closeable {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val reading = intent.battery() ?: return
            if (reading != current) {
                current = reading
                change(reading)
            }
        }
    }
    @Volatile var current: Battery? = ContextCompat.registerReceiver(context, receiver,
        IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)?.battery()
        private set

    override fun close() = context.unregisterReceiver(receiver)
}
