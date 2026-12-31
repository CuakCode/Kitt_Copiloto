package com.copiloto.feature.enrollment

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.traceSummary
import com.copiloto.core.database.TriggerProfileEntity
import com.copiloto.core.database.TriggerRepository
import com.copiloto.core.database.TriggerSampleEntity
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.domain.EnrollmentPlan
import com.copiloto.core.domain.TriggerEnrollmentUseCase
import kotlinx.coroutines.CancellationException
import kotlin.math.pow

data class EnrollmentSaveTake(
    val sequence: List<FloatArray>,
    val durationMs: Int,
    val rmsDb: Double,
)

data class EnrollmentSaveRequest(
    val plan: EnrollmentPlan,
    val takes: List<EnrollmentSaveTake>,
    val pipelineId: String,
    val embeddingDim: Int,
    val modelId: String,
    val modelSha256: String?,
    val melModelSha256: String?,
    val hasNegative: Boolean,
)

/**
 * Persistencia y trazabilidad `ENROLL` del disparador. Separado del ViewModel para poder
 * probar en JVM el guardado sin audio negativo + `loadActive()` + eventos `SAVE_OK`.
 */
class EnrollmentSaver(
    private val triggerRepo: TriggerRepository,
    private val logger: AppLogger,
    private val statusHolder: DrivingStatusHolder,
    private val pipelineReadyProvider: () -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun save(request: EnrollmentSaveRequest): AppResult<Long> {
        logger.info(
            "ENROLL",
            "SAVE_START",
            "Iniciando guardado del disparador",
            metrics = mapOf(
                "takes" to request.takes.size.toDouble(),
                "hasNegative" to if (request.hasNegative) 1.0 else 0.0,
            ),
            labels = mapOf("pipelineId" to request.pipelineId),
        )
        if (request.takes.size < TriggerEnrollmentUseCase.MIN_TAKES) {
            val message = "Se necesitan al menos ${TriggerEnrollmentUseCase.MIN_TAKES} tomas válidas (hay ${request.takes.size})"
            return reject("pocas_tomas", message)
        }
        if (request.takes.any { it.sequence.isEmpty() }) {
            return reject("secuencia_vacia", "Alguna toma no contiene embeddings; repítela")
        }
        if (request.embeddingDim <= 0 || request.takes.any { take -> take.sequence.any { it.size != request.embeddingDim } }) {
            return reject("dimension_invalida", "Embeddings incompatibles con ${request.embeddingDim}-d de ${request.pipelineId}")
        }
        val now = clock()
        val profile = TriggerProfileEntity(
            name = "Palabra/frase openWakeWord",
            kind = TriggerEnrollmentUseCase.KIND_WORD,
            modelId = request.modelId,
            modelSha256 = request.modelSha256,
            threshold = request.plan.threshold,
            centroid = request.plan.centroid,
            bandLowHz = 0.0,
            bandHighHz = 0.0,
            sampleCount = request.takes.size,
            updatedAt = now,
            pipelineId = request.pipelineId,
            embeddingDim = request.embeddingDim,
            melModelSha256 = request.melModelSha256,
        )
        val samples = request.takes.mapIndexed { index, take ->
            val flattened = FloatArray(take.sequence.size * request.embeddingDim)
            take.sequence.forEachIndexed { i, emb ->
                System.arraycopy(emb, 0, flattened, i * request.embeddingDim, request.embeddingDim)
            }
            TriggerSampleEntity(
                triggerId = 0,
                embedding = flattened,
                rms = 10.0.pow(take.rmsDb / 20.0),
                durationMs = take.durationMs,
                isNegative = false,
                createdAt = now + index,
                embeddingCount = take.sequence.size,
                embeddingDim = request.embeddingDim,
            )
        }
        return try {
            val profileId = triggerRepo.save(profile, samples)
            logger.info(
                "ENROLL",
                "SAVE_OK",
                if (request.hasNegative) {
                    "Disparador guardado con calibración de música"
                } else {
                    "Disparador guardado sin calibración de música (umbral por defecto)"
                },
                metrics = mapOf(
                    "profileId" to profileId.toDouble(),
                    "threshold" to request.plan.threshold,
                    "hasNegative" to if (request.hasNegative) 1.0 else 0.0,
                    "embeddingDim" to request.embeddingDim.toDouble(),
                    "samples" to samples.size.toDouble(),
                ),
                labels = mapOf("pipelineId" to request.pipelineId),
            )
            statusHolder.update {
                it.copy(
                    triggerConfigured = pipelineReadyProvider(),
                    lastError = null,
                )
            }
            AppResult.Success(profileId)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            logger.error(
                "ENROLL",
                "SAVE_FAILED",
                "No se pudo guardar el disparador: ${e.message} (${e.traceSummary()})",
                labels = mapOf("pipelineId" to request.pipelineId),
            )
            AppResult.Failure(AppError.Database("No se pudo guardar el disparador: ${e.message}", e))
        }
    }

    fun reject(reason: String, message: String): AppResult.Failure {
        logger.warn(
            "ENROLL",
            "SAVE_REJECTED",
            "Guardado rechazado: $message",
            labels = mapOf("reason" to reason),
        )
        return AppResult.Failure(AppError.InvalidInput(message))
    }
}
