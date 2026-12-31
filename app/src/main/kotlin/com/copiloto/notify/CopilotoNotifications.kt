package com.copiloto.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.copiloto.MainActivity
import com.copiloto.R
import com.copiloto.core.domain.DrivingState
import com.copiloto.core.domain.DrivingStatus
import com.copiloto.core.platform.ServiceContract

object CopilotoNotifications {
    const val CHANNEL_STATUS = "copiloto_status"
    const val CHANNEL_ALERT = "copiloto_alert"
    const val NOTIFICATION_ID = 4101
    const val ALERT_NOTIFICATION_ID = 4102

    fun createChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val status = NotificationChannel(
            CHANNEL_STATUS,
            context.getString(R.string.channel_status),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Estado permanente del asistente mientras está armado"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        val alert = NotificationChannel(
            CHANNEL_ALERT,
            context.getString(R.string.channel_alert),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Avisos cuando Android bloquea el arranque automático en segundo plano"
            setShowBadge(true)
        }
        manager.createNotificationChannel(status)
        manager.createNotificationChannel(alert)
    }

    fun buildStatusNotification(context: Context, status: DrivingStatus): Notification {
        val openApp = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleMute = PendingIntent.getService(
            context,
            11,
            ServiceContract.intent(context, ServiceContract.ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disarm = PendingIntent.getService(
            context,
            12,
            ServiceContract.intent(context, ServiceContract.ACTION_DISARM),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stateLabel = when (val state = status.state) {
            DrivingState.Idle -> "En espera"
            DrivingState.Armed -> "Running"
            DrivingState.Beep -> "Pitido"
            DrivingState.Listening -> "Escuchando"
            DrivingState.Transcribing -> "Transcribiendo"
            DrivingState.Confirming -> "Confirmando"
            DrivingState.Acting -> "Actuando"
            is DrivingState.Cooldown -> "Enfriando"
            is DrivingState.PausedThermal -> "Pausa por calor"
            DrivingState.PausedCall -> "Pausa por llamada"
            is DrivingState.Error -> "Error"
        }
        val text = if (status.muted) "Silenciado" else "$stateLabel · ${status.statusMessage}"
        val builder = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Kitt Copiloto")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, if (status.muted) "Activar" else "Silenciar", toggleMute)
            .addAction(0, "Detener", disarm)
        return builder.build()
    }

    /** Notificación de un toque como respaldo cuando el sistema bloquea el FGS en segundo plano. */
    fun postTapToStart(context: Context) {
        createChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val armIntent = ServiceContract.intent(context, ServiceContract.ACTION_ARM)
        val startService = PendingIntent.getForegroundService(
            context,
            20,
            armIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openApp = PendingIntent.getActivity(
            context,
            21,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Kitt Copiloto listo para activarse")
            .setContentText("Android bloqueó el inicio automático. Toca para armar el asistente.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Android bloqueó el inicio automático del micrófono en segundo plano. Toca para armar Kitt Copiloto cuando puedas usarlo."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(startService)
            .addAction(0, "Abrir app", openApp)
            .build()
        try {
            manager.notify(ALERT_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Sin POST_NOTIFICATIONS: el servicio ya habrá registrado el evento en el log.
        }
    }
}
