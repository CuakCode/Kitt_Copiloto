package com.copiloto.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.copiloto.core.platform.BondedBluetoothDevice
import com.copiloto.core.platform.BondedDeviceProvider
import com.copiloto.core.platform.BondedDevicesResult
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BluetoothPickerState(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val devices: List<BondedBluetoothDevice> = emptyList(),
    val message: String? = null,
    val permissionRequired: Boolean = false,
    val selectedMac: String? = null,
    val selectedName: String? = null,
)

/** Estado del selector de dispositivos Bluetooth ya emparejados en Ajustes. */
class BluetoothDevicePickerViewModel(
    private val provider: BondedDeviceProvider,
) : ViewModel() {

    private val _state = MutableStateFlow(BluetoothPickerState())
    val state: StateFlow<BluetoothPickerState> = _state.asStateFlow()

    fun loadBondedDevices() {
        if (_state.value.loading) return
        _state.update {
            it.copy(
                visible = true,
                loading = true,
                devices = emptyList(),
                message = null,
                permissionRequired = false,
            )
        }
        viewModelScope.launch {
            val result = try {
                provider.listBondedDevices()
            } catch (_: SecurityException) {
                BondedDevicesResult.PermissionRequired
            } catch (e: RuntimeException) {
                BondedDevicesResult.Error(e.message ?: "No se pudo leer la lista de dispositivos")
            }
            when (result) {
                is BondedDevicesResult.Success -> {
                    val sorted = result.devices.sortedWith(
                        compareBy({ it.displayName.lowercase(Locale.ROOT) }, { it.address }),
                    )
                    if (sorted.isEmpty()) {
                        _state.update {
                            it.copy(
                                visible = false,
                                loading = false,
                                devices = emptyList(),
                                message = "No hay dispositivos Bluetooth vinculados en este móvil. Vincúlalos en Ajustes del sistema o escribe la MAC manualmente.",
                                permissionRequired = false,
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                visible = true,
                                loading = false,
                                devices = sorted,
                                message = null,
                                permissionRequired = false,
                            )
                        }
                    }
                }
                BondedDevicesResult.PermissionRequired -> _state.update {
                    it.copy(
                        visible = false,
                        loading = false,
                        devices = emptyList(),
                        message = "Sin permiso BLUETOOTH_CONNECT. Concede el permiso o escribe la MAC manualmente.",
                        permissionRequired = true,
                    )
                }
                BondedDevicesResult.BluetoothOff -> _state.update {
                    it.copy(
                        visible = false,
                        loading = false,
                        devices = emptyList(),
                        message = "Bluetooth desactivado. Actívalo en Ajustes del sistema o escribe la MAC manualmente.",
                        permissionRequired = false,
                    )
                }
                BondedDevicesResult.Unavailable -> _state.update {
                    it.copy(
                        visible = false,
                        loading = false,
                        devices = emptyList(),
                        message = "Este dispositivo no tiene Bluetooth disponible. Escribe la MAC manualmente.",
                        permissionRequired = false,
                    )
                }
                is BondedDevicesResult.Error -> _state.update {
                    it.copy(
                        visible = false,
                        loading = false,
                        devices = emptyList(),
                        message = "No se pudieron leer los dispositivos vinculados: ${result.message}. Escribe la MAC manualmente.",
                        permissionRequired = false,
                    )
                }
            }
        }
    }

    fun onPermissionDenied() {
        _state.update {
            it.copy(
                visible = false,
                loading = false,
                devices = emptyList(),
                permissionRequired = true,
                message = "Permiso BLUETOOTH_CONNECT denegado. Puedes escribir la MAC manualmente.",
            )
        }
    }

    fun onDeviceSelected(device: BondedBluetoothDevice) {
        _state.update {
            it.copy(
                visible = false,
                loading = false,
                devices = emptyList(),
                message = null,
                permissionRequired = false,
                selectedMac = device.address,
                selectedName = device.displayName,
            )
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selectedMac = null, selectedName = null, message = null) }
    }
}
