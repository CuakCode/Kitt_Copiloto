package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.traceSummary
import com.copiloto.core.config.ModelKind
import com.copiloto.core.config.ModelSpec
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

data class ImportFile(
    val relativePath: String,
    val opener: () -> InputStream,
)

data class ImportedModel(
    val modelId: String,
    val rootDir: File,
    val primaryFile: File,
    val sha256: String,
    val totalBytes: Long,
)

/**
 * Importador offline de modelos (SAF -> `filesDir/models/<modelId>/`).
 * Valida tamaño, cabecera, contrato ONNX (sesión de prueba), SHA-256 opcional y rutas
 * relativas antes de sustituir atómicamente el modelo existente.
 */
class ModelImporter(
    private val modelsRoot: File,
    private val logger: AppLogger? = null,
    private val modelValidator: (File, ModelSpec) -> AppResult<Unit> = OnnxModelValidator::validateForSpec,
) {

    fun import(
        modelId: String,
        spec: ModelSpec,
        files: List<ImportFile>,
        expectedSha256: String? = null,
    ): AppResult<ImportedModel> {
        if (!MODEL_ID_REGEX.matches(modelId)) {
            return fail(modelId, AppError.InvalidInput("Id de modelo inválido: '$modelId'"))
        }
        if (files.isEmpty()) {
            return fail(modelId, AppError.InvalidInput("No se seleccionó ningún archivo"))
        }
        val normalized = validatePaths(spec, files)
        if (normalized is AppResult.Failure) return fail(modelId, normalized.error)
        val importFiles = (normalized as AppResult.Success).value

        val tempDir = File(modelsRoot, ".tmp-import-$modelId-${System.nanoTime()}")
        val targetDir = File(modelsRoot, modelId)
        val backupDir = File(modelsRoot, ".bak-$modelId-${System.nanoTime()}")
        try {
            if (!tempDir.mkdirs()) {
                return fail(modelId, AppError.Model("No se pudo crear directorio temporal de importación"))
            }
            val copied = copyFiles(importFiles, tempDir)
            if (copied is AppResult.Failure) {
                cleanup(tempDir)
                return fail(modelId, copied.error)
            }
            val totalBytes = (copied as AppResult.Success).value

            val primaryRel = primaryRelativePath(spec)
            val primaryTemp = File(tempDir, primaryRel)
            val validation = validateImported(spec, tempDir, primaryTemp, totalBytes, expectedSha256)
            if (validation is AppResult.Failure) {
                cleanup(tempDir)
                return fail(modelId, validation.error)
            }
            val primarySha = sha256Of(primaryTemp)

            // Sustitución atómica con respaldo del modelo anterior.
            if (targetDir.exists()) {
                if (!targetDir.renameTo(backupDir)) {
                    cleanup(tempDir)
                    return fail(modelId, AppError.Model("No se pudo apartar el modelo anterior de $modelId"))
                }
            }
            if (!tempDir.renameTo(targetDir)) {
                if (backupDir.exists()) backupDir.renameTo(targetDir)
                cleanup(tempDir)
                return fail(modelId, AppError.Model("No se pudo instalar el modelo $modelId"))
            }
            if (backupDir.exists()) cleanup(backupDir)
            val primaryFile = File(targetDir, primaryRel)
            val result = ImportedModel(modelId, targetDir, primaryFile, primarySha, totalBytes)
            logger?.info(
                "MODEL",
                "IMPORT_OK",
                "Modelo importado: $modelId",
                metrics = mapOf("bytes" to totalBytes.toDouble(), "files" to importFiles.size.toDouble()),
                labels = mapOf("modelId" to modelId),
            )
            ModelInstallEvents.notifyChanged()
            return AppResult.Success(result)
        } catch (e: Exception) {
            cleanup(tempDir)
            if (!targetDir.exists() && backupDir.exists()) backupDir.renameTo(targetDir)
            return fail(modelId, AppError.Model("Error importando modelo $modelId: ${e.message}", e))
        } finally {
            if (backupDir.exists()) cleanup(backupDir)
        }
    }

    private fun fail(modelId: String, error: AppError): AppResult.Failure {
        val trace = if (error.cause != null) " (${error.traceSummary()})" else ""
        logger?.warn(
            "MODEL",
            "IMPORT_REJECTED",
            "Importación rechazada para $modelId: ${error.message}$trace",
            labels = mapOf("modelId" to modelId),
        )
        return AppResult.Failure(error)
    }

    private fun validatePaths(spec: ModelSpec, files: List<ImportFile>): AppResult<List<ImportFile>> {
        val sanitized = ArrayList<ImportFile>(files.size)
        val seen = HashSet<String>()
        val requiredTts = spec.requiredFiles.toSet()
        val espeakPrefix = spec.requiredFiles.firstOrNull { it.contains("espeak-ng-data/") }
            ?.substringBefore("/")
            ?.let { "$it/" }
            ?: "espeak-ng-data/"
        for (file in files) {
            val path = normalizeRelativePath(file.relativePath)
            if (!isValidRelativePath(path)) {
                return AppResult.Failure(AppError.InvalidInput("Ruta de archivo inválida: '${file.relativePath}'"))
            }
            // En paquetes Piper se copian solo los requiredFiles y todo el árbol de datos de
            // espeak-ng-data; el resto de archivos extra (README, etc.) se ignoran. Se aceptan
            // nombres reales de espeak-ng-data como `voices/!v/...` y espacios/Unicode.
            if (spec.kind == ModelKind.TTS && path !in requiredTts && !path.startsWith(espeakPrefix)) {
                continue
            }
            if (!seen.add(path)) {
                return AppResult.Failure(AppError.InvalidInput("Archivo duplicado en la importación: '$path'"))
            }
            val mappedPath = when (spec.kind) {
                ModelKind.TTS -> path
                else -> spec.fileName ?: return AppResult.Failure(AppError.InvalidInput("Modelo $spec sin fileName"))
            }
            sanitized.add(ImportFile(mappedPath, file.opener))
        }
        return when (spec.kind) {
            ModelKind.TTS -> {
                val present = sanitized.map { it.relativePath }.toSet()
                val missing = spec.requiredFiles.filter { it !in present }
                if (missing.isNotEmpty()) {
                    AppResult.Failure(AppError.Model("Faltan archivos del paquete Piper: ${missing.joinToString(", ")}"))
                } else {
                    AppResult.Success(sanitized)
                }
            }
            else -> {
                if (sanitized.size != 1) {
                    AppResult.Failure(AppError.InvalidInput("El modelo ${spec.kind} requiere exactamente un archivo"))
                } else {
                    AppResult.Success(sanitized)
                }
            }
        }
    }

    private fun normalizeRelativePath(raw: String): String =
        raw.replace('\\', '/').trim().trimStart('/')

    /**
     * Una ruta relativa es segura si cada segmento no está vacío, no es `.`/`..` y no
     * contiene caracteres de control. No se restringe a ASCII porque espeak-ng-data contiene
     * nombres como `voices/!v/...` (y algunos proveedores pueden añadir espacios/Unicode).
     */
    private fun isValidRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.length > 240) return false
        return path.split('/').all { segment ->
            segment.isNotEmpty() &&
                segment != "." &&
                segment != ".." &&
                segment.none { it.code < 0x20 || it.code == 0x7F }
        }
    }

    private fun copyFiles(files: List<ImportFile>, tempDir: File): AppResult<Long> {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        for (file in files) {
            val target = File(tempDir, file.relativePath)
            val parent = target.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return AppResult.Failure(AppError.Model("No se pudo crear ${parent.absolutePath}"))
            }
            val input = try {
                file.opener()
            } catch (e: Exception) {
                return AppResult.Failure(AppError.Model("No se pudo abrir '${file.relativePath}': ${e.message}", e))
            }
            input.use { stream ->
                FileOutputStream(target).use { out ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(buffer, 0, read)
                        total += read
                        if (total > MAX_IMPORT_BYTES) {
                            return AppResult.Failure(AppError.Model("El paquete supera el tamaño máximo permitido (${MAX_IMPORT_BYTES / (1024 * 1024)} MB)"))
                        }
                    }
                }
            }
        }
        return AppResult.Success(total)
    }

    private fun validateImported(
        spec: ModelSpec,
        tempDir: File,
        primaryFile: File,
        totalBytes: Long,
        expectedSha256: String?,
    ): AppResult<Unit> {
        if (totalBytes < spec.minBytes) {
            return AppResult.Failure(AppError.Model("Tamaño insuficiente: $totalBytes bytes < ${spec.minBytes} mínimos"))
        }
        when (spec.kind) {
            ModelKind.MEL_SPECTROGRAM, ModelKind.EMBEDDING, ModelKind.VAD -> {
                if (primaryFile.length() < spec.minBytes) {
                    return AppResult.Failure(AppError.Model("Archivo ${primaryFile.name} demasiado pequeño"))
                }
                val header = checkOnnxHeader(primaryFile)
                if (header is AppResult.Failure) return header
                val validation = modelValidator(primaryFile, spec)
                if (validation is AppResult.Failure) return validation
            }
            ModelKind.STT -> {
                val magic = checkGgmlMagic(primaryFile)
                if (magic is AppResult.Failure) return magic
            }
            ModelKind.TTS -> {
                for (rel in spec.requiredFiles) {
                    val f = File(tempDir, rel)
                    if (!f.isFile || f.length() <= 0L) {
                        return AppResult.Failure(AppError.Model("Archivo requerido ausente o vacío: $rel"))
                    }
                }
                val modelRel = spec.requiredFiles.firstOrNull { it.endsWith(".onnx") }
                    ?: return AppResult.Failure(AppError.Model("El catálogo Piper no define archivo .onnx"))
                val modelFile = File(tempDir, modelRel)
                val header = checkOnnxHeader(modelFile)
                if (header is AppResult.Failure) return header
                val tokens = TtsModelLayout.resolve(tempDir, spec)?.tokens
                    ?: return AppResult.Failure(AppError.Model("No se pudo resolver tokens.txt"))
                if (tokens.length() < 16L) return AppResult.Failure(AppError.Model("tokens.txt está vacío o corrupto"))
                // Piper no tiene contrato openWakeWord: se valida únicamente que la sesión ONNX carga.
                val probe = modelValidator(modelFile, spec)
                if (probe is AppResult.Failure) return probe
            }
        }
        if (!expectedSha256.isNullOrBlank()) {
            val actual = sha256Of(primaryFile)
            if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                return AppResult.Failure(
                    AppError.Model("SHA-256 no coincide: esperado ${expectedSha256.take(16)}…, obtenido ${actual.take(16)}…"),
                )
            }
        }
        return AppResult.Success(Unit)
    }

    private fun checkOnnxHeader(file: File): AppResult<Unit> {
        val head = ByteArray(16)
        val read = file.inputStream().use { it.read(head) }
        if (read < 2) return AppResult.Failure(AppError.Model("Archivo ONNX vacío"))
        // ModelProto: field 1 (ir_version) tag 0x08 seguido de varint entre 1 y 20.
        if (head[0].toInt() != 0x08) {
            return AppResult.Failure(AppError.Model("Cabecera ONNX inválida (no parece un ModelProto protobuf)"))
        }
        val irVersion = head[1].toInt() and 0x7F
        if (irVersion !in 1..20) {
            return AppResult.Failure(AppError.Model("Versión IR de ONNX no soportada: $irVersion"))
        }
        return AppResult.Success(Unit)
    }

    private fun checkGgmlMagic(file: File): AppResult<Unit> {
        if (file.length() < 16) return AppResult.Failure(AppError.Model("Archivo GGML demasiado pequeño"))
        val head = ByteArray(4)
        file.inputStream().use { it.read(head) }
        val magic = (head[0].toInt() and 0xFF) or
            ((head[1].toInt() and 0xFF) shl 8) or
            ((head[2].toInt() and 0xFF) shl 16) or
            ((head[3].toInt() and 0xFF) shl 24)
        if (magic != GGML_MAGIC) {
            return AppResult.Failure(AppError.Model("Cabecera GGML inválida para modelo Whisper (magic=0x${magic.toUInt().toString(16)})"))
        }
        return AppResult.Success(Unit)
    }

    private fun primaryRelativePath(spec: ModelSpec): String = when (spec.kind) {
        ModelKind.TTS -> spec.requiredFiles.firstOrNull { it.endsWith(".onnx") }
            ?: error("El catálogo Piper debe listar un .onnx")
        else -> spec.fileName ?: error("El catálogo debe listar fileName")
    }

    private fun cleanup(dir: File) {
        if (!dir.exists()) return
        runCatching { dir.deleteRecursively() }
            .onFailure { logger?.warn("MODEL", "CLEANUP_FAILED", "No se pudo limpiar ${dir.name}: ${it.message}") }
    }

    companion object {
        const val GGML_MAGIC: Int = 0x67676d6c
        const val MAX_IMPORT_BYTES: Long = 4L * 1024 * 1024 * 1024
        private val MODEL_ID_REGEX = Regex("^[A-Za-z0-9_\\-]{1,64}$")

        fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
