package com.seemantgeolabs.xpsleep.platform

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.seemantgeolabs.xpsleep.core.Timebase
import com.seemantgeolabs.xpsleep.core.now

fun Context.timebase(): Timebase {
    val boot = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    return Timebase(boot, now() - SystemClock.elapsedRealtime())
}

fun Timebase.read() = at(SystemClock.elapsedRealtime())
