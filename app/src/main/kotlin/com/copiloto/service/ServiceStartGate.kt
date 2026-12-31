package com.copiloto.service

import android.content.Context
import androidx.core.content.ContextCompat
import com.copiloto.core.common.AppLogger
import com.copiloto.core.platform.ServiceContract
import com.copiloto.notify.CopilotoNotifications

/**
 * Punto único de arranque del ForegroundService. Si Android 12+ lanza
 * ForegroundServiceStartNotAllowedException (o falta un permiso) se publica la
 * notificación prioritaria de un toque como respaldo.
 */
object ServiceStartGate {
    fun start(context: Context, action: String, logger: AppLogger): Boolean {
        return try {
            ContextCompat.startForegroundService(context, ServiceContract.intent(context, action))
            true
        } catch (e: IllegalStateException) {
            logger.warn("SERVICE", "FGS_BLOCKED", "Arranque en segundo plano bloqueado (${e.javaClass.simpleName}); notificación de respaldo publicada")
            CopilotoNotifications.postTapToStart(context)
            false
        } catch (e: SecurityException) {
            logger.warn("SERVICE", "FGS_SECURITY", "Sin permiso para arrancar el servicio (${e.message}); notificación de respaldo publicada")
            CopilotoNotifications.postTapToStart(context)
            false
        }
    }
}
