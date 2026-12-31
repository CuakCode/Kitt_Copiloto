package com.copiloto.core.ml

import com.copiloto.core.config.ModelSpec
import java.io.File

data class PiperModelFiles(
    val model: File,
    val tokens: File,
    val dataDir: File,
)

/** Resuelve las rutas de un paquete Piper a partir de `requiredFiles` del catálogo. */
object TtsModelLayout {
    fun resolve(modelDir: File, spec: ModelSpec): PiperModelFiles? {
        val required = spec.requiredFiles
        val modelRel = required.firstOrNull { it.endsWith(".onnx") } ?: return null
        val tokensRel = required.firstOrNull { it.endsWith("tokens.txt") } ?: return null
        val dataRel = required.firstOrNull { it.contains("espeak-ng-data/") }?.substringBefore("/") ?: return null
        return PiperModelFiles(
            model = File(modelDir, modelRel),
            tokens = File(modelDir, tokensRel),
            dataDir = File(modelDir, dataRel),
        )
    }
}
