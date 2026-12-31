package com.copiloto.core.domain

/**
 * Política pura de espera antes de rearmar el disparador tras una activación.
 *
 * El cooldown general (`cooldownMs`) protege frente a ecos y dobles activaciones tras
 * cualquier orden. Tras un `NO_MATCH` («No entendí la orden») se usa un cooldown más ágil
 * (`noMatchCooldownMs`) que sigue siendo mayor que un mínimo anti-eco para que el altavoz
 * del coche termine de reproducir el TTS antes de volver a escuchar.
 */
object CooldownPolicy {
    /** Mínimo anti-eco seguro tras finalizar el TTS (ms). */
    const val MIN_ANTI_ECHO_MS = 450L

    fun effectiveCooldownMs(
        noMatch: Boolean,
        cooldownMs: Long,
        noMatchCooldownMs: Long,
    ): Long {
        val safeGeneral = cooldownMs.coerceAtLeast(MIN_ANTI_ECHO_MS)
        if (!noMatch) return safeGeneral
        return noMatchCooldownMs.coerceIn(MIN_ANTI_ECHO_MS, safeGeneral)
    }
}
