package com.copiloto.core.platform

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

/** Implementación Android de [ScreenStateProvider] con PowerManager + KeyguardManager. */
class AndroidScreenStateProvider(context: Context) : ScreenStateProvider {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val keyguardManager = appContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    override fun current(): ScreenState = try {
        ScreenState(
            isInteractive = powerManager.isInteractive,
            isKeyguardLocked = keyguardManager.isKeyguardLocked,
            isDeviceLocked = keyguardManager.isDeviceLocked,
        )
    } catch (_: RuntimeException) {
        ScreenState(isInteractive = false, isKeyguardLocked = true, isDeviceLocked = true)
    }
}
