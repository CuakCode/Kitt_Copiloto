package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.traceSummary

data class TreeImportFlowResult(
    val ok: Boolean,
    val cancelled: Boolean = false,
    val message: String,
    val imported: ImportedModel? = null,
)

/**
 * Flujo trazable de importación de carpeta Piper, independiente de Android. Concentra los
 * eventos `IMPORT_TREE_START/RESULT/SCANNED` y `IMPORT_REJECTED` para que el ViewModel no
 * pierda cancelaciones, excepciones del `ContentResolver` ni carpetas padre equivocadas.
 */
class PiperTreeImportFlow(
    private val logger: AppLogger,
    private val redactor: com.copiloto.core.common.PiiRedactor = com.copiloto.core.common.PiiRedactor(),
) {

    fun start(slot: String, provider: String? = null) {
        logger.info(
            "MODEL",
            "IMPORT_TREE_START",
            "Inicio de selección de carpeta para $slot",
            labels = buildMap {
                put("slot", slot)
                if (!provider.isNullOrBlank()) put("provider", provider)
            },
        )
    }

    fun cancelled(slot: String, provider: String? = null): TreeImportFlowResult {
        logger.warn(
            "MODEL",
            "IMPORT_TREE_RESULT",
            "Selección de carpeta cancelada para $slot",
            metrics = mapOf("cancelled" to 1.0),
            labels = buildMap {
                put("slot", slot)
                if (!provider.isNullOrBlank()) put("provider", provider)
            },
        )
        return TreeImportFlowResult(ok = false, cancelled = true, message = "Selección de carpeta cancelada")
    }

    fun safeUriLabel(uriText: String, scheme: String?, authority: String?): String {
        val provider = authority ?: "desconocido"
        return "${scheme ?: "content"}://$provider/tree#${redactor.hashPrefix(uriText)}"
    }

    /** Registra inmediatamente la URI recibida (o su cancelación) antes de escanear. */
    fun resultReceived(
        slot: String,
        uriLabel: String,
        provider: String?,
        persistablePermission: Boolean,
    ) {
        logger.info(
            "MODEL",
            "IMPORT_TREE_RESULT",
            "Carpeta seleccionada para $slot",
            metrics = mapOf(
                "cancelled" to 0.0,
                "persistable" to if (persistablePermission) 1.0 else 0.0,
            ),
            labels = mapOf("slot" to slot, "uri" to uriLabel, "provider" to (provider ?: "desconocido")),
        )
    }

    /**
     * Registra el escaneo y decide si se importa. [importPackage] solo se invoca cuando el
     * árbol contiene todos los `requiredFiles`.
     */
    fun selected(
        slot: String,
        uriLabel: String,
        provider: String?,
        shaProvided: Boolean,
        scan: AppResult<TreeScanResult>,
        importPackage: (TreeScanResult) -> AppResult<ImportedModel>,
    ): TreeImportFlowResult {
        val providerLabel = provider ?: "desconocido"
        if (scan is AppResult.Failure) {
            val error = scan.error
            val detail = if (error.cause != null) "${error.message} (${error.traceSummary()})" else error.message
            val message = "No se pudo leer la carpeta seleccionada: ${error.message}"
            logger.warn(
                "MODEL",
                "IMPORT_REJECTED",
                "Importación rechazada para $slot: $detail",
                labels = mapOf("slot" to slot, "provider" to providerLabel, "uri" to uriLabel),
            )
            return TreeImportFlowResult(ok = false, message = message)
        }
        val result = (scan as AppResult.Success).value
        val requiredMetrics = LinkedHashMap<String, Double>()
        for ((path, found) in result.requiredMatches) {
            val key = "required_" + path.replace('/', '.').replace(' ', '_')
            requiredMetrics[key] = if (found) 1.0 else 0.0
        }
        logger.info(
            "MODEL",
            "IMPORT_TREE_SCANNED",
            "Árbol SAF escaneado para $slot",
            metrics = mapOf(
                "files" to result.fileCount.toDouble(),
                "dirs" to result.directoryCount.toDouble(),
                "bytes" to result.totalBytes.toDouble(),
            ) + requiredMetrics,
            labels = mapOf(
                "slot" to slot,
                "provider" to providerLabel,
                "missing" to result.missingRequired.joinToString(",").ifEmpty { "ninguno" },
            ),
        )
        if (result.missingRequired.isNotEmpty()) {
            val missing = result.missingRequired.joinToString(", ")
            val message = if (result.parentFolderHint) {
                "Carpeta incorrecta: faltan $missing en la raíz seleccionada. Selecciona la carpeta piper_es, no su carpeta padre."
            } else {
                "Faltan archivos requeridos en la carpeta seleccionada: $missing"
            }
            logger.warn(
                "MODEL",
                "IMPORT_REJECTED",
                "Importación rechazada para $slot: $message",
                labels = mapOf(
                    "slot" to slot,
                    "provider" to providerLabel,
                    "missing" to result.missingRequired.joinToString(","),
                ),
            )
            return TreeImportFlowResult(ok = false, message = message)
        }
        if (shaProvided) {
            logger.warn(
                "MODEL",
                "IMPORT_SHA_IGNORED",
                "SHA-256 esperado ignorado al importar carpeta $slot: solo se aplica a modelos de archivo único; se valida estructura y ONNX",
                labels = mapOf("slot" to slot),
            )
        }
        val imported = importPackage(result)
        return when (imported) {
            is AppResult.Success -> TreeImportFlowResult(
                ok = true,
                message = "Paquete Piper importado y validado (${result.fileCount} archivos, ${result.totalBytes} bytes)" +
                    if (shaProvided) " · SHA-256 ignorado en carpetas (solo aplica a archivo único)" else "",
                imported = imported.value,
            )
            is AppResult.Failure -> TreeImportFlowResult(
                ok = false,
                message = "Importación rechazada: ${imported.error.message}",
            )
        }
    }

    fun logPersistPermissionFailure(slot: String, provider: String?, error: AppError) {
        logger.warn(
            "MODEL",
            "IMPORT_TREE_PERMISSION",
            "No se pudo persistir el permiso de lectura del árbol; se continúa con el permiso temporal: ${error.message}",
            labels = mapOf("slot" to slot, "provider" to (provider ?: "desconocido")),
        )
    }

    fun unexpected(slot: String, provider: String?, uriLabel: String, error: Throwable): TreeImportFlowResult {
        logger.warn(
            "MODEL",
            "IMPORT_REJECTED",
            "Importación rechazada para $slot: error inesperado (${error.traceSummary()})",
            labels = mapOf("slot" to slot, "provider" to (provider ?: "desconocido"), "uri" to uriLabel),
        )
        return TreeImportFlowResult(
            ok = false,
            message = "Importación rechazada: error inesperado (${error.message ?: error.javaClass.simpleName})",
        )
    }
}
