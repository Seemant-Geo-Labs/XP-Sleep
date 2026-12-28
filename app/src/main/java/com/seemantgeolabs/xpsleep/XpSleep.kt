package com.seemantgeolabs.xpsleep

import android.app.Application
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.data.SleepStore

class XpSleep : Application() {
    // Alarm delivery can start the process before the user unlocks their journal.
    val alarmClock by lazy { AlarmClock(this) }
    val journal by lazy { SleepStore(this) }
}
