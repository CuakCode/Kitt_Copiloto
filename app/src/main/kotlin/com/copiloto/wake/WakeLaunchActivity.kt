package com.copiloto.wake

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager

/**
 * Activity trampolín transparente para despertar la pantalla de forma puntual antes de
 * lanzar PipePipe o Maps. No ejecuta acciones sensibles ni salta bloqueos seguros: si hay
 * PIN/patrón/huella solo muestra la pantalla de desbloqueo y termina.
 */
class WakeLaunchActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var checks = 0
    private var screenWakeLock: PowerManager.WakeLock? = null

    private val checkReady = object : Runnable {
        override fun run() {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            val ready = pm.isInteractive && (!km.isKeyguardLocked || km.isDeviceLocked)
            if (ready || checks >= MAX_CHECKS) {
                finish()
                return
            }
            checks++
            handler.postDelayed(this, CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        @Suppress("DEPRECATION")
        val flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
            PowerManager.ACQUIRE_CAUSES_WAKEUP or
            PowerManager.ON_AFTER_RELEASE
        @Suppress("DEPRECATION")
        val lock = pm.newWakeLock(flags, "copiloto:wakeLaunch").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
        screenWakeLock = lock
        if (km.isKeyguardLocked && !km.isDeviceLocked) {
            km.requestDismissKeyguard(this, null)
        }
        handler.post(checkReady)
    }

    override fun onDestroy() {
        handler.removeCallbacks(checkReady)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        val lock = screenWakeLock
        screenWakeLock = null
        if (lock != null) {
            runCatching { if (lock.isHeld) lock.release() }
        }
    }

    private companion object {
        const val WAKE_LOCK_TIMEOUT_MS = 3_000L
        const val CHECK_INTERVAL_MS = 100L
        const val MAX_CHECKS = 20
    }
}
