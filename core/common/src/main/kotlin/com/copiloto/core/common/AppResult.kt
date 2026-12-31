package com.copiloto.core.common

/**
 * Errores de dominio tipados. Ninguna capa captura excepciones de forma silenciosa:
 * toda anomalía se traduce a un [AppError] y se propaga como [AppResult.Failure].
 */
sealed interface AppError {
    val message: String
    val cause: Throwable?

    data class Config(override val message: String, override val cause: Throwable? = null) : AppError
    data class Model(override val message: String, override val cause: Throwable? = null) : AppError
    data class Audio(override val message: String, override val cause: Throwable? = null) : AppError
    data class Native(override val message: String, override val cause: Throwable? = null) : AppError
    data class Database(override val message: String, override val cause: Throwable? = null) : AppError
    data class Permission(val permission: String) : AppError {
        override val message: String = "Permiso requerido: $permission"
        override val cause: Throwable? = null
    }

    data class NotFound(override val message: String) : AppError {
        override val cause: Throwable? = null
    }

    data class InvalidInput(override val message: String, override val cause: Throwable? = null) : AppError

    data class Unsupported(override val message: String) : AppError {
        override val cause: Throwable? = null
    }

    data class Unexpected(override val message: String, override val cause: Throwable? = null) : AppError
}

/** Resumen corto y seguro de una excepción para logs estructurados (sin stacktrace completo). */
fun Throwable.traceSummary(): String {
    val frame = stackTrace.firstOrNull()?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
    val detail = message?.replace('\n', ' ')?.take(180)
    val type = this@traceSummary.javaClass.simpleName
    return buildString {
        append(type)
        if (!detail.isNullOrBlank()) append(": ").append(detail)
        if (frame != null) append(" @ ").append(frame)
    }
}

fun AppError.traceSummary(): String = cause?.traceSummary() ?: javaClass.simpleName

sealed interface AppResult<out T> {
    data class Success<T>(val value: T) : AppResult<T>
    data class Failure(val error: AppError) : AppResult<Nothing>

    val isSuccess: Boolean get() = this is Success

    fun getOrNull(): T? = (this as? Success)?.value

    fun errorOrNull(): AppError? = (this as? Failure)?.error
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(value))
    is AppResult.Failure -> this
}

inline fun <T> AppResult<T>.onFailure(action: (AppError) -> Unit): AppResult<T> = also {
    if (this is AppResult.Failure) action(error)
}

inline fun <T> AppResult<T>.onSuccess(action: (T) -> Unit): AppResult<T> = also {
    if (this is AppResult.Success) action(value)
}

inline fun <T, R> AppResult<T>.fold(onSuccess: (T) -> R, onFailure: (AppError) -> R): R = when (this) {
    is AppResult.Success -> onSuccess(value)
    is AppResult.Failure -> onFailure(error)
}

/**
 * Ejecuta un bloque capturando únicamente excepciones y convirtiéndolas en un [AppError] tipado.
 * Se usa en fronteras con APIs de Android/JNI; el resto del código no debe usar try/catch genéricos.
 */
inline fun <T> runCatchingApp(
    errorFactory: (Throwable) -> AppError,
    block: () -> T,
): AppResult<T> = try {
    AppResult.Success(block())
} catch (cancellation: kotlinx.coroutines.CancellationException) {
    throw cancellation
} catch (throwable: Throwable) {
    AppResult.Failure(errorFactory(throwable))
}
