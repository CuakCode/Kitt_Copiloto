package com.copiloto.core.ml

import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import com.copiloto.core.config.ModelsCatalogConfig
import java.io.File

data class ModelInstallStatus(
    val modelId: String,
    val spec: ModelSpec,
    val installed: Boolean,
    val primaryFile: File?,
    val installedBytes: Long,
    val missingFiles: List<String>,
)

/** Comprueba qué modelos del catálogo están realmente presentes en `filesDir/models/`. */
class ModelCatalogStatusChecker(private val modelsRoot: File) {

    fun modelDir(modelId: String): File = File(modelsRoot, modelId)

    fun primaryFile(modelId: String, spec: ModelSpec): File? {
        val dir = modelDir(modelId)
        return when (spec.kind) {
            ModelKind.TTS -> {
                val layout = TtsModelLayout.resolve(dir, spec) ?: return null
                if (layout.model.isFile && layout.tokens.isFile && File(layout.dataDir, "phontab").isFile) layout.model else null
            }
            else -> {
                val name = spec.fileName ?: return null
                val file = File(dir, name)
                if (file.isFile && file.length() >= spec.minBytes) file else null
            }
        }
    }

    fun status(modelId: String, spec: ModelSpec): ModelInstallStatus {
        val dir = modelDir(modelId)
        if (!dir.isDirectory) {
            return ModelInstallStatus(modelId, spec, false, null, 0L, requiredPaths(spec))
        }
        val missing = ArrayList<String>()
        var bytes = 0L
        when (spec.kind) {
            ModelKind.TTS -> {
                for (rel in spec.requiredFiles) {
                    val f = File(dir, rel)
                    if (!f.isFile || f.length() == 0L) missing.add(rel) else bytes += f.length()
                }
            }
            else -> {
                val name = spec.fileName ?: ""
                val f = File(dir, name)
                if (!f.isFile) {
                    missing.add(name)
                } else {
                    bytes = f.length()
                    if (f.length() < spec.minBytes) missing.add("$name (tamaño insuficiente)")
                }
            }
        }
        val primary = if (missing.isEmpty()) primaryFile(modelId, spec) else null
        return ModelInstallStatus(modelId, spec, missing.isEmpty() && primary != null, primary, bytes, missing)
    }

    fun all(catalog: ModelsCatalogConfig): List<ModelInstallStatus> =
        catalog.models.map { (id, spec) -> status(id, spec) }

    private fun requiredPaths(spec: ModelSpec): List<String> = when (spec.kind) {
        ModelKind.TTS -> spec.requiredFiles
        else -> listOfNotNull(spec.fileName)
    }
}
