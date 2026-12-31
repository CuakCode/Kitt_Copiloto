package com.copiloto.feature.settings

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.LogLevel
import com.copiloto.core.common.map
import com.copiloto.core.config.AppPrioritiesConfig
import com.copiloto.core.config.ConfigFile
import com.copiloto.core.config.ConfigRepository
import com.copiloto.core.database.AliasRepository
import com.copiloto.core.database.CarProfileEntity
import com.copiloto.core.database.CarProfileRepository
import com.copiloto.core.designsystem.AppPalette
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.domain.SpanishPhoneticNormalizer
import com.copiloto.core.ml.ModelCatalogStatusChecker
import com.copiloto.core.ml.ModelInstallEvents
import com.copiloto.core.ml.ModelImporter
import com.copiloto.core.ml.OpenWakeWordPipeline
import com.copiloto.core.ml.PiperTreeImportFlow
import com.copiloto.core.ml.SafModelImporter
import com.copiloto.core.ml.SttModelResolver
import com.copiloto.core.ml.ThermalGovernor
import com.copiloto.core.platform.AudioMode
import com.copiloto.core.platform.CompanionDeviceHelper
import com.copiloto.core.platform.PermissionUtils
import com.copiloto.core.platform.SettingsStore
import com.copiloto.core.platform.normalizeMac
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ModelUi(
    val id: String,
    val displayName: String,
    val kind: String,
    val installed: Boolean,
    val detail: String,
)

enum class ModelFeedbackTone { INFO, OK, WARN, ERROR }

data class ModelFeedback(val text: String, val tone: ModelFeedbackTone)

data class PermissionUiState(
    val recordAudio: Boolean = false,
    val contacts: Boolean = false,
    val callPhone: Boolean = false,
    val notifications: Boolean = false,
    val bluetooth: Boolean = false,
    val notificationListener: Boolean = false,
    val overlay: Boolean = false,
    val batteryUnrestricted: Boolean = false,
)

data class SettingsUiState(
    val passengerMode: Boolean = false,
    val explicitCallConfirmation: Boolean = false,
    val saveTranscriptRam: Boolean = false,
    val logLevel: String = "INFO",
    val extraBlocked: List<String> = emptyList(),
    val contactAliases: List<Pair<String, String>> = emptyList(),
    val carProfiles: List<CarProfileEntity> = emptyList(),
    val associatedCdm: List<String> = emptyList(),
    val models: List<ModelUi> = emptyList(),
    val pipelineReady: Boolean = false,
    val pipelineStatus: String = "",
    val pipelineMissing: List<String> = emptyList(),
    val preferredSttMode: String = SttModelResolver.MODE_AUTO,
    val audioMode: String = AudioMode.STANDARD.id,
    val transcribeChime: Boolean = true,
    val palette: String = AppPalette.DEFAULT.id,
    val sttSummary: String = "Comprobando modelo STT…",
    val sttFallback: Boolean = false,
    val lastSttSummary: String? = null,
    val importingModelId: String? = null,
    val modelFeedback: Map<String, ModelFeedback> = emptyMap(),
    val youtubeOrder: List<Pair<String, String>> = emptyList(),
    val searchEngines: List<String> = emptyList(),
    val defaultSearchEngine: String = "brave",
    val searxngTemplate: String = "",
    val permissions: PermissionUiState = PermissionUiState(),
    val busy: Boolean = false,
    val message: String? = null,
)

class SettingsViewModel(
    context: Context,
    private val configRepo: ConfigRepository,
    private val settingsStore: SettingsStore,
    private val carProfileRepo: CarProfileRepository,
    private val aliasRepo: AliasRepository,
    private val importer: ModelImporter,
    private val statusChecker: ModelCatalogStatusChecker,
    private val companionHelper: CompanionDeviceHelper,
    private val thermalGovernor: ThermalGovernor,
    private val statusHolder: DrivingStatusHolder,
    private val logger: AppLogger,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()
    private val treeImportFlow = PiperTreeImportFlow(logger)

    init {
        viewModelScope.launch { settingsStore.passengerMode.collect { value -> _state.update { it.copy(passengerMode = value) } } }
        viewModelScope.launch { settingsStore.explicitCallConfirmation.collect { value -> _state.update { it.copy(explicitCallConfirmation = value) } } }
        viewModelScope.launch { settingsStore.saveTranscriptRam.collect { value -> _state.update { it.copy(saveTranscriptRam = value) } } }
        viewModelScope.launch { settingsStore.logLevel.collect { value -> _state.update { it.copy(logLevel = value) } } }
        viewModelScope.launch {
            settingsStore.preferredSttMode.collect { value ->
                _state.update { it.copy(preferredSttMode = SttModelResolver.normalizeMode(value)) }
                refreshSttStatus()
            }
        }
        viewModelScope.launch {
            settingsStore.audioMode.collect { value -> _state.update { it.copy(audioMode = AudioMode.fromId(value).id) } }
        }
        viewModelScope.launch {
            settingsStore.transcribeChime.collect { value -> _state.update { it.copy(transcribeChime = value) } }
        }
        viewModelScope.launch {
            settingsStore.palette.collect { value -> _state.update { it.copy(palette = AppPalette.fromId(value).id) } }
        }
        viewModelScope.launch {
            thermalGovernor.action.collect { refreshSttStatus() }
        }
        viewModelScope.launch {
            statusHolder.status.collect { status ->
                val used = status.sttModelId
                _state.update { current ->
                    current.copy(
                        lastSttSummary = if (used == null) null else {
                            "Último STT usado: $used" + if (status.sttFallback) " (fallback de ${status.sttRequestedModelId ?: "modelo preferido"})" else ""
                        },
                    )
                }
            }
        }
        viewModelScope.launch { settingsStore.extraBlockedPackages.collect { value -> _state.update { it.copy(extraBlocked = value.sorted()) } } }
        viewModelScope.launch {
            aliasRepo.observeByKind(AliasRepository.KIND_CONTACT).collect { list ->
                _state.update { it.copy(contactAliases = list.map { alias -> alias.aliasNorm to alias.targetDisplay }) }
            }
        }
        viewModelScope.launch {
            carProfileRepo.observeAll().collect { list -> _state.update { it.copy(carProfiles = list) } }
        }
        viewModelScope.launch {
            configRepo.revision.collect { refreshConfigDerived() }
        }
        refreshConfigDerived()
        refreshModels()
        refreshCdm()
        refreshSystemStatus()
    }

    private fun refreshConfigDerived() {
        val priorities = configRepo.appPriorities.value
        _state.update { current ->
            current.copy(
                youtubeOrder = priorities.youtubeTargets.map { it.packageName to it.displayName },
                searchEngines = priorities.searchEngines.keys.toList(),
                defaultSearchEngine = priorities.defaultSearchEngine,
                searxngTemplate = priorities.searchEngines["searxng"] ?: "",
            )
        }
        refreshModels()
    }

    fun refreshModels() {
        val catalog = configRepo.modelsCatalog.value
        val list = catalog.models.map { (id, spec) ->
            val status = statusChecker.status(id, spec)
            val detail = if (status.installed) {
                val mb = status.installedBytes / (1024.0 * 1024.0)
                "instalado · ${"%.1f".format(mb)} MB"
            } else {
                "faltan: ${status.missingFiles.joinToString(", ").ifEmpty { spec.fileName ?: spec.directoryName ?: "archivos" }}"
            }
            ModelUi(id = id, displayName = spec.displayName, kind = spec.kind.name, installed = status.installed, detail = detail)
        }
        val pipeline = OpenWakeWordPipeline.status(statusChecker, catalog)
        _state.update {
            it.copy(
                models = list,
                pipelineReady = pipeline.ready,
                pipelineStatus = pipeline.detail,
                pipelineMissing = pipeline.missingSlots,
            )
        }
        refreshSttStatus()
        ModelInstallEvents.notifyChanged()
    }

    private fun refreshSttStatus() {
        val mode = SttModelResolver.normalizeMode(_state.value.preferredSttMode)
        val thermalTier = thermalGovernor.action.value.sttModelTier
        val resolved = SttModelResolver.resolve(configRepo.modelsCatalog.value, statusChecker, mode, thermalTier)
        _state.update { current ->
            when (resolved) {
                is AppResult.Success -> {
                    val r = resolved.value
                    val summary = if (r.fallback) {
                        "STT efectivo: ${r.modelId} · FALLBACK de ${r.requestedModelId} (térmico $thermalTier) · ${sttModeLabel(mode)}"
                    } else {
                        "STT efectivo: ${r.modelId} · ${sttModeLabel(mode)} · térmico $thermalTier"
                    }
                    current.copy(sttSummary = summary, sttFallback = r.fallback)
                }
                is AppResult.Failure -> current.copy(
                    sttSummary = "Sin modelo STT instalado: importa whisper_fast o whisper_accurate en Ajustes > Modelos",
                    sttFallback = false,
                )
            }
        }
    }

    private fun sttModeLabel(mode: String): String = when (SttModelResolver.normalizeMode(mode)) {
        SttModelResolver.MODE_FAST -> "Rápido (whisper_fast)"
        SttModelResolver.MODE_ACCURATE -> "Preciso (whisper_accurate)"
        else -> "Automático"
    }

    fun setAudioMode(mode: String) {
        val normalized = AudioMode.fromId(mode).id
        viewModelScope.launch {
            settingsStore.setAudioMode(normalized)
            _state.update { it.copy(audioMode = normalized) }
        }
    }

    fun setTranscribeChime(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setTranscribeChime(enabled)
            _state.update { it.copy(transcribeChime = enabled) }
        }
    }

    fun setPalette(paletteId: String) {
        val normalized = AppPalette.fromId(paletteId).id
        viewModelScope.launch {
            settingsStore.setPalette(normalized)
            _state.update { it.copy(palette = normalized) }
        }
    }

    fun setPreferredSttMode(mode: String) {
        val normalized = SttModelResolver.normalizeMode(mode)
        viewModelScope.launch {
            settingsStore.setPreferredSttMode(normalized)
            _state.update { it.copy(preferredSttMode = normalized) }
            refreshSttStatus()
        }
    }

    fun refreshCdm() {
        _state.update { it.copy(associatedCdm = companionHelper.associatedAddresses()) }
    }

    fun refreshSystemStatus() {
        val power = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val battery = power?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false
        _state.update {
            it.copy(
                permissions = PermissionUiState(
                    recordAudio = PermissionUtils.hasRecordAudio(appContext),
                    contacts = PermissionUtils.hasReadContacts(appContext),
                    callPhone = PermissionUtils.hasCallPhone(appContext),
                    notifications = PermissionUtils.hasNotifications(appContext),
                    bluetooth = PermissionUtils.hasBluetoothConnect(appContext),
                    notificationListener = PermissionUtils.isNotificationListenerEnabled(appContext),
                    overlay = PermissionUtils.hasOverlayPermission(appContext),
                    batteryUnrestricted = battery,
                ),
            )
        }
    }

    private fun setMessage(text: String?) {
        _state.update { it.copy(message = text) }
    }

    fun clearMessage() = setMessage(null)

    fun setPassengerMode(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setPassengerMode(enabled) }
    }

    fun setExplicitCallConfirmation(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setExplicitCallConfirmation(enabled) }
    }

    fun setSaveTranscriptRam(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setSaveTranscriptRam(enabled) }
    }

    fun setLogLevel(level: String) {
        viewModelScope.launch {
            settingsStore.setLogLevel(level)
            logger.setLevel(LogLevel.entries.firstOrNull { it.name == level } ?: LogLevel.INFO)
        }
    }

    fun addBlockedPackage(packageName: String) {
        val clean = packageName.trim()
        if (!PACKAGE_REGEX.matches(clean)) {
            setMessage("Paquete inválido. Usa el formato com.banco.app")
            return
        }
        viewModelScope.launch {
            settingsStore.addBlockedPackage(clean)
            setMessage("Añadido a la lista negra de privacidad: $clean")
        }
    }

    fun removeBlockedPackage(packageName: String) {
        viewModelScope.launch {
            settingsStore.removeBlockedPackage(packageName)
            setMessage("Quitado de la lista negra: $packageName")
        }
    }

    fun addAlias(
        alias: String,
        target: String,
        contactLookupKey: String? = null,
        contactPhone: String? = null,
        contactLabel: String? = null,
    ) {
        val aliasNorm = SpanishPhoneticNormalizer.normalizeText(alias)
        val targetNorm = SpanishPhoneticNormalizer.normalizeText(target)
        if (aliasNorm.isBlank() || targetNorm.isBlank()) {
            setMessage("Escribe un alias y el nombre del contacto")
            return
        }
        viewModelScope.launch {
            runCatching {
                aliasRepo.upsertContact(
                    aliasNorm = aliasNorm,
                    targetNorm = targetNorm,
                    targetDisplay = target.trim(),
                    contactLookupKey = contactLookupKey,
                    contactPhone = contactPhone,
                    contactLabel = contactLabel,
                )
            }.fold(
                onSuccess = { setMessage("Alias guardado: ${alias.trim()} → ${target.trim()}") },
                onFailure = { setMessage("No se pudo guardar el alias: ${it.message}") },
            )
        }
    }

    fun deleteAlias(aliasNorm: String) {
        viewModelScope.launch {
            runCatching { aliasRepo.delete(aliasNorm) }
                .onFailure { setMessage("No se pudo borrar el alias: ${it.message}") }
        }
    }

    fun addCar(name: String, mac: String, preferredMic: String) {
        val cleanName = name.trim()
        val cleanMac = normalizeMac(mac)
        if (cleanName.isEmpty()) {
            setMessage("Escribe un nombre para el coche")
            return
        }
        if (!MAC_REGEX.matches(cleanMac)) {
            setMessage("MAC inválida. Formato AA:BB:CC:DD:EE:FF")
            return
        }
        viewModelScope.launch {
            runCatching {
                carProfileRepo.upsert(
                    CarProfileEntity(
                        name = cleanName,
                        macAddress = cleanMac,
                        enabled = true,
                        triggerSensitivity = 1.0,
                        preferredMicId = preferredMic.trim().ifEmpty { null },
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }.fold(
                onSuccess = { setMessage("Coche añadido a la lista blanca: $cleanName") },
                onFailure = { setMessage("No se pudo añadir el coche: ${it.message}") },
            )
        }
    }

    fun toggleCar(car: CarProfileEntity) {
        viewModelScope.launch {
            runCatching { carProfileRepo.upsert(car.copy(enabled = !car.enabled)) }
                .onFailure { setMessage("No se pudo actualizar el coche: ${it.message}") }
        }
    }

    fun changeSensitivity(car: CarProfileEntity, delta: Double) {
        val newValue = (car.triggerSensitivity + delta).coerceIn(0.70, 1.30)
        viewModelScope.launch {
            runCatching { carProfileRepo.upsert(car.copy(triggerSensitivity = (Math.round(newValue * 100.0) / 100.0))) }
                .onFailure { setMessage("No se pudo ajustar la sensibilidad: ${it.message}") }
        }
    }

    fun deleteCar(id: Long) {
        viewModelScope.launch {
            runCatching { carProfileRepo.delete(id) }
                .onFailure { setMessage("No se pudo borrar el coche: ${it.message}") }
        }
    }

    fun associateCdm(activity: Activity?, mac: String) {
        if (activity == null) {
            setMessage("No hay actividad para abrir la vinculación")
            return
        }
        val clean = normalizeMac(mac)
        val result = companionHelper.associate(activity, clean) { outcome ->
            viewModelScope.launch(Dispatchers.Main) {
                refreshCdm()
                setMessage(
                    when (outcome) {
                        is AppResult.Success -> "Vinculación CDM iniciada/creada para $clean"
                        is AppResult.Failure -> "CDM: ${outcome.error.message}"
                    },
                )
            }
        }
        if (result is AppResult.Failure) setMessage("CDM: ${result.error.message}")
    }

    fun disassociateCdm(mac: String) {
        when (val result = companionHelper.disassociate(mac)) {
            is AppResult.Success -> {
                refreshCdm()
                setMessage("Asociación CDM eliminada para $mac")
            }
            is AppResult.Failure -> setMessage("CDM: ${result.error.message}")
        }
    }

    fun importSingleModel(modelId: String, uri: Uri, sha: String) {
        if (_state.value.importingModelId != null) return
        viewModelScope.launch {
            val spec = configRepo.modelsCatalog.value.models[modelId]
            if (spec == null) {
                val msg = "Modelo $modelId no definido en el catálogo"
                logger.warn("MODEL", "IMPORT_REJECTED", "Importación rechazada para $modelId: $msg", labels = mapOf("modelId" to modelId))
                _state.update {
                    it.copy(
                        modelFeedback = it.modelFeedback + (modelId to ModelFeedback(msg, ModelFeedbackTone.ERROR)),
                        message = msg,
                    )
                }
                return@launch
            }
            _state.update {
                it.copy(
                    busy = true,
                    importingModelId = modelId,
                    message = "Importando $modelId…",
                    modelFeedback = it.modelFeedback + (modelId to ModelFeedback("Importando…", ModelFeedbackTone.INFO)),
                )
            }
            val result = withContext(Dispatchers.IO) {
                val file = when (val f = SafModelImporter.singleFile(appContext, uri)) {
                    is AppResult.Failure -> {
                        logger.warn(
                            "MODEL",
                            "IMPORT_REJECTED",
                            "Importación rechazada para $modelId: ${f.error.message}",
                            labels = mapOf("modelId" to modelId),
                        )
                        return@withContext f
                    }
                    is AppResult.Success -> f.value
                }
                importer.import(modelId, spec, listOf(file), sha.trim().takeIf { it.isNotBlank() })
            }
            refreshModels()
            _state.update { current ->
                val feedback = when (result) {
                    is AppResult.Success -> ModelFeedback("Modelo importado y validado: $modelId", ModelFeedbackTone.OK)
                    is AppResult.Failure -> ModelFeedback("Importación rechazada: ${result.error.message}", ModelFeedbackTone.ERROR)
                }
                current.copy(
                    busy = false,
                    importingModelId = null,
                    message = feedback.text,
                    modelFeedback = current.modelFeedback + (modelId to feedback),
                )
            }
        }
    }

    /** Invocado al pulsar CARPETA, antes de abrir el selector de árbol SAF. */
    fun onPiperPickerStart() {
        if (_state.value.importingModelId != null) return
        val modelId = configRepo.modelsCatalog.value.activeProfile.tts
        treeImportFlow.start(modelId)
        _state.update {
            it.copy(
                modelFeedback = it.modelFeedback + (modelId to ModelFeedback("Selecciona la carpeta piper_es que contiene es_ES.onnx, tokens.txt y espeak-ng-data/", ModelFeedbackTone.INFO)),
            )
        }
    }

    /** Resultado del selector `OpenDocumentTree`; `null` significa cancelación. */
    fun onPiperTreeResult(uri: Uri?, sha: String) {
        if (_state.value.importingModelId != null) return
        val catalog = configRepo.modelsCatalog.value
        val modelId = catalog.activeProfile.tts
        if (uri == null) {
            val result = treeImportFlow.cancelled(modelId)
            _state.update {
                it.copy(
                    message = result.message,
                    modelFeedback = it.modelFeedback + (modelId to ModelFeedback(result.message, ModelFeedbackTone.WARN)),
                )
            }
            return
        }
        val spec = catalog.models[modelId]
        if (spec == null) {
            val msg = "Modelo TTS $modelId no definido en el catálogo"
            logger.warn("MODEL", "IMPORT_REJECTED", "Importación rechazada para $modelId: $msg", labels = mapOf("modelId" to modelId))
            _state.update {
                it.copy(
                    message = msg,
                    modelFeedback = it.modelFeedback + (modelId to ModelFeedback(msg, ModelFeedbackTone.ERROR)),
                )
            }
            return
        }
        val provider = uri.authority
        val uriLabel = treeImportFlow.safeUriLabel(uri.toString(), uri.scheme, provider)
        viewModelScope.launch {
            _state.update {
                it.copy(
                    busy = true,
                    importingModelId = modelId,
                    message = "Importando paquete Piper…",
                    modelFeedback = it.modelFeedback + (modelId to ModelFeedback("Importando paquete Piper (~350 archivos)…", ModelFeedbackTone.INFO)),
                )
            }
            val flowResult = withContext(Dispatchers.IO) {
                try {
                    val persist = SafModelImporter.takePersistableReadPermission(appContext, uri)
                    if (persist is AppResult.Failure) {
                        treeImportFlow.logPersistPermissionFailure(modelId, provider, persist.error)
                    }
                    treeImportFlow.resultReceived(
                        slot = modelId,
                        uriLabel = uriLabel,
                        provider = provider,
                        persistablePermission = persist is AppResult.Success,
                    )
                    val scan = SafModelImporter.tree(appContext, uri, spec)
                    treeImportFlow.selected(
                        slot = modelId,
                        uriLabel = uriLabel,
                        provider = provider,
                        shaProvided = sha.isNotBlank(),
                        scan = scan,
                        importPackage = { treeScan ->
                            importer.import(modelId, spec, treeScan.files, expectedSha256 = null)
                        },
                    )
                } catch (e: Exception) {
                    treeImportFlow.unexpected(modelId, provider, uriLabel, e)
                }
            }
            refreshModels()
            val feedback = when {
                flowResult.ok -> ModelFeedback(flowResult.message, ModelFeedbackTone.OK)
                flowResult.cancelled -> ModelFeedback(flowResult.message, ModelFeedbackTone.WARN)
                else -> ModelFeedback(flowResult.message, ModelFeedbackTone.ERROR)
            }
            _state.update { current ->
                current.copy(
                    busy = false,
                    importingModelId = null,
                    message = flowResult.message,
                    modelFeedback = current.modelFeedback + (modelId to feedback),
                )
            }
        }
    }

    fun moveYouTube(index: Int, delta: Int) {
        val current = configRepo.appPriorities.value
        val targets = current.youtubeTargets.toMutableList()
        val newIndex = index + delta
        if (index !in targets.indices || newIndex !in targets.indices) return
        val moved = targets.removeAt(index)
        targets.add(newIndex, moved)
        applyPriorities(current.copy(youtubeTargets = targets), "Prioridad de YouTube actualizada")
    }

    fun setDefaultSearchEngine(name: String) {
        val current = configRepo.appPriorities.value
        if (!current.searchEngines.containsKey(name)) {
            setMessage("Motor de búsqueda desconocido: $name")
            return
        }
        applyPriorities(current.copy(defaultSearchEngine = name), "Motor de búsqueda por defecto: $name")
    }

    fun updateSearxngTemplate(template: String) {
        val clean = template.trim()
        if (!clean.startsWith("https://") || !clean.contains("{q}")) {
            setMessage("La URL de SearXNG debe empezar por https:// e incluir {q}")
            return
        }
        val current = configRepo.appPriorities.value
        applyPriorities(current.copy(searchEngines = current.searchEngines + ("searxng" to clean)), "URL de SearXNG guardada")
    }

    private fun applyPriorities(updated: AppPrioritiesConfig, okMessage: String) {
        val json = ConfigRepository.json.encodeToString(AppPrioritiesConfig.serializer(), updated)
        when (val result = configRepo.importConfig(ConfigFile.APP_PRIORITIES, json)) {
            is AppResult.Success -> setMessage(okMessage)
            is AppResult.Failure -> setMessage("No se pudo guardar la prioridad: ${result.error.message}")
        }
    }

    fun exportConfig(file: ConfigFile): AppResult<String> = configRepo.exportConfig(file)

    fun writeTextToUri(uri: Uri, text: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("No se pudo abrir el destino")
                }
            }
            setMessage(if (result.isSuccess) "Configuración exportada" else "Error exportando: ${result.exceptionOrNull()?.message}")
        }
    }

    fun importConfigFromUri(file: ConfigFile, uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val result = withContext(Dispatchers.IO) {
                val text = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("No se pudo leer el archivo")
                }.getOrElse { return@withContext AppResult.Failure(AppError.InvalidInput("No se pudo leer el JSON: ${it.message}", it)) }
                configRepo.importConfig(file, text)
            }
            refreshModels()
            _state.update {
                it.copy(
                    busy = false,
                    message = when (result) {
                        is AppResult.Success -> "Configuración ${file.fileName} importada y aplicada"
                        is AppResult.Failure -> "Importación rechazada: ${result.error.message}"
                    },
                )
            }
        }
    }

    companion object {
        private val MAC_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
        private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}
