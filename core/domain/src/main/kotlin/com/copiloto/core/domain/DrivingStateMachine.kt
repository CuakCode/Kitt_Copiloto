package com.copiloto.core.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface DrivingState {
    data object Idle : DrivingState
    data object Armed : DrivingState
    data object Beep : DrivingState
    data object Listening : DrivingState
    data object Transcribing : DrivingState
    data object Confirming : DrivingState
    data object Acting : DrivingState
    data class Cooldown(val returnToArmed: Boolean = true) : DrivingState
    data class PausedThermal(val thermalStatus: Int) : DrivingState
    data object PausedCall : DrivingState
    data class Error(val message: String) : DrivingState

    val label: String
        get() = when (this) {
            Idle -> "IDLE"
            Armed -> "ARMED"
            Beep -> "BEEP"
            Listening -> "LISTENING"
            Transcribing -> "TRANSCRIBING"
            Confirming -> "CONFIRMING"
            Acting -> "ACTING"
            is Cooldown -> "COOLDOWN"
            is PausedThermal -> "PAUSED_THERMAL"
            PausedCall -> "PAUSED_CALL"
            is Error -> "ERROR"
        }
}

sealed interface DrivingEvent {
    data object Arm : DrivingEvent
    data object Disarm : DrivingEvent
    data object Trigger : DrivingEvent
    data object BeepFinished : DrivingEvent
    data object CaptureFinished : DrivingEvent
    data object RequestConfirmation : DrivingEvent
    data object Confirm : DrivingEvent
    data object Deny : DrivingEvent
    data object TranscriptReady : DrivingEvent
    data object ActionFinished : DrivingEvent
    data object CooldownFinished : DrivingEvent
    data object CallStarted : DrivingEvent
    data object CallEnded : DrivingEvent
    data class ThermalChanged(val thermalStatus: Int, val pause: Boolean) : DrivingEvent
    data class Failure(val message: String) : DrivingEvent
    data object Recover : DrivingEvent
    data object Cancel : DrivingEvent
}

data class TransitionResult(
    val previous: DrivingState,
    val current: DrivingState,
) {
    val changed: Boolean get() = previous != current
}

/**
 * Máquina de estados única del asistente. Serializa todas las transiciones con [Mutex].
 * Los eventos inválidos para el estado actual se ignoran (changed = false) sin lanzar excepciones.
 */
class DrivingStateMachine(initialState: DrivingState = DrivingState.Idle) {

    private val mutex = Mutex()
    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<DrivingState> = _state.asStateFlow()

    private var armedWanted: Boolean = initialState == DrivingState.Armed
    private var thermalPaused: Boolean = initialState is DrivingState.PausedThermal
    private var thermalStatus: Int = (initialState as? DrivingState.PausedThermal)?.thermalStatus ?: 0
    private var callActive: Boolean = false

    suspend fun dispatch(event: DrivingEvent): TransitionResult = mutex.withLock {
        val previous = _state.value
        val next = reduce(previous, event)
        _state.value = next
        TransitionResult(previous, next)
    }

    fun current(): DrivingState = _state.value

    fun isArmedWanted(): Boolean = armedWanted

    private fun reduce(previous: DrivingState, event: DrivingEvent): DrivingState {
        when (event) {
            DrivingEvent.Arm -> {
                armedWanted = true
                return when (previous) {
                    DrivingState.Idle, is DrivingState.Error -> when {
                        callActive -> DrivingState.PausedCall
                        thermalPaused -> DrivingState.PausedThermal(thermalStatus)
                        else -> DrivingState.Armed
                    }
                    else -> previous
                }
            }
            DrivingEvent.Disarm -> {
                armedWanted = false
                return DrivingState.Idle
            }
            DrivingEvent.CallStarted -> {
                callActive = true
                return if (previous is DrivingState.Idle || previous is DrivingState.Error) previous else DrivingState.PausedCall
            }
            DrivingEvent.CallEnded -> {
                callActive = false
                if (previous !is DrivingState.PausedCall) return previous
                return when {
                    thermalPaused -> DrivingState.PausedThermal(thermalStatus)
                    armedWanted -> DrivingState.Armed
                    else -> DrivingState.Idle
                }
            }
            is DrivingEvent.ThermalChanged -> {
                thermalPaused = event.pause
                thermalStatus = event.thermalStatus
                return when {
                    event.pause -> when (previous) {
                        is DrivingState.Idle, is DrivingState.Error -> previous
                        is DrivingState.PausedCall -> previous
                        else -> DrivingState.PausedThermal(event.thermalStatus)
                    }
                    previous is DrivingState.PausedThermal -> when {
                        callActive -> DrivingState.PausedCall
                        armedWanted -> DrivingState.Armed
                        else -> DrivingState.Idle
                    }
                    else -> previous
                }
            }
            else -> Unit
        }

        return when (event) {
            DrivingEvent.Trigger -> if (previous == DrivingState.Armed) DrivingState.Beep else previous
            DrivingEvent.BeepFinished -> if (previous == DrivingState.Beep) DrivingState.Listening else previous
            DrivingEvent.CaptureFinished -> if (previous == DrivingState.Listening) DrivingState.Transcribing else previous
            DrivingEvent.RequestConfirmation -> if (previous == DrivingState.Transcribing) DrivingState.Confirming else previous
            DrivingEvent.Confirm -> if (previous == DrivingState.Confirming) DrivingState.Acting else previous
            DrivingEvent.Deny -> if (previous == DrivingState.Confirming) DrivingState.Cooldown(armedWanted) else previous
            DrivingEvent.TranscriptReady -> if (previous == DrivingState.Transcribing) DrivingState.Acting else previous
            DrivingEvent.ActionFinished -> if (previous == DrivingState.Acting) {
                DrivingState.Cooldown(returnToArmed = armedWanted && !thermalPaused)
            } else {
                previous
            }
            DrivingEvent.CooldownFinished -> if (previous is DrivingState.Cooldown) {
                when {
                    callActive -> DrivingState.PausedCall
                    thermalPaused -> DrivingState.PausedThermal(thermalStatus)
                    previous.returnToArmed && armedWanted -> DrivingState.Armed
                    else -> DrivingState.Idle
                }
            } else {
                previous
            }
            DrivingEvent.Cancel -> when (previous) {
                DrivingState.Beep, DrivingState.Listening, DrivingState.Transcribing, DrivingState.Confirming, DrivingState.Acting ->
                    DrivingState.Cooldown(returnToArmed = armedWanted && !thermalPaused)
                is DrivingState.Cooldown -> previous
                else -> previous
            }
            is DrivingEvent.Failure -> when (previous) {
                is DrivingState.Idle, is DrivingState.PausedCall, is DrivingState.PausedThermal -> previous
                else -> DrivingState.Error(event.message)
            }
            DrivingEvent.Recover -> if (previous is DrivingState.Error) {
                when {
                    callActive -> DrivingState.PausedCall
                    thermalPaused -> DrivingState.PausedThermal(thermalStatus)
                    armedWanted -> DrivingState.Armed
                    else -> DrivingState.Idle
                }
            } else {
                previous
            }
            else -> previous
        }
    }
}
