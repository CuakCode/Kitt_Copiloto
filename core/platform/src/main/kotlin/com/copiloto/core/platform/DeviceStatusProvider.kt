package com.copiloto.core.platform

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.time.LocalTime

object StatusSpeech {
    fun timeText(hour: Int, minute: Int): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val mm = m.toString().padStart(2, '0')
        val base = if (m == 0) {
            if (h == 1) "Es la 1 en punto" else "Son las $h en punto"
        } else {
            if (h == 1) "Es la 1:$mm" else "Son las $h:$mm"
        }
        return base
    }

    fun batteryText(percent: Int, charging: Boolean): String {
        if (percent !in 0..100) return "No pude leer el nivel de batería"
        val suffix = if (charging) " y se está cargando" else ""
        return "La batería está al $percent%$suffix"
    }
}

class DeviceStatusProvider(
    context: Context,
    private val clock: () -> LocalTime = { LocalTime.now() },
) {
    private val appContext = context.applicationContext

    fun timeSpeech(): String {
        val now = clock()
        return StatusSpeech.timeText(now.hour, now.minute)
    }

    fun batterySpeech(): String {
        val intent: Intent? = try {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: RuntimeException) {
            null
        }
        if (intent == null) return StatusSpeech.batteryText(-1, false)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
        return StatusSpeech.batteryText(percent, charging)
    }
}
