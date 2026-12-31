package com.copiloto.feature.settings

import android.graphics.drawable.Drawable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationAppsState(
    val query: String = "",
    val pickerVisible: Boolean = false,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val installed: List<InstalledApp> = emptyList(),
    val rows: List<InstalledAppRow> = emptyList(),
    val blocked: Set<String> = emptySet(),
    val error: String? = null,
    val manualInput: String = "",
    val message: String? = null,
)

/** Selector local de apps para la lista negra de notificaciones (sin logs de apps/búsqueda). */
class NotificationAppsViewModel(
    private val lookup: InstalledAppsLookup,
    private val repository: BlockedPackageRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(NotificationAppsState())
    val state: StateFlow<NotificationAppsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.blockedPackages.collect { blocked ->
                _state.update { current ->
                    val clean = blocked.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    current.copy(
                        blocked = clean,
                        rows = InstalledAppsFilter.filterRows(current.installed, current.query, clean),
                    )
                }
            }
        }
    }

    fun openPicker() {
        _state.update { it.copy(pickerVisible = true) }
        if (!_state.value.loaded && !_state.value.loading) loadApps()
    }

    fun closePicker() {
        _state.update { it.copy(pickerVisible = false) }
    }

    fun togglePicker() {
        if (_state.value.pickerVisible) closePicker() else openPicker()
    }

    fun loadApps() {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true, error = null, pickerVisible = true) }
        viewModelScope.launch {
            val result = try {
                lookup.listLaunchableApps()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppResult.Failure(AppError.Unexpected(e.message ?: "Error consultando aplicaciones", e))
            }
            when (result) {
                is AppResult.Success -> {
                    val sorted = InstalledAppsFilter.sortAndDedupe(result.value)
                    _state.update { current ->
                        current.copy(
                            loading = false,
                            loaded = true,
                            installed = sorted,
                            rows = InstalledAppsFilter.filterRows(sorted, current.query, current.blocked),
                            error = null,
                            pickerVisible = true,
                        )
                    }
                }
                is AppResult.Failure -> {
                    _state.update { current ->
                        current.copy(
                            loading = false,
                            error = "No se pudieron leer las aplicaciones instaladas. Puedes añadir el paquete manualmente.",
                            pickerVisible = true,
                        )
                    }
                }
            }
        }
    }

    fun onQueryChanged(value: String) {
        _state.update { current ->
            current.copy(
                query = value,
                rows = InstalledAppsFilter.filterRows(current.installed, value, current.blocked),
            )
        }
    }

    fun onManualInputChanged(value: String) {
        _state.update { it.copy(manualInput = value) }
    }

    fun addPackage(packageName: String) {
        val clean = packageName.trim()
        if (!PACKAGE_REGEX.matches(clean)) {
            setMessage("Paquete inválido. Usa el formato com.banco.app")
            return
        }
        val current = _state.value
        if (clean in current.blocked) {
            setMessage("Ese paquete ya está en la lista negra.")
            return
        }
        val nextBlocked = current.blocked + clean
        _state.update {
            it.copy(
                blocked = nextBlocked,
                rows = InstalledAppsFilter.filterRows(it.installed, it.query, nextBlocked),
                message = "Añadido a la lista negra de privacidad: $clean",
            )
        }
        viewModelScope.launch {
            runCatching { repository.addPackage(clean) }
                .onFailure { error -> setMessage("No se pudo guardar el paquete: ${error.message}") }
        }
    }

    fun addManual() {
        val candidate = _state.value.manualInput
        val clean = candidate.trim()
        addPackage(clean)
        if (PACKAGE_REGEX.matches(clean)) {
            _state.update { it.copy(manualInput = "") }
        }
    }

    fun removePackage(packageName: String) {
        val nextBlocked = _state.value.blocked - packageName
        _state.update {
            it.copy(
                blocked = nextBlocked,
                rows = InstalledAppsFilter.filterRows(it.installed, it.query, nextBlocked),
            )
        }
        viewModelScope.launch {
            runCatching { repository.removePackage(packageName) }
                .onFailure { error -> setMessage("No se pudo quitar el paquete: ${error.message}") }
        }
    }

    fun clearMessage() = setMessage(null)

    suspend fun loadIcon(packageName: String): Drawable? = lookup.loadIcon(packageName)

    private fun setMessage(text: String?) {
        _state.update { it.copy(message = text) }
    }

    companion object {
        private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}
