package com.copiloto.core.platform

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.copiloto.core.common.AppLogger
import com.copiloto.core.database.CarProfileEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface CarConnectionState {
    data object NoPermission : CarConnectionState
    data object BluetoothOff : CarConnectionState
    data object Disconnected : CarConnectionState
    data class Connected(val profile: CarProfileEntity) : CarConnectionState
}

/** Normaliza direcciones MAC (`aa:bb:...` -> `AA:BB:...`). */
fun normalizeMac(mac: String): String = mac.trim().uppercase()

/**
 * Observa conexiones Bluetooth ACL y las cruza con la lista blanca de coches.
 * Tolera permisos revocados en caliente devolviendo [CarConnectionState.NoPermission].
 */
class BluetoothMonitor(
    context: Context,
    private val logger: AppLogger,
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _state = MutableStateFlow<CarConnectionState>(CarConnectionState.Disconnected)
    val state: StateFlow<CarConnectionState> = _state.asStateFlow()

    @Volatile
    private var profiles: List<CarProfileEntity> = emptyList()
    private var receiver: BroadcastReceiver? = null
    private var started = false

    fun start(initialProfiles: List<CarProfileEntity>) {
        profiles = initialProfiles
        if (!started) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.action) {
                        BluetoothDevice.ACTION_ACL_CONNECTED -> handleAcl(intent, connected = true)
                        BluetoothDevice.ACTION_ACL_DISCONNECTED -> handleAcl(intent, connected = false)
                        BluetoothAdapter.ACTION_STATE_CHANGED -> refresh()
                    }
                }
            }
            receiver = r
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(r, filter)
            }
            started = true
        }
        refresh()
    }

    fun updateProfiles(newProfiles: List<CarProfileEntity>) {
        profiles = newProfiles
        if (started) refresh()
    }

    @SuppressLint("MissingPermission")
    private fun handleAcl(intent: Intent, connected: Boolean) {
        if (!PermissionUtils.hasBluetoothConnect(appContext)) {
            _state.value = CarConnectionState.NoPermission
            return
        }
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        val mac = device?.address?.let(::normalizeMac) ?: return
        val profile = profiles.firstOrNull { it.enabled && normalizeMac(it.macAddress) == mac } ?: return
        if (connected) {
            setConnected(profile)
        } else if (_state.value is CarConnectionState.Connected && (_state.value as CarConnectionState.Connected).profile.id == profile.id) {
            _state.value = CarConnectionState.Disconnected
            logger.info("BT", "CAR_DISCONNECTED", "Coche desconectado", pii = mapOf("contact" to profile.name))
        }
    }

    private fun setConnected(profile: CarProfileEntity) {
        val current = _state.value
        if (current is CarConnectionState.Connected && current.profile.id == profile.id) return
        _state.value = CarConnectionState.Connected(profile)
        logger.info(
            "BT",
            "CAR_CONNECTED",
            "Coche autorizado conectado",
            pii = mapOf("contact" to profile.name),
            metrics = mapOf("sensitivity" to profile.triggerSensitivity),
        )
    }

    @SuppressLint("MissingPermission")
    fun refresh() {
        if (!PermissionUtils.hasBluetoothConnect(appContext)) {
            _state.value = CarConnectionState.NoPermission
            return
        }
        val bt = adapter
        if (bt == null) {
            _state.value = CarConnectionState.Disconnected
            return
        }
        try {
            if (!bt.isEnabled) {
                _state.value = CarConnectionState.BluetoothOff
                return
            }
            val enabled = profiles.filter { it.enabled }
            // Coches conectados por audio clásico (HFP/A2DP) o BLE (GATT).
            val bm = bluetoothManager
            val connectedDevices = ArrayList<BluetoothDevice>()
            if (bm != null) {
                for (profile in intArrayOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP, BluetoothProfile.GATT)) {
                    try {
                        connectedDevices.addAll(bm.getConnectedDevices(profile))
                    } catch (_: IllegalArgumentException) {
                        // Perfil no soportado por este adaptador.
                    }
                }
            }
            val connectedMacs = connectedDevices.mapNotNull { device ->
                try {
                    device.address?.let(::normalizeMac)
                } catch (_: SecurityException) {
                    null
                }
            }.toSet()
            val match = enabled.firstOrNull { normalizeMac(it.macAddress) in connectedMacs }
            when {
                match != null -> setConnected(match)
                _state.value is CarConnectionState.Connected -> _state.value = CarConnectionState.Disconnected
                else -> _state.value = CarConnectionState.Disconnected
            }
        } catch (e: SecurityException) {
            _state.value = CarConnectionState.NoPermission
            logger.warn("BT", "BT_PERMISSION", "Permiso Bluetooth revocado: ${e.message}")
        }
    }

    override fun close() {
        receiver?.let {
            runCatching { appContext.unregisterReceiver(it) }
                .onFailure { err -> logger.warn("BT", "BT_UNREGISTER", "No se pudo desregistrar receptor: ${err.message}") }
        }
        receiver = null
        started = false
    }
}

/** Señales de presencia del CompanionDeviceService para el orquestador. */
object CompanionPresenceBus {
    private val _macs = MutableStateFlow<Set<String>>(emptySet())
    val presentMacs: StateFlow<Set<String>> = _macs.asStateFlow()

    fun appeared(macAddress: String?) {
        val mac = macAddress?.let(::normalizeMac) ?: return
        _macs.value = _macs.value + mac
    }

    fun disappeared(macAddress: String?) {
        val mac = macAddress?.let(::normalizeMac) ?: return
        _macs.value = _macs.value - mac
    }

    fun clear() {
        _macs.value = emptySet()
    }
}
