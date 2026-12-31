package com.copiloto.core.platform

import android.content.Context
import android.content.Intent

/** Contrato de acciones entre UI/componentes y CopilotoForegroundService (mismo proceso). */
object ServiceContract {
    const val SERVICE_CLASS = "com.copiloto.service.CopilotoForegroundService"

    const val ACTION_ARM = "com.copiloto.action.ARM"
    const val ACTION_DISARM = "com.copiloto.action.DISARM"
    const val ACTION_TRIGGER = "com.copiloto.action.TRIGGER"
    const val ACTION_TOGGLE_MUTE = "com.copiloto.action.TOGGLE_MUTE"
    const val ACTION_CANCEL = "com.copiloto.action.CANCEL"
    const val ACTION_NFC_TRIGGER = "com.copiloto.action.NFC_TRIGGER"
    const val ACTION_TILE_TOGGLE = "com.copiloto.action.TILE_TOGGLE"
    const val ACTION_COMPANION_ARM = "com.copiloto.action.COMPANION_ARM"

    fun intent(context: Context, action: String): Intent =
        Intent().setClassName(context.packageName, SERVICE_CLASS).setAction(action)
}
