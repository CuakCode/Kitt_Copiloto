package com.copiloto.core.platform

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BondedBluetoothDevice(
    val displayName: String,
    val address: String,
    val kindLabel: String = "Bluetooth",
    val isAudio: Boolean = false,
)

sealed interface BondedDevicesResult {
    data class Success(val devices: List<BondedBluetoothDevice>) : BondedDevicesResult
    data object PermissionRequired : BondedDevicesResult
    data object BluetoothOff : BondedDevicesResult
    data object Unavailable : BondedDevicesResult
    data class Error(val message: String) : BondedDevicesResult
}

/** Fuente desacoplada de dispositivos Bluetooth ya emparejados (testeable con fakes). */
interface BondedDeviceProvider {
    suspend fun listBondedDevices(): BondedDevicesResult
}

/**
 * Lee solo `BluetoothAdapter.bondedDevices`. No escanea, no pide ubicación y no registra
 * nombres ni MAC en logs.
 */
class AndroidBondedDeviceProvider(
    context: Context,
) : BondedDeviceProvider {
    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission")
    override suspend fun listBondedDevices(): BondedDevicesResult = withContext(Dispatchers.IO) {
        if (!PermissionUtils.hasBluetoothConnect(appContext)) {
            return@withContext BondedDevicesResult.PermissionRequired
        }
        try {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter ?: return@withContext BondedDevicesResult.Unavailable
            if (!adapter.isEnabled) return@withContext BondedDevicesResult.BluetoothOff
            val byAddress = LinkedHashMap<String, BondedBluetoothDevice>()
            for (device in adapter.bondedDevices.orEmpty()) {
                val address = normalizeMac(device.address ?: continue)
                if (address.isEmpty()) continue
                val name = device.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Dispositivo sin nombre"
                val bluetoothClass = runCatching { device.bluetoothClass }.getOrNull()
                val (kindLabel, isAudio) = describe(bluetoothClass)
                byAddress[address] = BondedBluetoothDevice(
                    displayName = name,
                    address = address,
                    kindLabel = kindLabel,
                    isAudio = isAudio,
                )
            }
            val sorted = byAddress.values.sortedWith(
                compareBy({ it.displayName.lowercase(Locale.ROOT) }, { it.address }),
            )
            BondedDevicesResult.Success(sorted)
        } catch (_: SecurityException) {
            BondedDevicesResult.PermissionRequired
        } catch (e: RuntimeException) {
            BondedDevicesResult.Error(e.message ?: "No se pudo leer la lista de dispositivos")
        }
    }

    private fun describe(bluetoothClass: BluetoothClass?): Pair<String, Boolean> {
        val deviceClass = bluetoothClass?.deviceClass ?: return "Bluetooth" to false
        return when (deviceClass) {
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            -> "Manos libres / audio" to true
            BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> "Audio de coche" to true
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
            -> "Audio" to true
            else -> {
                val major = bluetoothClass.majorDeviceClass
                if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) "Audio" to true else "Bluetooth" to false
            }
        }
    }
}
