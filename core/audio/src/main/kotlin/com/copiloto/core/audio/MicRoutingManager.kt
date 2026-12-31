package com.copiloto.core.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.copiloto.core.common.AppLogger

/**
 * Selección de micrófono preferido por perfil de coche y enrutado Bluetooth SCO.
 * En API 31+ usa `setCommunicationDevice`; en API 29-30 usa `startBluetoothSco`.
 */
class MicRoutingManager(
    context: Context,
    private val logger: AppLogger,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun inputDevices(): List<AudioDeviceInfo> = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()

    fun findInputById(preferredMicId: String?): AudioDeviceInfo? {
        if (preferredMicId.isNullOrBlank()) return null
        val devices = inputDevices()
        return devices.firstOrNull { it.id.toString() == preferredMicId }
            ?: devices.firstOrNull { it.productName?.toString()?.equals(preferredMicId, ignoreCase = true) == true }
            ?: devices.firstOrNull { it.address.equals(preferredMicId, ignoreCase = true) }
    }

    /**
     * Devuelve el dispositivo de entrada a fijar en AudioRecord. Prioridad:
     * micrófono explícito del perfil de coche -> entrada Bluetooth SCO si está disponible.
     */
    fun selectPreferredInput(preferredMicId: String?, preferBluetoothSco: Boolean): AudioDeviceInfo? {
        val explicit = findInputById(preferredMicId)
        if (explicit != null) return explicit
        if (!preferBluetoothSco) return null
        val devices = inputDevices()
        val sco = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        if (sco != null) return sco
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val comm = audioManager.communicationDevice
            if (comm != null && comm.isSink) return null // es salida; AudioRecord usa el micro asociado
        }
        return null
    }

    /** Activa SCO para que AudioRecord reciba el micrófono del coche. */
    fun enableBluetoothSco(enable: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (enable) {
                    val scoOut = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    val scoIn = inputDevices().firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    val device = scoIn ?: scoOut
                    if (device != null) {
                        val ok = audioManager.setCommunicationDevice(device)
                        logger.debug("AUDIO", "SCO_ROUTE", "setCommunicationDevice", metrics = mapOf("ok" to if (ok) 1.0 else 0.0))
                    }
                } else {
                    audioManager.clearCommunicationDevice()
                }
            } else {
                @Suppress("DEPRECATION")
                if (enable) audioManager.startBluetoothSco() else audioManager.stopBluetoothSco()
            }
        } catch (e: SecurityException) {
            logger.warn("AUDIO", "SCO_PERMISSION", "Sin permiso Bluetooth para enrutar SCO: ${e.message}")
        }
    }
}
