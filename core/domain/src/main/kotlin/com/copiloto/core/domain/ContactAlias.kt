package com.copiloto.core.domain

/** Alias local de contacto. `lookupKey`/`phone` viven solo en Room y nunca se escriben en logs. */
data class ContactAlias(
    val aliasNorm: String,
    val targetNorm: String,
    val targetDisplay: String,
    val lookupKey: String? = null,
    val phone: String? = null,
    val label: String? = null,
)

sealed interface ContactAliasRoute {
    data class DirectPhone(val displayName: String, val phone: String) : ContactAliasRoute
    data class DirectLookupKey(val lookupKey: String, val displayName: String) : ContactAliasRoute
    data class ByDisplayName(val displayName: String) : ContactAliasRoute
}

/** Decide cómo resolver un alias: teléfono guardado -> lookupKey -> nombre exacto/fuzzy. */
fun ContactAlias.route(): ContactAliasRoute = when {
    !phone.isNullOrBlank() -> ContactAliasRoute.DirectPhone(targetDisplay, phone)
    !lookupKey.isNullOrBlank() -> ContactAliasRoute.DirectLookupKey(lookupKey, targetDisplay)
    else -> ContactAliasRoute.ByDisplayName(targetDisplay)
}
