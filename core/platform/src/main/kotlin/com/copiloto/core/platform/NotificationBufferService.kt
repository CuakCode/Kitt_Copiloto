package com.copiloto.core.platform

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.NotificationPolicyConfig

/** Estado compartido por el proceso para que el servicio conozca la política vigente. */
object NotificationPolicyState {
    @Volatile
    var policy: NotificationPolicyConfig = NotificationPolicyConfig()

    @Volatile
    var extraBlockedPackages: Set<String> = emptySet()

    @Volatile
    var logger: AppLogger? = null
}

/**
 * Escucha notificaciones y mantiene el búfer volátil en RAM. Nunca persiste contenido:
 * al desconectar el coche o desarmar el servicio se invoca [clearBuffer].
 */
class NotificationBufferService : NotificationListenerService() {

    private lateinit var buffer: NotificationBuffer
    private lateinit var appLabelCache: MutableMap<String, String>

    override fun onCreate() {
        super.onCreate()
        appLabelCache = HashMap()
        buffer = NotificationBuffer(
            policyProvider = { NotificationPolicyState.policy },
            extraBlockedPackages = { NotificationPolicyState.extraBlockedPackages },
        )
        instance = this
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        NotificationPolicyState.logger?.info("NLS", "LISTENER_CONNECTED", "Acceso a notificaciones conectado")
        // Carga inicial del búfer con las notificaciones activas.
        try {
            activeNotifications?.forEach { onNotificationPosted(it) }
        } catch (e: SecurityException) {
            NotificationPolicyState.logger?.warn("NLS", "ACTIVE_DENIED", "No se pudieron leer notificaciones activas: ${e.message}")
        }
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        NotificationPolicyState.logger?.warn("NLS", "LISTENER_DISCONNECTED", "Acceso a notificaciones desconectado")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        if (::buffer.isInitialized) buffer.clear()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (!::buffer.isInitialized) return
        if (sbn.packageName == packageName) return
        try {
            val notification = sbn.notification ?: return
            val extras = notification.extras ?: return
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val body = (bigText ?: text).orEmpty().trim()
            val template = extras.getString("android.template")
            val category = notification.category
            val flags = notification.flags
            val isOngoing = (flags and Notification.FLAG_ONGOING_EVENT) != 0 || sbn.isOngoing
            val isGroupSummary = (flags and Notification.FLAG_GROUP_SUMMARY) != 0
            val isMedia = category == Notification.CATEGORY_TRANSPORT ||
                template?.contains("MediaStyle", ignoreCase = true) == true ||
                (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0 && title.contains("reprodu", ignoreCase = true)
            val label = appLabel(sbn.packageName)
            buffer.offer(
                BufferedNotification(
                    packageName = sbn.packageName,
                    appLabel = label,
                    title = title,
                    body = body,
                    timestamp = sbn.postTime,
                    category = category,
                    isOngoing = isOngoing,
                    isGroupSummary = isGroupSummary,
                    isMedia = isMedia,
                    template = template,
                ),
            )
        } catch (e: RuntimeException) {
            NotificationPolicyState.logger?.warn("NLS", "PARSE_ERROR", "Notificación ilegible: ${e.message}")
        }
    }

    fun clearBuffer() {
        if (::buffer.isInitialized) buffer.clear()
    }

    fun readLatestWhatsApp(): AppResult<ReadAloudContentAlias> = withBuffer { buffer ->
        val policy = NotificationPolicyState.policy
        when (val r = buffer.latestWhatsApp()) {
            null -> AppResult.Failure(AppError.NotFound("No hay mensajes recientes de WhatsApp en el búfer"))
            else -> AppResult.Success(notificationToContent(r, policy))
        }
    }

    fun readLatestNotification(): AppResult<ReadAloudContentAlias> = withBuffer { buffer ->
        val policy = NotificationPolicyState.policy
        val excluded = policy.blockedPackages.toSet() + NotificationPolicyState.extraBlockedPackages
        when (val r = buffer.latestRelevant(excluded)) {
            null -> AppResult.Failure(AppError.NotFound("No hay notificaciones recientes en el búfer"))
            else -> AppResult.Success(notificationToContent(r, policy))
        }
    }

    private fun notificationToContent(result: NotificationReadResult, policy: NotificationPolicyConfig): ReadAloudContentAlias {
        val isMessageApp = result.packageName in policy.messagePackages || result.packageName in policy.whatsappPackages
        return ReadAloudContentAlias(
            sender = if (isMessageApp || result.sender != null) result.sender else null,
            body = result.body,
            appLabel = result.appLabel,
            messageCount = result.messageCount,
        )
    }

    private fun <T> withBuffer(block: (NotificationBuffer) -> T): T {
        if (!::buffer.isInitialized) throw IllegalStateException("Servicio de notificaciones no inicializado")
        return block(buffer)
    }

    private fun appLabel(pkg: String): String {
        appLabelCache[pkg]?.let { return it }
        val label = try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(pkg, 0)
            }
            packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
        appLabelCache[pkg] = label
        return label
    }

    companion object {
        @Volatile
        private var instance: NotificationBufferService? = null

        fun isConnected(): Boolean = instance != null

        fun clearIfRunning() {
            instance?.clearBuffer()
        }

        fun readLatestWhatsAppResult(): AppResult<ReadAloudContentAlias> =
            instance?.let { runCatching { it.readLatestWhatsApp() }.getOrElse { err -> AppResult.Failure(AppError.Unexpected("Error leyendo búfer: ${err.message}", err)) } }
                ?: AppResult.Failure(AppError.Unsupported("Activa el acceso a notificaciones de Kitt Copiloto en Ajustes"))

        fun readLatestNotificationResult(): AppResult<ReadAloudContentAlias> =
            instance?.let { runCatching { it.readLatestNotification() }.getOrElse { err -> AppResult.Failure(AppError.Unexpected("Error leyendo búfer: ${err.message}", err)) } }
                ?: AppResult.Failure(AppError.Unsupported("Activa el acceso a notificaciones de Kitt Copiloto en Ajustes"))
    }
}

/** Contenido listo para leer en voz alta (alias estructural de ReadAloudContent de core:domain). */
typealias ReadAloudContentAlias = com.copiloto.core.domain.ReadAloudContent
