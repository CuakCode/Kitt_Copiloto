package com.copiloto.core.mlnative

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp

private fun logNativeLinkError(logger: AppLogger?, operation: String, error: Throwable): AppResult.Failure {
    val message = "Error JNI en $operation: ${error.javaClass.name}: ${error.message ?: "sin detalle"}"
    if (error is UnsatisfiedLinkError) {
        logger?.error(
            "MODEL",
            "NATIVE_LINK_ERROR",
            message,
            labels = mapOf("op" to operation, "error" to error.javaClass.name),
        )
    }
    return AppResult.Failure(AppError.Native(message, error))
}

/** Acceso JNI a las rutinas DSP en C++ (mismo contrato que core:audio). */
object NativeDsp {
    init {
        NativeLibraryLoader.ensureLoaded()
    }

    private external fun nativeBiquadBandpass(samples: FloatArray, sampleRate: Double, lowHz: Double, highHz: Double, q: Double)
    private external fun nativeRms(samples: FloatArray): Double
    private external fun nativeResample(samples: FloatArray, inRate: Int, outRate: Int): FloatArray?
    private external fun nativeGoertzelPower(samples: FloatArray, sampleRate: Double, freqHz: Double): Double

    private fun loadedOrThrow() {
        val load = NativeLibraryLoader.ensureLoaded()
        if (load is AppResult.Failure) {
            val error = UnsatisfiedLinkError(load.error.message)
            error.initCause(load.error.cause)
            throw error
        }
    }

    fun biquadBandpassInPlace(samples: FloatArray, sampleRate: Double, lowHz: Double, highHz: Double, q: Double = 0.0) {
        loadedOrThrow()
        nativeBiquadBandpass(samples, sampleRate, lowHz, highHz, q)
    }

    fun rms(samples: FloatArray): Double {
        loadedOrThrow()
        return nativeRms(samples)
    }

    fun resample(samples: FloatArray, inRate: Int, outRate: Int): AppResult<FloatArray> {
        val load = NativeLibraryLoader.ensureLoaded()
        if (load is AppResult.Failure) return load
        return runCatchingApp({
            AppError.Native("Error remuestreando: ${it.javaClass.name}: ${it.message}", it)
        }) {
            nativeResample(samples, inRate, outRate)
                ?: throw IllegalStateException("nativeResample devolvió null (inRate=$inRate, outRate=$outRate)")
        }
    }

    fun goertzelPower(samples: FloatArray, sampleRate: Double, freqHz: Double): Double {
        loadedOrThrow()
        return nativeGoertzelPower(samples, sampleRate, freqHz)
    }
}

object NativeLibraryLoader {
    @Volatile
    private var loaded = false
    @Volatile
    private var lastFailure: String? = null
    @Volatile
    private var attachedLogger: AppLogger? = null
    private val lock = Any()

    fun attachLogger(logger: AppLogger) {
        attachedLogger = logger
    }

    fun ensureLoaded(logger: AppLogger? = null): AppResult<Unit> {
        if (loaded) return AppResult.Success(Unit)
        val log = logger ?: attachedLogger
        synchronized(lock) {
            if (loaded) return AppResult.Success(Unit)
            try {
                // libcopiloto_native.so declara DT_NEEDED libonnxruntime.so. Se precarga la
                // librería de ONNX Runtime (misma versión del AAR) para fijar el orden y dar
                // un diagnóstico claro si faltara; el linker también la resolvería por SONAME.
                try {
                    System.loadLibrary("onnxruntime")
                } catch (e: UnsatisfiedLinkError) {
                    val msg = "No se pudo precargar libonnxruntime.so: ${e.javaClass.name}: ${e.message ?: "sin detalle"}"
                    log?.warn(
                        "MODEL",
                        "NATIVE_LOAD_ONNXRUNTIME_FAILED",
                        msg,
                        labels = mapOf("library" to "onnxruntime", "error" to e.javaClass.name),
                    )
                }
                System.loadLibrary("copiloto_native")
                loaded = true
                lastFailure = null
                log?.info(
                    "MODEL",
                    "NATIVE_LOADED",
                    "Librería nativa libcopiloto_native.so cargada",
                    labels = mapOf("library" to "copiloto_native"),
                )
                return AppResult.Success(Unit)
            } catch (t: Throwable) {
                val message = "No se pudo cargar libcopiloto_native.so: ${t.javaClass.name}: ${t.message ?: "sin detalle"}"
                lastFailure = message
                log?.error(
                    "MODEL",
                    "NATIVE_LOAD_FAILED",
                    message,
                    labels = mapOf("library" to "copiloto_native", "error" to t.javaClass.name),
                )
                return AppResult.Failure(AppError.Native(message, t))
            }
        }
    }

    fun isLoaded(): Boolean = loaded

    fun lastError(): String? = lastFailure
}

/** Contexto nativo de whisper.cpp. AutoCloseable: libera el contexto C++ al cerrar. */
class WhisperNative private constructor(
    private var handle: Long,
    private val logger: AppLogger?,
) : AutoCloseable {
    private val lock = Any()

    fun transcribe(
        samples: FloatArray,
        sampleRate: Int,
        threads: Int,
        language: String,
        initialPrompt: String,
        temperature: Float = 0.0f,
        noTimestamps: Boolean = true,
        beamSize: Int = 1,
        audioCtx: Int = 1500,
    ): AppResult<String> = synchronized(lock) {
        if (handle == 0L) return AppResult.Failure(AppError.Native("Contexto Whisper cerrado"))
        val result = try {
            nativeTranscribe(handle, samples, sampleRate, threads, language, initialPrompt, temperature, noTimestamps, beamSize, audioCtx)
        } catch (t: Throwable) {
            return logNativeLinkError(logger, "WhisperNative.transcribe", t)
        }
        if (result == null) {
            AppResult.Failure(AppError.Native("Whisper falló: ${try { nativeLastError() } catch (t: Throwable) { "error JNI ${t.javaClass.name}: ${t.message}" }}"))
        } else {
            AppResult.Success(result)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                try {
                    nativeRelease(handle)
                } catch (t: Throwable) {
                    logNativeLinkError(logger, "WhisperNative.close", t)
                } finally {
                    handle = 0L
                }
            }
        }
    }

    private external fun nativeTranscribe(
        handle: Long,
        samples: FloatArray,
        sampleRate: Int,
        threads: Int,
        language: String,
        initialPrompt: String,
        temperature: Float,
        noTimestamps: Boolean,
        beamSize: Int,
        audioCtx: Int,
    ): String?

    private external fun nativeRelease(handle: Long)
    private external fun nativeLastError(): String

    companion object {
        fun create(modelPath: String, logger: AppLogger? = null): AppResult<WhisperNative> {
            val load = NativeLibraryLoader.ensureLoaded(logger)
            if (load is AppResult.Failure) return load
            return try {
                val handle = nativeCreate(modelPath)
                if (handle == 0L) {
                    AppResult.Failure(AppError.Native("Error cargando modelo Whisper: ${nativeLastError()}"))
                } else {
                    AppResult.Success(WhisperNative(handle, logger))
                }
            } catch (t: Throwable) {
                logNativeLinkError(logger, "WhisperNative.create", t)
            }
        }

        private external fun nativeCreate(modelPath: String): Long
        private external fun nativeLastError(): String
    }
}

/** Contexto nativo de Piper TTS vía sherpa-onnx. AutoCloseable. */
class SherpaTtsNative private constructor(
    private var handle: Long,
    val sampleRate: Int,
    val numSpeakers: Int,
    private val logger: AppLogger?,
) : AutoCloseable {
    private val lock = Any()

    fun synthesize(text: String, speakerId: Int = 0, speed: Float = 1.0f): AppResult<FloatArray> = synchronized(lock) {
        if (handle == 0L) return AppResult.Failure(AppError.Native("Motor Piper cerrado"))
        val samples = try {
            nativeSynthesize(handle, text, speakerId, speed)
        } catch (t: Throwable) {
            return logNativeLinkError(logger, "SherpaTtsNative.synthesize", t)
        }
        if (samples == null || samples.isEmpty()) {
            AppResult.Failure(AppError.Native("Piper no generó audio: ${try { nativeLastError() } catch (t: Throwable) { "error JNI ${t.javaClass.name}: ${t.message}" }}"))
        } else {
            AppResult.Success(samples)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                try {
                    nativeRelease(handle)
                } catch (t: Throwable) {
                    logNativeLinkError(logger, "SherpaTtsNative.close", t)
                } finally {
                    handle = 0L
                }
            }
        }
    }

    private external fun nativeSynthesize(handle: Long, text: String, speakerId: Int, speed: Float): FloatArray?
    private external fun nativeRelease(handle: Long)
    private external fun nativeLastError(): String

    companion object {
        fun create(
            modelPath: String,
            tokensPath: String,
            lexiconPath: String = "",
            dataDir: String = "",
            numThreads: Int = 1,
            logger: AppLogger? = null,
        ): AppResult<SherpaTtsNative> {
            val load = NativeLibraryLoader.ensureLoaded(logger)
            if (load is AppResult.Failure) return load
            return try {
                val handle = nativeCreate(modelPath, tokensPath, lexiconPath, dataDir, numThreads)
                if (handle == 0L) {
                    AppResult.Failure(AppError.Native("Error cargando Piper TTS: ${nativeLastError()}"))
                } else {
                    AppResult.Success(SherpaTtsNative(handle, nativeSampleRate(handle), nativeNumSpeakers(handle), logger))
                }
            } catch (t: Throwable) {
                logNativeLinkError(logger, "SherpaTtsNative.create", t)
            }
        }

        private external fun nativeCreate(
            modelPath: String,
            tokensPath: String,
            lexiconPath: String,
            dataDir: String,
            numThreads: Int,
        ): Long
        private external fun nativeSampleRate(handle: Long): Int
        private external fun nativeNumSpeakers(handle: Long): Int
        private external fun nativeLastError(): String
    }
}
