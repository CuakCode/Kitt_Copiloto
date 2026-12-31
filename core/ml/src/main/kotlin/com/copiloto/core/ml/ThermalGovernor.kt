package com.copiloto.core.ml

import android.content.Context
import android.os.PowerManager
import com.copiloto.core.common.AppLogger
import com.copiloto.core.config.AudioDefaultsConfig
import com.copiloto.core.config.ThermalProfile
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ThermalAction(
    val mode: String,
    val sttModelTier: String,
    val whisperThreads: Int,
    val triggerHopMs: Int,
    val pauseCapture: Boolean,
    val thermalStatus: Int = 0,
)

/** Política pura de degradación térmica a partir de `audio_defaults.json`. */
object ThermalPolicy {
    fun resolve(thermalStatus: Int, profiles: List<ThermalProfile>): ThermalAction {
        val status = thermalStatus.coerceIn(0, 6)
        val sorted = profiles.sortedBy { it.maxThermalStatus }
        val profile = sorted.firstOrNull { status <= it.maxThermalStatus } ?: sorted.lastOrNull()
        if (profile == null) {
            return ThermalAction(
                mode = if (status >= 4) "CRITICAL" else "NORMAL",
                sttModelTier = "FAST",
                whisperThreads = if (status >= 3) 1 else 2,
                triggerHopMs = if (status >= 3) 30 else 10,
                pauseCapture = status >= 4,
                thermalStatus = status,
            )
        }
        return ThermalAction(
            mode = profile.name,
            sttModelTier = profile.sttModelTier,
            whisperThreads = profile.whisperThreads.coerceIn(1, 8),
            triggerHopMs = profile.triggerHopMs.coerceIn(5, 300),
            pauseCapture = profile.pauseCapture,
            thermalStatus = status,
        )
    }
}

/**
 * Observa `PowerManager.ThermalStatus` (API 29+) y publica la acción térmica vigente.
 * El orquestador ajusta hilos de Whisper, hop del disparador o pausa la captura.
 */
class ThermalGovernor(
    context: Context,
    private val configProvider: () -> AudioDefaultsConfig,
    private val logger: AppLogger,
    private val executor: Executor = Executor { command -> command.run() },
) : AutoCloseable {

    private val powerManager: PowerManager? = context.getSystemService(PowerManager::class.java)
    private val _action = MutableStateFlow(ThermalPolicy.resolve(powerManager?.currentThermalStatus ?: 0, configProvider().thermalProfiles))
    val action: StateFlow<ThermalAction> = _action.asStateFlow()

    @Volatile
    private var closed = false
    private var registered = false

    private val listener = PowerManager.OnThermalStatusChangedListener { status ->
        update(status)
    }

    init {
        val pm = powerManager
        if (pm != null) {
            try {
                pm.addThermalStatusListener(executor, listener)
                registered = true
            } catch (e: RuntimeException) {
                logger.warn("ML", "THERMAL_UNAVAILABLE", "No se pudo registrar listener térmico: ${e.message}")
            }
        }
    }

    fun refresh() {
        update(powerManager?.currentThermalStatus ?: 0)
    }

    private fun update(status: Int) {
        if (closed) return
        val next = ThermalPolicy.resolve(status, configProvider().thermalProfiles)
        val previous = _action.value
        if (next != previous) {
            _action.value = next
            logger.warn(
                "ML",
                "THERMAL_CHANGE",
                "Perfil térmico ${previous.mode} -> ${next.mode}",
                metrics = mapOf(
                    "thermalStatus" to status.toDouble(),
                    "threads" to next.whisperThreads.toDouble(),
                    "hopMs" to next.triggerHopMs.toDouble(),
                    "pause" to if (next.pauseCapture) 1.0 else 0.0,
                ),
            )
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val pm = powerManager
        if (pm != null && registered) {
            try {
                pm.removeThermalStatusListener(listener)
            } catch (_: RuntimeException) {
                // el listener pudo eliminarse al morir el proceso
            }
            registered = false
        }
    }
}
