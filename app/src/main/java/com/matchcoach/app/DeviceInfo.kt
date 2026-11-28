package com.matchcoach.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Display

data class DeviceSnapshot(
    val batteryPct: Int,
    val charging: Boolean,
    val batteryTempC: Float,
    val thermalLevel: Int,
    val thermal: String,
    val headroom: Float?,
    val refreshHz: Float,
    val availMemMb: Long
)

object DeviceInfo {
    fun thermalName(level: Int) = when (level) {
        0 -> "Normal"; 1 -> "Light"; 2 -> "Moderate"; 3 -> "Severe"
        4 -> "Critical"; 5 -> "Emergency"; 6 -> "Shutdown"; else -> "Unknown"
    }

    fun thermalLevel(ctx: Context): Int =
        if (Build.VERSION.SDK_INT >= 29) (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus else -1

    fun read(ctx: Context): DeviceSnapshot {
        val bi = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bi?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bi?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = (bi?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val plugged = (bi?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val tl = thermalLevel(ctx)
        val headroom = if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(10).takeIf { !it.isNaN() } else null
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val hz = dm.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return DeviceSnapshot(
            if (level >= 0) level * 100 / scale else -1, plugged, temp, tl, thermalName(tl), headroom, hz,
            mi.availMem / (1024 * 1024)
        )
    }
}
