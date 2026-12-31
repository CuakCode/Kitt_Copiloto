package com.copiloto.core.platform

import com.copiloto.core.config.NotificationPolicyConfig

data class BufferedNotification(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val body: String,
    val timestamp: Long,
    val category: String? = null,
    val isOngoing: Boolean = false,
    val isGroupSummary: Boolean = false,
    val isMedia: Boolean = false,
    val template: String? = null,
)

data class NotificationReadResult(
    val packageName: String,
    val appLabel: String,
    val sender: String?,
    val body: String,
    val messageCount: Int,
)

/**
 * Búfer circular volátil (solo RAM) de notificaciones filtradas.
 * - Descarta apps de la lista negra de privacidad, categorías persistentes/multimedia y
 *   notificaciones de sistema ("Buscando mensajes nuevos", etc.).
 * - Agrupa mensajes consecutivos del mismo remitente.
 */
class NotificationBuffer(
    private val policyProvider: () -> NotificationPolicyConfig,
    private val extraBlockedPackages: () -> Set<String> = { emptySet() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val items = ArrayDeque<BufferedNotification>()

    fun offer(notification: BufferedNotification): Boolean = synchronized(lock) {
        val policy = policyProvider()
        if (!shouldKeep(notification, policy)) return false
        // Evita duplicados exactos (algunas apps actualizan la misma notificación varias veces).
        val duplicate = items.lastOrNull { it.packageName == notification.packageName && it.title == notification.title && it.body == notification.body && kotlin.math.abs(it.timestamp - notification.timestamp) < 1500 }
        if (duplicate != null) {
            items.remove(duplicate)
        }
        items.addLast(notification)
        val max = policy.maxBuffered.coerceIn(10, 500)
        while (items.size > max) items.removeFirst()
        true
    }

    fun shouldKeep(n: BufferedNotification, policy: NotificationPolicyConfig): Boolean {
        if (n.packageName in policy.blockedPackages) return false
        if (n.packageName in extraBlockedPackages()) return false
        if (n.isOngoing && policy.ongoingFlagsIgnored) return false
        if (n.isMedia) return false
        if (n.isGroupSummary) return false
        if (n.category != null && n.category in policy.ignoredCategories) return false
        if (n.template != null && n.template.contains("MediaStyle", ignoreCase = true)) return false
        val text = "${n.title} ${n.body}".trim()
        if (text.isEmpty()) return false
        if (policy.ignoredSystemRegexes.any { regex ->
                try {
                    Regex(regex, RegexOption.IGNORE_CASE).containsMatchIn(text)
                } catch (_: IllegalArgumentException) {
                    false
                }
            }
        ) return false
        return true
    }

    fun clear() = synchronized(lock) { items.clear() }

    fun size(): Int = synchronized(lock) { items.size }

    fun snapshot(): List<BufferedNotification> = synchronized(lock) { items.toList() }

    /** Última notificación relevante excluyendo paquetes indicados (p. ej. apps persistentes). */
    fun latestRelevant(excludedPackages: Set<String> = emptySet()): NotificationReadResult? = synchronized(lock) {
        val n = items.lastOrNull { it.packageName !in excludedPackages && it.packageName !in policyProvider().blockedPackages } ?: return null
        NotificationReadResult(
            packageName = n.packageName,
            appLabel = n.appLabel,
            sender = n.title.takeIf { it.isNotBlank() && it != n.appLabel },
            body = n.body,
            messageCount = 1,
        )
    }

    fun latestWhatsApp(): NotificationReadResult? = synchronized(lock) {
        latestForPackages(policyProvider().whatsappPackages.toSet())
    }

    /** Agrupa los últimos mensajes consecutivos de un mismo remitente dentro de la ventana configurada. */
    fun latestForPackages(packages: Set<String>): NotificationReadResult? = synchronized(lock) {
        val policy = policyProvider()
        val last = items.lastOrNull { it.packageName in packages } ?: return null
        val window = policy.groupSameSenderWindowMs
        val maxMessages = policy.maxMessagesPerRead.coerceIn(1, 20)
        val group = ArrayList<BufferedNotification>()
        group.add(last)
        for (i in items.size - 2 downTo 0) {
            if (group.size >= maxMessages) break
            val candidate = items[i]
            if (candidate.packageName != last.packageName) continue
            val sameSender = candidate.title.trim().equals(last.title.trim(), ignoreCase = true)
            val withinWindow = last.timestamp - candidate.timestamp <= window
            if (!sameSender || !withinWindow) break
            group.add(candidate)
        }
        group.reverse()
        val bodies = group.map { it.body.trim() }.filter { it.isNotEmpty() }
        if (bodies.isEmpty()) return null
        val combined = if (bodies.size == 1) bodies[0] else bodies.joinToString(separator = ". ")
        NotificationReadResult(
            packageName = last.packageName,
            appLabel = last.appLabel,
            sender = last.title.takeIf { it.isNotBlank() && it != last.appLabel },
            body = combined,
            messageCount = bodies.size,
        )
    }
}
