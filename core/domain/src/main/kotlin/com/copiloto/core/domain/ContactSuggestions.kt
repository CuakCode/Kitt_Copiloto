package com.copiloto.core.domain

/** Sugerencia local de contacto para el autocompletado de alias personales. */
data class ContactSuggestion(
    val contactId: String,
    val displayName: String,
    val phone: String? = null,
    val phoneLabel: String? = null,
    val lookupKey: String? = null,
) {
    /** Texto secundario visible en el desplegable; nunca se envía a logs. */
    val subtitle: String?
        get() = listOfNotNull(
            phoneLabel?.takeIf { it.isNotBlank() },
            phone?.takeIf { it.isNotBlank() },
        ).joinToString(" · ").takeIf { it.isNotBlank() }
}

/**
 * Lógica pura de filtrado, ordenación y deduplicación de contactos.
 * La búsqueda es insensible a mayúsculas y acentos y también acepta dígitos del teléfono.
 */
object ContactSuggestionFilter {
    const val DEFAULT_LIMIT = 15

    fun rank(
        query: String,
        contacts: List<ContactSuggestion>,
        limit: Int = DEFAULT_LIMIT,
    ): List<ContactSuggestion> {
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isEmpty() || limit <= 0) return emptyList()
        val rawQueryDigits = query.filter { it.isDigit() }
        val queryDigits = if (rawQueryDigits.length > 9) rawQueryDigits.takeLast(9) else rawQueryDigits

        val scored = contacts.asSequence().mapNotNull { contact ->
            val normalizedName = normalize(contact.displayName)
            if (normalizedName.isEmpty()) return@mapNotNull null
            val phoneDigits = normalizePhone(contact.phone.orEmpty())
            val score = when {
                normalizedName == normalizedQuery -> 0
                normalizedName.startsWith(normalizedQuery) -> 1
                normalizedName.split(' ').any { it.startsWith(normalizedQuery) } -> 2
                normalizedName.contains(normalizedQuery) -> 3
                queryDigits.length >= 2 && phoneDigits.contains(queryDigits) -> 4
                else -> return@mapNotNull null
            }
            Scored(contact, score, normalizedName, phoneDigits)
        }.sortedWith(
            compareBy<Scored> { it.score }
                .thenBy { it.normalizedName }
                .thenBy { it.phoneDigits }
                .thenBy { it.contact.contactId },
        )

        val seenIds = HashSet<String>()
        val seenPhones = HashSet<String>()
        val result = ArrayList<ContactSuggestion>(minOf(limit, contacts.size))
        for (item in scored) {
            val idKey = item.contact.contactId.trim()
            if (idKey.isNotEmpty() && !seenIds.add(idKey)) continue
            if (item.phoneDigits.isNotEmpty() && !seenPhones.add(item.phoneDigits)) continue
            result.add(item.contact)
            if (result.size >= limit) break
        }
        return result
    }

    private fun normalize(value: String): String =
        SpanishPhoneticNormalizer.normalizeText(value)

    /** Ignora el prefijo internacional para deduplicar el mismo número con +34 o sin él. */
    private fun normalizePhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 9) digits.takeLast(9) else digits
    }

    private data class Scored(
        val contact: ContactSuggestion,
        val score: Int,
        val normalizedName: String,
        val phoneDigits: String,
    )
}
