package com.copiloto.core.ml

import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelSpec
import com.copiloto.core.config.ModelsCatalogConfig

/** Resuelve el id del Whisper efectivo (misma lógica que Ajustes/Diagnóstico) o "" si no hay ninguno. */
object EffectiveSttModel {
    fun id(
        catalog: ModelsCatalogConfig,
        checker: ModelCatalogStatusChecker,
        preferredMode: String = SttModelResolver.MODE_AUTO,
        thermalTier: String = "ACCURATE",
    ): String = id(
        catalog = catalog,
        installed = { modelId, spec -> checker.primaryFile(modelId, spec) != null },
        preferredMode = preferredMode,
        thermalTier = thermalTier,
    )

    fun id(
        catalog: ModelsCatalogConfig,
        installed: (String, ModelSpec) -> Boolean,
        preferredMode: String = SttModelResolver.MODE_AUTO,
        thermalTier: String = "ACCURATE",
    ): String = when (val resolved = SttModelResolver.resolve(catalog, installed, preferredMode, thermalTier)) {
        is AppResult.Success -> resolved.value.modelId
        is AppResult.Failure -> ""
    }
}
