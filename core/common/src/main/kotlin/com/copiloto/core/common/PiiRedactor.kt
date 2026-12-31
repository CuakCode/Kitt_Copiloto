package com.copiloto.core.common

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Redactor determinista de datos personales. No persiste nada: los valores sensibles se
 * sustituyen por una etiqueta con prefijo de hash SHA-256 para poder correlacionar eventos
 * sin revelar el contenido.
 *
 * Los teléfonos se detectan con patrones estrictos (contexto telefónico explícito, prefijo
 * internacional `+`/`00` o móvil/fijo español de 9 dígitos que empieza por 6/7/8/9) para no
 * enmascarar números técnicos como tamaños en bytes, milisegundos, Hz, hashes o contadores.
 */
class PiiRedactor {

    fun hashPrefix(raw: String, chars: Int = 8): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(StandardCharsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX[v ushr 4])
                append(HEX[v and 0x0F])
            }
        }
        return hex.substring(0, chars.coerceIn(4, hex.length))
    }

    fun redactPhone(phone: String): String = "[tel#${hashPrefix(phone.filter { it.isDigit() || it == '+' })}]"

    fun redactContact(name: String): String = "[contacto#${hashPrefix(name.trim().lowercase())}]"

    fun redactNotification(body: String): String =
        "[notificacion:${body.length}chars#${hashPrefix(body)}]"

    fun redactQuery(query: String): String = "[consulta:${query.length}chars#${hashPrefix(query.lowercase())}]"

    /** Sustituye teléfonos y correos presentes en texto libre por etiquetas opacas. */
    fun redactText(text: String): String {
        // Los correos se protegen primero para no partir su parte local si contiene dígitos.
        var out = EMAIL_REGEX.replace(text) { match -> "[email#${hashPrefix(match.value.lowercase())}]" }
        // 1) Contexto telefónico explícito: puede empezar por cualquier dígito (p. ej. 123456789).
        out = CONTEXT_PHONE_REGEX.replace(out) { match ->
            val prefix = match.groupValues[1]
            val separator = match.groupValues[2]
            val number = match.groupValues[3]
            if (number.count { it.isDigit() } < 7 || followedByTechnicalUnit(out, match.range.last + 1)) {
                match.value
            } else {
                prefix + separator + redactPhone(number)
            }
        }
        // 2) Internacional explícito (+34..., 0034..., +1-555-...).
        out = INTERNATIONAL_PHONE_REGEX.replace(out) { match ->
            val digits = match.value.count { it.isDigit() }
            if (digits !in 8..15 || followedByTechnicalUnit(out, match.range.last + 1)) {
                match.value
            } else {
                redactPhone(match.value)
            }
        }
        // 3) Móvil/fijo español de 9 dígitos (6/7/8/9) con separadores opcionales.
        out = SPANISH_PHONE_REGEX.replace(out) { match ->
            if (followedByTechnicalUnit(out, match.range.last + 1)) {
                match.value
            } else {
                redactPhone(match.value)
            }
        }
        return out
    }

    private fun followedByTechnicalUnit(text: String, fromIndex: Int): Boolean {
        if (fromIndex >= text.length) return false
        val tail = text.substring(fromIndex, minOf(text.length, fromIndex + 24))
        return TECHNICAL_UNIT_REGEX.containsMatchIn(tail)
    }

    fun redactField(field: String, value: String): String = when (field.lowercase()) {
        "contact", "contacto", "sender", "remitente", "name", "nombre" -> redactContact(value)
        "phone", "telefono", "tel" -> redactPhone(value)
        "notification", "notificacion", "body", "cuerpo", "message", "mensaje" -> redactNotification(value)
        "query", "consulta", "search", "busqueda", "text", "texto", "transcript", "transcripcion" -> redactQuery(value)
        else -> redactText(value)
    }

    fun redactFields(fields: Map<String, String>): Map<String, String> =
        fields.mapValues { (key, value) -> redactField(key, value) }

    private companion object {
        const val HEX = "0123456789abcdef"
        const val GRUPO_PREFIJO = "\\b(tel(?:[eé]fono)?|tfno|llama(?:r)?(?:\\s+a)?|llamando(?:\\s+a)?|marca(?:r)?(?:\\s+a)?)"
        const val GRUPO_SEP = "(\\s*(?:al\\s+)?\\s*[:.]?\\s*)"
        const val GRUPO_NUM = "(\\+?\\d[\\d\\s().-]{5,}\\d)"

        val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
        val CONTEXT_PHONE_REGEX = Regex(
            """$GRUPO_PREFIJO$GRUPO_SEP$GRUPO_NUM""",
            RegexOption.IGNORE_CASE,
        )
        val INTERNATIONAL_PHONE_REGEX = Regex(
            """(?<![\d+])(?:\+|00)[ .-]?\d(?:[ .-]?\d){6,14}(?!\d)""",
        )
        val SPANISH_PHONE_REGEX = Regex(
            """(?<![\p{L}\d+])[6789](?:[ .-]?\d){8}(?!\d)""",
        )
        val TECHNICAL_UNIT_REGEX = Regex(
            """^\s*(?:bytes?|KB|MB|GB|B|ms|milisegundos|s|segundos|kHz|Hz|dB|chars|mínimos|máximos|samples|muestras|tramas)\b""",
            RegexOption.IGNORE_CASE,
        )
    }
}
