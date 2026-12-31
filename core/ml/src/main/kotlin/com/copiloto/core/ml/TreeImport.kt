package com.copiloto.core.ml

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp
import com.copiloto.core.config.ModelSpec
import java.io.InputStream

/**
 * Nodo de un árbol de documentos SAF, independiente de Android para poder probar el
 * escaneo/validación en JVM con un árbol simulado.
 */
data class TreeDocument(
    val id: String,
    val name: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val isDirectory: Boolean,
)

/** Fuente de documentos de un árbol (`ACTION_OPEN_DOCUMENT_TREE`). */
interface TreeDocumentReader {
    fun children(parentId: String): List<TreeDocument>
    fun open(id: String): InputStream
}

data class TreeScanResult(
    val files: List<ImportFile>,
    val fileCount: Int,
    val directoryCount: Int,
    val totalBytes: Long,
    /** Para cada `requiredFiles` del catálogo, si aparece exactamente en la raíz seleccionada. */
    val requiredMatches: Map<String, Boolean>,
    val missingRequired: List<String>,
    /** True si algún requerido falta en la raíz pero existe anidado (p. ej. se eligió la carpeta padre). */
    val parentFolderHint: Boolean,
)

/**
 * Escanea recursivamente un árbol SAF y construye la lista de [ImportFile] con rutas
 * relativas a la carpeta seleccionada. Acepta nombres reales de `espeak-ng-data` (incluidos
 * `voices/!v/...`) y rechaza traversal, controles o profundidad/tamaño abusivos.
 */
object TreeScanner {
    const val MAX_DEPTH = 16
    const val MAX_FILES = 20_000
    const val MAX_DIRECTORIES = 4_000
    const val MAX_RELATIVE_PATH = 240

    fun scan(reader: TreeDocumentReader, rootId: String, spec: ModelSpec): AppResult<TreeScanResult> = runCatchingApp({
        AppError.InvalidInput("No se pudo escanear el árbol SAF: ${it.message ?: it.javaClass.simpleName}", it)
    }) {
        val files = ArrayList<ImportFile>()
        var filesSeen = 0
        var dirsSeen = 1 // la carpeta raíz seleccionada
        var totalBytes = 0L

        fun walk(parentId: String, prefix: String, depth: Int) {
            if (depth > MAX_DEPTH) {
                throw IllegalStateException("Árbol SAF demasiado profundo (límite $MAX_DEPTH niveles)")
            }
            for (node in reader.children(parentId)) {
                val name = validateName(node.name)
                val relative = if (prefix.isEmpty()) name else "$prefix/$name"
                if (relative.length > MAX_RELATIVE_PATH) {
                    throw IllegalStateException("Ruta SAF demasiado larga: $relative")
                }
                if (node.isDirectory) {
                    dirsSeen++
                    if (dirsSeen > MAX_DIRECTORIES) {
                        throw IllegalStateException("Demasiadas carpetas en el árbol SAF (límite $MAX_DIRECTORIES)")
                    }
                    walk(node.id, relative, depth + 1)
                } else {
                    filesSeen++
                    if (filesSeen > MAX_FILES) {
                        throw IllegalStateException("Demasiados archivos en el árbol SAF (límite $MAX_FILES)")
                    }
                    totalBytes += node.sizeBytes.coerceAtLeast(0L)
                    files.add(
                        ImportFile(relative) {
                            reader.open(node.id)
                        },
                    )
                }
            }
        }
        walk(rootId, "", 1)
        if (files.isEmpty()) throw IllegalStateException("La carpeta seleccionada está vacía")

        val matches = spec.requiredFiles.associateWith { required ->
            files.any { it.relativePath == required }
        }
        val missing = matches.filterValues { !it }.keys.toList()
        val parentHint = missing.isNotEmpty() && missing.any { required ->
            files.any { it.relativePath.endsWith("/$required") }
        }
        TreeScanResult(
            files = files,
            fileCount = filesSeen,
            directoryCount = dirsSeen,
            totalBytes = totalBytes,
            requiredMatches = matches,
            missingRequired = missing,
            parentFolderHint = parentHint,
        )
    }

    private fun validateName(name: String): String {
        val clean = name.trim()
        if (clean.isEmpty() || clean == "." || clean == "..") {
            throw IllegalArgumentException("Nombre de documento SAF inválido: '$name'")
        }
        if (clean.contains('/') || clean.contains('\\')) {
            throw IllegalArgumentException("El nombre de documento SAF no puede contener separadores: '$name'")
        }
        if (clean.any { it.code < 0x20 || it.code == 0x7F }) {
            throw IllegalArgumentException("El nombre de documento SAF contiene caracteres de control")
        }
        return clean
    }
}
