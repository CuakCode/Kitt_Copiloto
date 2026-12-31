package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import com.copiloto.core.config.OPENWAKEWORD_PIPELINE_ID
import com.copiloto.core.config.ModelsCatalogConfig
import java.io.File

data class OpenWakeWordModels(
    val pipelineId: String,
    val melSpec: ModelSpec,
    val melFile: File,
    val embeddingSpec: ModelSpec,
    val embeddingFile: File,
)

data class OpenWakeWordPipelineStatus(
    val ready: Boolean,
    val missingSlots: List<String>,
    val detail: String,
)

/** Resolución y estado del pipeline openWakeWord (melspectrogram.onnx + embedding_model.onnx). */
object OpenWakeWordPipeline {
    const val PIPELINE_ID = OPENWAKEWORD_PIPELINE_ID
    const val EMBEDDING_DIM = 96
    const val MEL_MODEL_ID = "openwakeword_mel"
    const val EMBEDDING_MODEL_ID = "openwakeword_embedding"

    private const val MEL_SLOT = "openWakeWord Melspectrogram (melspectrogram.onnx)"
    private const val EMBEDDING_SLOT = "openWakeWord Embedding (embedding_model.onnx)"

    fun resolve(checker: ModelCatalogStatusChecker, catalog: ModelsCatalogConfig): AppResult<OpenWakeWordModels> {
        val profile = catalog.activeProfile
        val melSpec = catalog.models[profile.melExtractor]
            ?: return AppResult.Failure(AppError.Config("El catálogo no define el extractor mel '${profile.melExtractor}'"))
        val embeddingSpec = catalog.models[profile.embeddingExtractor]
            ?: return AppResult.Failure(AppError.Config("El catálogo no define el extractor de embeddings '${profile.embeddingExtractor}'"))
        if (melSpec.kind != ModelKind.MEL_SPECTROGRAM) {
            return AppResult.Failure(AppError.Config("'${profile.melExtractor}' debe ser de tipo MEL_SPECTROGRAM"))
        }
        if (embeddingSpec.kind != ModelKind.EMBEDDING) {
            return AppResult.Failure(AppError.Config("'${profile.embeddingExtractor}' debe ser de tipo EMBEDDING"))
        }
        val missing = missingSlots(checker, profile.melExtractor, melSpec, profile.embeddingExtractor, embeddingSpec)
        if (missing.isNotEmpty()) {
            return AppResult.Failure(AppError.NotFound("Falta importar ${missing.joinToString(" y ")} en Ajustes > Modelos"))
        }
        val melFile = checker.primaryFile(profile.melExtractor, melSpec)
            ?: return AppResult.Failure(AppError.NotFound("Falta importar $MEL_SLOT en Ajustes > Modelos"))
        val embeddingFile = checker.primaryFile(profile.embeddingExtractor, embeddingSpec)
            ?: return AppResult.Failure(AppError.NotFound("Falta importar $EMBEDDING_SLOT en Ajustes > Modelos"))
        val pipelineId = melSpec.pipelineId
        if (pipelineId.isNullOrBlank() || pipelineId != embeddingSpec.pipelineId) {
            return AppResult.Failure(AppError.Config("Los modelos openWakeWord no comparten pipelineId en el catálogo"))
        }
        return AppResult.Success(
            OpenWakeWordModels(
                pipelineId = pipelineId,
                melSpec = melSpec,
                melFile = melFile,
                embeddingSpec = embeddingSpec,
                embeddingFile = embeddingFile,
            ),
        )
    }

    fun status(checker: ModelCatalogStatusChecker, catalog: ModelsCatalogConfig): OpenWakeWordPipelineStatus {
        val profile = catalog.activeProfile
        val melSpec = catalog.models[profile.melExtractor]
        val embeddingSpec = catalog.models[profile.embeddingExtractor]
        if (melSpec == null || embeddingSpec == null) {
            return OpenWakeWordPipelineStatus(false, listOf(MEL_SLOT, EMBEDDING_SLOT), "Catálogo openWakeWord incompleto")
        }
        val missing = missingSlots(checker, profile.melExtractor, melSpec, profile.embeddingExtractor, embeddingSpec)
        return if (missing.isEmpty()) {
            OpenWakeWordPipelineStatus(true, emptyList(), "Pipeline openWakeWord listo ($PIPELINE_ID)")
        } else {
            OpenWakeWordPipelineStatus(false, missing, "Falta importar: ${missing.joinToString(", ")}")
        }
    }

    private fun missingSlots(
        checker: ModelCatalogStatusChecker,
        melId: String,
        melSpec: ModelSpec,
        embeddingId: String,
        embeddingSpec: ModelSpec,
    ): List<String> {
        val missing = ArrayList<String>(2)
        if (checker.primaryFile(melId, melSpec) == null) missing.add(MEL_SLOT)
        if (checker.primaryFile(embeddingId, embeddingSpec) == null) missing.add(EMBEDDING_SLOT)
        return missing
    }
}
