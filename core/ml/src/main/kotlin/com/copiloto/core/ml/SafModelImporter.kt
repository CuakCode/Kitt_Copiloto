package com.copiloto.core.ml

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp
import com.copiloto.core.config.ModelSpec
import java.io.IOException
import java.io.InputStream

/**
 * Adaptador Storage Access Framework: convierte un URI de documento o de árbol
 * (`ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`) en [ImportFile] con rutas
 * relativas validadas después por [ModelImporter].
 */
object SafModelImporter {

    fun singleFile(context: Context, uri: Uri, fallbackName: String? = null): AppResult<ImportFile> = runCatchingApp({
        AppError.InvalidInput("No se pudo leer el documento SAF: ${it.message}", it)
    }) {
        val name = displayName(context, uri) ?: fallbackName
            ?: throw IllegalStateException("El documento no tiene nombre")
        ImportFile(name) {
            context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("openInputStream devolvió null para el documento seleccionado")
        }
    }

    /**
     * Escanea el árbol seleccionado mediante `DocumentsContract` (sin `DocumentFile`, que
     * hace consultas extra por nodo) y devuelve el resumen del escaneo para trazabilidad
     * (`IMPORT_TREE_SCANNED`) y validación temprana de `requiredFiles`.
     */
    fun tree(context: Context, treeUri: Uri, spec: ModelSpec): AppResult<TreeScanResult> {
        val rootId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            return AppResult.Failure(AppError.InvalidInput("URI de árbol SAF inválida: ${e.message}", e))
        }
        if (rootId.isBlank()) {
            return AppResult.Failure(AppError.InvalidInput("URI de árbol SAF sin id de documento"))
        }
        return TreeScanner.scan(AndroidTreeReader(context.contentResolver, treeUri), rootId, spec)
    }

    /**
     * Intenta persistir el permiso de lectura del árbol. En algunos proveedores de Android 16
     * (`DownloadsProvider`, `ExternalStorageProvider`) puede lanzar `SecurityException` si el
     * flag no es persistible; no es bloqueante porque la copia se hace con el permiso temporal.
     */
    fun takePersistableReadPermission(context: Context, uri: Uri): AppResult<Unit> = runCatchingApp({
        AppError.InvalidInput("No se pudo persistir el permiso de lectura SAF: ${it.message}", it)
    }) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun displayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private class AndroidTreeReader(
        private val resolver: ContentResolver,
        private val treeUri: Uri,
    ) : TreeDocumentReader {

        override fun children(parentId: String): List<TreeDocument> {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val withSize = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            val withoutSize = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            val cursor = try {
                resolver.query(childrenUri, withSize, null, null, null)
            } catch (e: IllegalArgumentException) {
                // Algunos proveedores no aceptan COLUMN_SIZE en la proyección.
                resolver.query(childrenUri, withoutSize, null, null, null)
            } ?: throw IllegalStateException("ContentResolver.query devolvió null para la carpeta del árbol SAF")
            cursor.use { c ->
                val idIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val out = ArrayList<TreeDocument>(c.count.coerceAtLeast(0))
                while (c.moveToNext()) {
                    val id = c.getString(idIdx) ?: continue
                    val name = c.getString(nameIdx) ?: continue
                    val mime = c.getString(mimeIdx)
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                    out.add(
                        TreeDocument(
                            id = id,
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        ),
                    )
                }
                return out
            }
        }

        override fun open(id: String): InputStream {
            val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            return resolver.openInputStream(documentUri)
                ?: throw IOException("openInputStream devolvió null para un documento del árbol SAF")
        }
    }
}

/** Comprueba que un InputStream se puede abrir (para validar permisos SAF antes de importar). */
fun ImportFile.probeReadable(): AppResult<Unit> = runCatchingApp({
    AppError.InvalidInput("No se pudo abrir ${relativePath}: ${it.message}", it)
}) {
    opener().use { stream: InputStream -> if (stream.read() < 0) Unit }
}
