package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelSpec
import com.copiloto.core.config.ModelsCatalogConfig

/**
 * Resolución centralizada del modelo Whisper efectivo.
 *
 * - `preferredMode`: `AUTO` sigue el estado térmico (`NORMAL` -> `ACCURATE`, `WARM` -> `FAST`);
 *   `FAST`/`ACCURATE` fuerzan el modelo preferido por el usuario.
 * - Si el modelo pedido no está instalado pero el otro sí, se usa automáticamente el otro con
 *   fallback (`STT_FALLBACK` en logs). Solo se devuelve error si ninguno de los dos existe.
 */
object SttModelResolver {
    const val MODE_AUTO = "AUTO"
    const val MODE_FAST = "FAST"
    const val MODE_ACCURATE = "ACCURATE"
    val MODES = listOf(MODE_AUTO, MODE_FAST, MODE_ACCURATE)

    data class Resolution(
        val modelId: String,
        val requestedModelId: String,
        val preferredMode: String,
        val thermalTier: String,
        val fallback: Boolean,
        /** True si el respaldo es `accurate` cuando se había pedido `fast` (p. ej. por calor). */
        val thermalRisk: Boolean,
        val reason: String?,
    )

    fun normalizeMode(raw: String?): String =
        raw?.trim()?.uppercase()?.takeIf { it in MODES } ?: MODE_AUTO

    fun resolve(
        catalog: ModelsCatalogConfig,
        checker: ModelCatalogStatusChecker,
        preferredMode: String = MODE_AUTO,
        thermalTier: String = "ACCURATE",
    ): AppResult<Resolution> = resolve(
        catalog = catalog,
        installed = { id, spec -> checker.primaryFile(id, spec) != null },
        preferredMode = preferredMode,
        thermalTier = thermalTier,
    )

    fun resolve(
        catalog: ModelsCatalogConfig,
        installed: (String, ModelSpec) -> Boolean,
        preferredMode: String = MODE_AUTO,
        thermalTier: String = "ACCURATE",
    ): AppResult<Resolution> {
        val fastId = catalog.activeProfile.sttFast
        val accurateId = catalog.activeProfile.sttAccurate
        val fastSpec = catalog.models[fastId]
        val accurateSpec = catalog.models[accurateId]
        val fastAvailable = fastSpec != null && installed(fastId, fastSpec)
        val accurateAvailable = accurateSpec != null && installed(accurateId, accurateSpec)

        val mode = normalizeMode(preferredMode)
        val tier = if (thermalTier.equals("FAST", ignoreCase = true)) "FAST" else "ACCURATE"
        val requestedId = when (mode) {
            MODE_FAST -> fastId
            MODE_ACCURATE -> accurateId
            else -> if (tier == "ACCURATE") accurateId else fastId
        }
        val requestedAvailable = when (requestedId) {
            fastId -> fastAvailable
            accurateId -> accurateAvailable
            else -> false
        }
        if (requestedAvailable) {
            return AppResult.Success(
                Resolution(
                    modelId = requestedId,
                    requestedModelId = requestedId,
                    preferredMode = mode,
                    thermalTier = tier,
                    fallback = false,
                    thermalRisk = false,
                    reason = null,
                ),
            )
        }

        val alternateId = if (requestedId == accurateId) fastId else accurateId
        val alternateAvailable = when (alternateId) {
            fastId -> fastAvailable
            accurateId -> accurateAvailable
            else -> false
        }
        if (alternateAvailable) {
            val toAccurate = alternateId == accurateId
            val thermalRisk = toAccurate && requestedId == fastId
            val reason = if (thermalRisk) {
                "Modelo STT $requestedId no instalado; usando $alternateId como respaldo (mayor carga térmica)"
            } else {
                "Modelo STT $requestedId no instalado; usando $alternateId como respaldo"
            }
            return AppResult.Success(
                Resolution(
                    modelId = alternateId,
                    requestedModelId = requestedId,
                    preferredMode = mode,
                    thermalTier = tier,
                    fallback = true,
                    thermalRisk = thermalRisk,
                    reason = reason,
                ),
            )
        }

        return AppResult.Failure(
            AppError.NotFound(
                "No hay ningún modelo STT instalado ($fastId, $accurateId). Importa al menos uno en Ajustes > Modelos",
            ),
        )
    }
}

/** Envuelve [SttModelResolver] y registra `WARN STT_FALLBACK` una vez por cambio de estado. */
class LoggingSttResolver(private val logger: AppLogger) {
    private var lastFallbackKey: String? = null

    @Synchronized
    fun resolve(
        catalog: ModelsCatalogConfig,
        checker: ModelCatalogStatusChecker,
        preferredMode: String,
        thermalTier: String,
    ): AppResult<SttModelResolver.Resolution> = resolve(
        catalog = catalog,
        installed = { id, spec -> checker.primaryFile(id, spec) != null },
        preferredMode = preferredMode,
        thermalTier = thermalTier,
    )

    @Synchronized
    fun resolve(
        catalog: ModelsCatalogConfig,
        installed: (String, ModelSpec) -> Boolean,
        preferredMode: String,
        thermalTier: String,
    ): AppResult<SttModelResolver.Resolution> {
        val result = SttModelResolver.resolve(catalog, installed, preferredMode, thermalTier)
        when (result) {
            is AppResult.Success -> {
                val r = result.value
                if (r.fallback) {
                    val key = "${r.requestedModelId}->${r.modelId}|${r.preferredMode}|${r.thermalTier}"
                    if (key != lastFallbackKey) {
                        lastFallbackKey = key
                        logger.warn(
                            "MODEL",
                            "STT_FALLBACK",
                            r.reason ?: "Modelo STT ${r.requestedModelId} no instalado; usando ${r.modelId} como respaldo",
                            metrics = mapOf("thermalRisk" to if (r.thermalRisk) 1.0 else 0.0),
                            labels = mapOf(
                                "requested" to r.requestedModelId,
                                "resolved" to r.modelId,
                                "preferredMode" to r.preferredMode,
                            ),
                        )
                    }
                } else {
                    lastFallbackKey = null
                }
            }
            is AppResult.Failure -> lastFallbackKey = null
        }
        return result
    }
}
