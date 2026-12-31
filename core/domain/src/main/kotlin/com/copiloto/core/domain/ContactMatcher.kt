package com.copiloto.core.domain

import java.util.Locale
import kotlin.math.abs

data class ContactCandidate(
    val id: String,
    val displayName: String,
    val phones: List<String>,
)

data class ContactMatch(
    val candidate: ContactCandidate,
    val score: Double,
    val matchedBy: String,
)

/**
 * Emparejamiento de contactos con normalización fonética española, Jaro-Winkler,
 * Levenshtein y alias personales ("Mamá", "Taller", ...).
 */
class ContactMatcher(
    private val threshold: Double = 0.72,
) {
    fun match(
        query: String,
        contacts: List<ContactCandidate>,
        aliases: Map<String, String> = emptyMap(),
    ): ContactMatch? = match(
        query = query,
        contacts = contacts,
        aliases = aliases.map { (alias, target) ->
            ContactAlias(
                aliasNorm = SpanishPhoneticNormalizer.normalizeText(alias),
                targetNorm = SpanishPhoneticNormalizer.normalizeText(target),
                targetDisplay = target,
            )
        },
    )

    fun match(
        query: String,
        contacts: List<ContactCandidate>,
        aliases: List<ContactAlias>,
    ): ContactMatch? {
        val normalizedQuery = SpanishPhoneticNormalizer.normalizeText(query)
        if (normalizedQuery.isEmpty() || contacts.isEmpty()) return null

        val alias = findAlias(query, aliases)
        val effectiveRaw = alias?.targetDisplay?.trim()?.takeIf { it.isNotEmpty() } ?: query.trim()
        val effectiveQuery = SpanishPhoneticNormalizer.normalizeText(effectiveRaw)
        if (effectiveQuery.isEmpty()) return null
        val matchedByAlias = alias != null

        // Capa 1: coincidencia exacta Unicode insensible a mayúsculas/espacios conservando
        // emoticonos y símbolos. Si "Juan ❤️" y "Juan" coexisten, el alias de "Juan ❤️"
        // selecciona exclusivamente "Juan ❤️" antes de cualquier normalización que borre emojis.
        val exactUnicode = contacts.firstOrNull {
            exactUnicodeKey(it.displayName) == exactUnicodeKey(effectiveRaw)
        }
        if (exactUnicode != null) {
            return ContactMatch(
                candidate = exactUnicode,
                score = 1.0,
                matchedBy = if (matchedByAlias) "alias+exacto_unicode" else "exacto_unicode",
            )
        }

        var best: ContactMatch? = null
        for (contact in contacts) {
            val score = scoreContact(effectiveQuery, contact, matchedByAlias)
            if (score == null) continue
            val candidate = ContactMatch(contact, score.score, if (matchedByAlias && score.score >= 0.8) "alias+${score.method}" else score.method)
            if (best == null || better(candidate, best, effectiveQuery)) best = candidate
        }
        return best?.takeIf { it.score >= threshold }
    }

    fun findAlias(query: String, aliases: List<ContactAlias>): ContactAlias? {
        val normalizedQuery = SpanishPhoneticNormalizer.normalizeText(query)
        if (normalizedQuery.isEmpty()) return null
        // Primero coincidencia exacta del alias tal cual (también preserva símbolos).
        aliases.firstOrNull { exactUnicodeKey(it.aliasNorm) == exactUnicodeKey(query) }?.let { return it }
        return aliases.firstOrNull { SpanishPhoneticNormalizer.normalizeText(it.aliasNorm) == normalizedQuery }
    }

    private fun exactUnicodeKey(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    private data class Scored(val score: Double, val method: String)

    private fun scoreContact(queryNorm: String, contact: ContactCandidate, viaAlias: Boolean): Scored? {
        val nameNorm = SpanishPhoneticNormalizer.normalizeText(contact.displayName)
        if (nameNorm.isEmpty()) return null

        if (nameNorm == queryNorm) return Scored(1.0, "exacto")

        val queryTokens = queryNorm.split(' ').filter { it.isNotEmpty() }
        val nameTokens = nameNorm.split(' ').filter { it.isNotEmpty() }
        val queryPhon = SpanishPhoneticNormalizer.phoneticTokens(queryNorm)
        val namePhon = SpanishPhoneticNormalizer.phoneticTokens(nameNorm)

        var bestScore = SpanishPhoneticNormalizer.similarity(queryNorm, nameNorm)
        var method = "fuzzy"

        // Coincidencia fonética completa.
        val phonScore = if (queryPhon == namePhon) {
            0.97
        } else if (queryPhon.isNotEmpty() && namePhon.isNotEmpty()) {
            SpanishPhoneticNormalizer.jaroWinkler(queryPhon.joinToString(" "), namePhon.joinToString(" ")) * 0.95
        } else {
            0.0
        }
        if (phonScore > bestScore) {
            bestScore = phonScore
            method = "fonetico"
        }

        // El usuario dice solo el nombre o solo un apellido.
        if (queryTokens.isNotEmpty() && nameTokens.size > 1) {
            if (nameTokens.any { it == queryNorm } || queryTokens.all { it in nameTokens }) {
                if (0.90 > bestScore) {
                    bestScore = 0.90
                    method = "token"
                }
            } else if (queryPhon.isNotEmpty() && namePhon.any { it == queryPhon.joinToString("") } ||
                (queryPhon.size == 1 && namePhon.contains(queryPhon[0]))
            ) {
                if (0.93 > bestScore) {
                    bestScore = 0.93
                    method = "token_fonetico"
                }
            }
        }

        // Prefijo del nombre (p. ej. "Juan" -> "Juan Pérez").
        if (nameNorm.startsWith("$queryNorm ") && queryNorm.length >= 3) {
            if (0.88 > bestScore) {
                bestScore = 0.88
                method = "prefijo"
            }
        }

        // Penaliza ligeramente nombres mucho más largos para desempatar.
        if (bestScore < 1.0 && nameNorm.length > queryNorm.length * 2 + 4) {
            bestScore -= 0.03
        }
        if (viaAlias) bestScore = minOf(1.0, bestScore + 0.02)
        return Scored(bestScore.coerceIn(0.0, 1.0), method)
    }

    private fun better(candidate: ContactMatch, current: ContactMatch, queryNorm: String): Boolean {
        if (candidate.score != current.score) return candidate.score > current.score
        val candDiff = abs(candidate.candidate.displayName.length - queryNorm.length)
        val curDiff = abs(current.candidate.displayName.length - queryNorm.length)
        if (candDiff != curDiff) return candDiff < curDiff
        return candidate.candidate.displayName.length < current.candidate.displayName.length
    }

    companion object {
        /** Normaliza un número a dígitos para comparar contactos guardados con prefijo internacional. */
        fun normalizePhone(raw: String): String = raw.filter { it.isDigit() || it == '+' }
    }
}
