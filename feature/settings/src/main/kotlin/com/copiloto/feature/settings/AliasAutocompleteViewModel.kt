package com.copiloto.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.copiloto.core.domain.ContactSuggestion
import com.copiloto.core.domain.ContactSuggestionFilter
import com.copiloto.core.platform.ContactsLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AliasFormState(
    val aliasName: String = "",
    val targetName: String = "",
    val suggestions: List<ContactSuggestion> = emptyList(),
    val showSuggestions: Boolean = false,
    val contactsPermissionGranted: Boolean = false,
    val permissionRequired: Boolean = false,
    val loading: Boolean = false,
    val selectedLookupKey: String? = null,
    val selectedPhone: String? = null,
    val selectedLabel: String? = null,
)

/**
 * Estado del formulario «Alias personales» y autocompletado local de contactos.
 * El permiso READ_CONTACTS se solicita bajo demanda desde la UI; si falta o se revoca,
 * la escritura manual del nombre sigue funcionando igual y no se registra PII.
 */
class AliasAutocompleteViewModel(
    private val contactsLookup: ContactsLookup,
    private val hasContactsPermission: () -> Boolean,
) : ViewModel() {

    private val _state = MutableStateFlow(
        AliasFormState(contactsPermissionGranted = hasContactsPermission()),
    )
    val state: StateFlow<AliasFormState> = _state.asStateFlow()
    private var searchJob: Job? = null

    fun refreshContactsPermission() {
        onContactsPermissionUpdated(hasContactsPermission())
    }

    fun onContactsPermissionUpdated(granted: Boolean) {
        val shouldRetry = granted && !_state.value.contactsPermissionGranted && _state.value.targetName.isNotBlank()
        _state.update { current ->
            current.copy(
                contactsPermissionGranted = granted,
                permissionRequired = !granted && current.targetName.isNotBlank(),
                showSuggestions = if (granted) current.showSuggestions else false,
                suggestions = if (granted) current.suggestions else emptyList(),
                loading = if (granted) current.loading else false,
            )
        }
        if (granted && shouldRetry) scheduleSearch(_state.value.targetName)
    }

    fun onAliasNameChanged(value: String) {
        _state.update { it.copy(aliasName = value) }
    }

    fun onTargetChanged(value: String) {
        // Editar manualmente invalida la asociación exacta a un contacto seleccionado.
        _state.update {
            it.copy(
                targetName = value,
                selectedLookupKey = null,
                selectedPhone = null,
                selectedLabel = null,
            )
        }
        searchJob?.cancel()
        if (value.isBlank()) {
            _state.update {
                it.copy(
                    suggestions = emptyList(),
                    showSuggestions = false,
                    permissionRequired = false,
                    loading = false,
                )
            }
            return
        }
        if (!_state.value.contactsPermissionGranted && !hasContactsPermission()) {
            _state.update {
                it.copy(
                    contactsPermissionGranted = false,
                    suggestions = emptyList(),
                    showSuggestions = false,
                    permissionRequired = true,
                    loading = false,
                )
            }
            return
        }
        _state.update { it.copy(contactsPermissionGranted = true, permissionRequired = false) }
        scheduleSearch(value)
    }

    fun onSuggestionSelected(suggestion: ContactSuggestion) {
        searchJob?.cancel()
        _state.update {
            it.copy(
                targetName = suggestion.displayName,
                suggestions = emptyList(),
                showSuggestions = false,
                permissionRequired = false,
                loading = false,
                selectedLookupKey = suggestion.lookupKey,
                selectedPhone = suggestion.phone,
                selectedLabel = suggestion.phoneLabel,
            )
        }
    }

    fun clearForm() {
        searchJob?.cancel()
        _state.update {
            it.copy(
                aliasName = "",
                targetName = "",
                suggestions = emptyList(),
                showSuggestions = false,
                permissionRequired = false,
                loading = false,
                selectedLookupKey = null,
                selectedPhone = null,
                selectedLabel = null,
            )
        }
    }

    private fun scheduleSearch(query: String) {
        searchJob?.cancel()
        _state.update { it.copy(showSuggestions = true, loading = true) }
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            val result = try {
                contactsLookup.search(query.trim(), ContactSuggestionFilter.DEFAULT_LIMIT)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                _state.update { current ->
                    if (current.targetName != query) {
                        current
                    } else {
                        current.copy(
                            contactsPermissionGranted = false,
                            suggestions = emptyList(),
                            showSuggestions = false,
                            permissionRequired = true,
                            loading = false,
                        )
                    }
                }
                return@launch
            } catch (_: RuntimeException) {
                emptyList()
            }
            _state.update { current ->
                if (current.targetName != query) {
                    current
                } else {
                    current.copy(
                        suggestions = result,
                        showSuggestions = result.isNotEmpty(),
                        permissionRequired = false,
                        loading = false,
                    )
                }
            }
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 200L
    }
}
