package com.copiloto.service

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.copiloto.core.audio.ActivationChimeOutcome
import com.copiloto.core.audio.ActivationListenSequencer
import com.copiloto.core.audio.AudioFocusManager
import com.copiloto.core.audio.ChimeAudioEnvironment
import com.copiloto.core.audio.ChimePlaybackResult
import com.copiloto.core.audio.ConfirmationToneGenerator
import com.copiloto.core.audio.ConfirmationTonePlayer
import com.copiloto.core.audio.EarconPlayer
import com.copiloto.core.audio.EarconType
import com.copiloto.core.audio.MicRoutingManager
import com.copiloto.core.audio.PcmAudioPlayer
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.LogLevel
import com.copiloto.core.common.SessionSttAudioStore
import com.copiloto.core.common.SessionTranscriptStore
import com.copiloto.core.common.map
import com.copiloto.core.config.ConfigRepository
import com.copiloto.core.database.AliasRepository
import com.copiloto.core.database.CarProfileRepository
import com.copiloto.core.database.CarProfileEntity
import com.copiloto.core.database.CommandStatsRepository
import com.copiloto.core.database.TriggerLoadResult
import com.copiloto.core.database.TriggerRepository
import com.copiloto.core.ml.OpenWakeWordPipeline
import com.copiloto.core.domain.Command
import com.copiloto.core.domain.CommandExecution
import com.copiloto.core.domain.ConfirmationRequest
import com.copiloto.core.domain.CooldownPolicy
import com.copiloto.core.domain.ControlIntent
import com.copiloto.core.domain.DrivingEvent
import com.copiloto.core.domain.DrivingState
import com.copiloto.core.domain.DrivingStateMachine
import com.copiloto.core.domain.DrivingStatus
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.domain.ExecuteCommandUseCase
import com.copiloto.core.domain.IntentParser
import com.copiloto.core.domain.ParseOutcome
import com.copiloto.core.domain.TranscriptUiState
import com.copiloto.core.domain.TransitionResult
import com.copiloto.core.ml.InitialPromptBuilder
import com.copiloto.core.ml.ModelInstallEvents
import com.copiloto.core.ml.PreparedWhisperAudio
import com.copiloto.core.ml.SttModelResolver
import com.copiloto.core.ml.ThermalGovernor
import com.copiloto.core.ml.WhisperAudioPreprocessor
import com.copiloto.core.ml.WhisperDecodePlanner
import com.copiloto.core.platform.AccessibilityLaunchBridge
import com.copiloto.core.platform.AndroidScreenStateProvider
import com.copiloto.core.platform.AudioMode
import com.copiloto.core.platform.BluetoothMonitor
import com.copiloto.core.platform.CarConnectionState
import com.copiloto.core.platform.CompanionPresenceBus
import com.copiloto.core.platform.ContactResolver
import com.copiloto.core.platform.DeviceStatusProvider
import com.copiloto.core.platform.IntentLauncher
import com.copiloto.core.platform.NotificationBufferService
import com.copiloto.core.platform.NotificationPolicyState
import com.copiloto.core.platform.PendingUnlockAction
import com.copiloto.core.platform.PendingUnlockQueue
import com.copiloto.core.platform.PermissionUtils
import com.copiloto.core.platform.ScreenAwareLaunchPolicy
import com.copiloto.core.platform.ScreenLaunchDecision
import com.copiloto.core.platform.ScreenState
import com.copiloto.core.platform.ScreenStateProvider
import com.copiloto.core.platform.ServiceContract
import com.copiloto.core.platform.SettingsStore
import com.copiloto.core.platform.normalizeMac
import com.copiloto.core.platform.toLogLabels
import com.copiloto.notify.CopilotoNotifications
import com.copiloto.wake.WakeLaunchActivity
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Servicio en primer plano que posee el ciclo de escucha completo:
 * Bluetooth -> ARMED -> disparador ONNX -> earcon -> VAD -> Whisper -> parser -> ejecución -> TTS -> cooldown.
 */
class CopilotoForegroundService : Service(), KoinComponent {

    private val logger: AppLogger by inject()
    private val configRepo: ConfigRepository by inject()
    private val settingsStore: SettingsStore by inject()
    private val statusHolder: DrivingStatusHolder by inject()
    private val sessionTranscript: SessionTranscriptStore by inject()
    private val sttAudioStore: SessionSttAudioStore by inject()
    private val bluetoothMonitor: BluetoothMonitor by inject()
    private val audioFocus: AudioFocusManager by inject()
    private val earconPlayer: EarconPlayer by inject()
    private val micRouting: MicRoutingManager by inject()
    private val pcmPlayer: PcmAudioPlayer by inject()
    private val thermalGovernor: ThermalGovernor by inject()
    private val audioManager: AudioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val screenStateProvider: ScreenStateProvider by lazy { AndroidScreenStateProvider(this) }
    private val pendingUnlockQueue = PendingUnlockQueue()
    private val transcriptionTonePlayer = ConfirmationTonePlayer(
        audioEnvironmentProvider = { currentChimeEnvironment() },
    )
    private val activationSequencer = ActivationListenSequencer()
    private val modelRuntime: ModelRuntime by inject()
    private val intentLauncher: IntentLauncher by inject()
    private val contactResolver: ContactResolver by inject()
    private val deviceStatusProvider: DeviceStatusProvider by inject()
    private val commandStats: CommandStatsRepository by inject()
    private val carProfileRepo: CarProfileRepository by inject()
    private val triggerRepo: TriggerRepository by inject()
    private val aliasRepo: AliasRepository by inject()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMachine = DrivingStateMachine()
    private val parserRef = AtomicReference<IntentParser>()
    private val handlingTrigger = AtomicBoolean(false)
    private lateinit var audioSession: AudioSessionCoordinator
    private lateinit var executeUseCase: ExecuteCommandUseCase

    private var triggerLoopJob: Job? = null
    private var activationJob: Job? = null
    private var cooldownJob: Job? = null
    private var disconnectGraceJob: Job? = null
    private var muteResumeJob: Job? = null
    private var foregroundStarted = false
    private var modeListener: Any? = null
    private var activationWakeLock: PowerManager.WakeLock? = null
    private var pendingUnlockJob: Job? = null
    private var userPresentReceiverRegistered = false
    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) {
                serviceScope.launch { handleUserPresent() }
            }
        }
    }

    @Volatile private var muted = false
    @Volatile private var mutedUntilMs = 0L
    @Volatile private var manualArm = false
    @Volatile private var autoArmed = false
    @Volatile private var callModeActive = false
    @Volatile private var lastThermalPause = false
    @Volatile private var currentCarProfile: CarProfileEntity? = null
    @Volatile private var passengerMode = false
    @Volatile private var explicitCallConfirm = false
    @Volatile private var preferredSttMode: String = SttModelResolver.MODE_AUTO
    @Volatile private var audioMode: AudioMode = AudioMode.STANDARD
    @Volatile private var transcribeChime: Boolean = true
    @Volatile private var activeTrigger: TriggerLoadResult = TriggerLoadResult.None
    @Volatile private var lastTriggerScore: Double? = null
    @Volatile private var lastSnr: Double? = null
    @Volatile private var lastMelMs: Double? = null
    @Volatile private var lastEmbMs: Double? = null
    @Volatile private var lastPipelineId: String? = null
    @Volatile private var lastScoreLogAt = 0L
    @Volatile private var lastStatusMetricsAt = 0L
    @Volatile private var currentCid: String? = null
    @Volatile private var activationStartedNs = 0L
    @Volatile private var pendingNoMatchCooldown = false

    override fun onCreate() {
        super.onCreate()
        CopilotoNotifications.createChannels(this)

        parserRef.set(buildParser())
        NotificationPolicyState.logger = logger
        NotificationPolicyState.policy = configRepo.notificationPolicy.value
        NotificationPolicyState.extraBlockedPackages = emptySet()

        executeUseCase = ExecuteCommandUseCase(
            port = CommandActionPortAdapter(
                logger = logger,
                contactResolver = contactResolver,
                intentLauncher = intentLauncher,
                deviceStatusProvider = deviceStatusProvider,
                aliasProvider = { aliasRepo.contactAliases() },
                silenceHandler = { minutes -> handleSilence(minutes) },
            ),
            passengerMode = { passengerMode },
            explicitCallConfirmation = { explicitCallConfirm },
        )

        audioSession = AudioSessionCoordinator(
            context = applicationContext,
            configProvider = { configRepo.audioDefaults.value },
            logger = logger,
            micRouting = micRouting,
            preferredMicIdProvider = { currentCarProfile?.preferredMicId },
            onCaptureError = { error ->
                serviceScope.launch {
                    logger.error("AUDIO", "CAPTURE_FAILED", "Fallo de captura: ${error.message}")
                    stateMachine.dispatch(DrivingEvent.Failure(error.message))
                }
            },
            audioModeProvider = { audioMode },
        )

        callModeActive = isCallMode(audioManager.mode)
        registerCallModeListener()
        registerUserPresentReceiver()
        bluetoothMonitor.start(emptyList())
        startObservers()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null || action !in ALLOWED_ACTIONS) {
            logger.warn("SERVICE", "BAD_ACTION", "Acción de servicio desconocida; se ignora", metrics = mapOf("actionHash" to (action?.hashCode() ?: 0).toDouble()))
            if (action == null || action != ServiceContract.ACTION_DISARM) stopSelf(startId)
            return START_NOT_STICKY
        }
        logger.info("SERVICE", "ACTION", "Acción recibida por el servicio", metrics = mapOf("action" to actionCode(action).toDouble()))
        if (!foregroundStarted && !ensureForeground()) {
            return START_NOT_STICKY
        }
        if (action == ServiceContract.ACTION_DISARM) {
            disarmAndStop()
            return START_NOT_STICKY
        }
        when (action) {
            ServiceContract.ACTION_ARM -> {
                manualArm = true
                armNow(triggerAfter = false)
            }
            ServiceContract.ACTION_COMPANION_ARM -> {
                autoArmed = true
                bluetoothMonitor.refresh()
                armNow(triggerAfter = false)
            }
            ServiceContract.ACTION_TRIGGER, ServiceContract.ACTION_NFC_TRIGGER -> {
                manualArm = true
                unmuteInternal()
                val triggerSource = if (action == ServiceContract.ACTION_NFC_TRIGGER) "nfc_trigger" else "mic_button"
                if (stateMachine.current() == DrivingState.Idle || stateMachine.current() is DrivingState.Error) {
                    armNow(triggerAfter = true, triggerSource = triggerSource)
                } else {
                    if (callModeActive) {
                        serviceScope.launch { stateMachine.dispatch(DrivingEvent.CallStarted) }
                    }
                    requestManualTrigger(triggerSource)
                }
            }
            ServiceContract.ACTION_TILE_TOGGLE -> {
                if (!manualArm && stateMachine.current() == DrivingState.Idle) {
                    manualArm = true
                    armNow(triggerAfter = false)
                } else {
                    disarmAndStop()
                }
            }
            ServiceContract.ACTION_TOGGLE_MUTE -> toggleMute()
            ServiceContract.ACTION_CANCEL -> {
                serviceScope.launch {
                    val state = stateMachine.current()
                    val inActivation = state == DrivingState.Beep ||
                        state == DrivingState.Listening ||
                        state == DrivingState.Transcribing ||
                        state == DrivingState.Confirming ||
                        state == DrivingState.Acting
                    val hasJob = activationJob?.isActive == true || handlingTrigger.get()
                    logger.info(
                        "SERVICE",
                        "CANCEL_RECEIVED",
                        "Acción de cancelación recibida",
                        metrics = mapOf("inActivation" to if (inActivation || hasJob) 1.0 else 0.0),
                        labels = mapOf("state" to state.label),
                    )
                    if (inActivation || hasJob) {
                        cancelActiveActivation("ACTION_CANCEL")
                        stateMachine.dispatch(DrivingEvent.Cancel)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureForeground(): Boolean {
        val type = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            else -> 0
        }
        return try {
            ServiceCompat.startForeground(
                this,
                CopilotoNotifications.NOTIFICATION_ID,
                CopilotoNotifications.buildStatusNotification(this, statusHolder.current()),
                type,
            )
            foregroundStarted = true
            true
        } catch (e: IllegalStateException) {
            logger.warn("SERVICE", "FGS_BLOCKED", "Android bloqueó startForeground (${e.javaClass.simpleName}); se publica notificación de respaldo")
            CopilotoNotifications.postTapToStart(this)
            stopSelf()
            false
        } catch (e: SecurityException) {
            logger.warn("SERVICE", "FGS_SECURITY", "Sin permiso para startForeground: ${e.message}")
            CopilotoNotifications.postTapToStart(this)
            stopSelf()
            false
        }
    }

    private fun refreshNotification() {
        if (!foregroundStarted) return
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            manager.notify(CopilotoNotifications.NOTIFICATION_ID, CopilotoNotifications.buildStatusNotification(this, statusHolder.current()))
        }.onFailure { logger.debug("SERVICE", "NOTIF_UPDATE", "No se pudo actualizar la notificación: ${it.message}") }
    }

    private fun buildParser(): IntentParser = IntentParser(
        configRepo.intentGrammar.value,
        configRepo.phoneticAliases.value,
    )

    private fun startObservers() {
        serviceScope.launch {
            settingsStore.passengerMode.collectLatest { passengerMode = it }
        }
        serviceScope.launch {
            settingsStore.explicitCallConfirmation.collectLatest { explicitCallConfirm = it }
        }
        serviceScope.launch {
            settingsStore.saveTranscriptRam.collectLatest { sessionTranscript.setEnabled(it) }
        }
        serviceScope.launch {
            settingsStore.preferredSttMode.collectLatest { mode ->
                preferredSttMode = SttModelResolver.normalizeMode(mode)
                refreshEffectiveSttModel()
            }
        }
        serviceScope.launch {
            settingsStore.audioMode.collectLatest { mode ->
                audioMode = AudioMode.fromId(mode)
            }
        }
        serviceScope.launch {
            settingsStore.transcribeChime.collectLatest { enabled ->
                transcribeChime = enabled
            }
        }
        serviceScope.launch {
            settingsStore.logLevel.collectLatest { name ->
                logger.setLevel(LogLevel.entries.firstOrNull { it.name == name } ?: LogLevel.INFO)
            }
        }
        serviceScope.launch {
            settingsStore.extraBlockedPackages.collectLatest { NotificationPolicyState.extraBlockedPackages = it }
        }
        serviceScope.launch {
            configRepo.revision.collectLatest {
                parserRef.set(buildParser())
                NotificationPolicyState.policy = configRepo.notificationPolicy.value
                logger.debug("CONFIG", "HOT_RELOAD", "Configuración recargada en el servicio")
                refreshEffectiveSttModel()
            }
        }
        serviceScope.launch {
            configRepo.notificationPolicy.collectLatest { NotificationPolicyState.policy = it }
        }
        serviceScope.launch {
            carProfileRepo.observeAll().collectLatest { profiles ->
                bluetoothMonitor.updateProfiles(profiles)
                val connected = (bluetoothMonitor.state.value as? CarConnectionState.Connected)?.profile
                if (connected != null) {
                    val updated = profiles.firstOrNull { it.id == connected.id && it.enabled }
                    if (updated != null) currentCarProfile = updated
                }
            }
        }
        serviceScope.launch {
            triggerRepo.observeProfiles().collectLatest {
                val loaded = triggerRepo.loadActive(OpenWakeWordPipeline.PIPELINE_ID, OpenWakeWordPipeline.EMBEDDING_DIM)
                activeTrigger = loaded
                when (loaded) {
                    is TriggerLoadResult.Incompatible -> logger.warn(
                        "TRIGGER",
                        "TRIGGER_INCOMPATIBLE",
                        loaded.reason,
                        metrics = mapOf("profilePipeline" to 1.0, "embeddingDim" to loaded.profile.embeddingDim.toDouble()),
                        labels = mapOf("pipelineId" to loaded.profile.pipelineId),
                    )
                    is TriggerLoadResult.Ready -> logger.info(
                        "TRIGGER",
                        "TRIGGER_LOADED",
                        "Plantilla de disparador cargada",
                        metrics = mapOf(
                            "takes" to loaded.signature.positiveSequences.size.toDouble(),
                            "templates" to loaded.signature.positiveSequences.sumOf { it.size }.toDouble(),
                            "threshold" to loaded.signature.profile.threshold,
                        ),
                        labels = mapOf("pipelineId" to loaded.signature.profile.pipelineId),
                    )
                    TriggerLoadResult.None -> logger.info(
                        "TRIGGER",
                        "TRIGGER_NONE",
                        "Sin plantilla de disparador guardada",
                        labels = mapOf("pipelineId" to OpenWakeWordPipeline.PIPELINE_ID),
                    )
                }
                val armed = stateMachine.current() == DrivingState.Armed
                updateStatus { copy(triggerConfigured = loaded is TriggerLoadResult.Ready && modelRuntime.triggerPipelineReady()) }
                if (armed && !mutedNow()) {
                    triggerLoopJob?.cancel()
                    triggerLoopJob = null
                    startTriggerLoopIfPossible()
                }
            }
        }
        serviceScope.launch {
            bluetoothMonitor.state.collectLatest { handleBluetoothState(it) }
        }
        serviceScope.launch {
            CompanionPresenceBus.presentMacs.collectLatest { macs ->
                bluetoothMonitor.refresh()
                if (macs.isNotEmpty()) {
                    val enabled = carProfileRepo.getEnabled()
                    val match = enabled.firstOrNull { normalizeMac(it.macAddress) in macs }
                    if (match != null) {
                        if (disconnectGraceJob?.isActive == true) disconnectGraceJob?.cancel()
                        val state = bluetoothMonitor.state.value
                        if (state !is CarConnectionState.Connected) {
                            logger.info("BT", "CDM_PRESENCE", "Presencia CDM del coche detectada")
                            handleConnectedProfile(match)
                        }
                    }
                } else if (currentCarProfile == null) {
                    scheduleDisconnectGraceIfNeeded()
                }
            }
        }
        serviceScope.launch {
            thermalGovernor.action.collectLatest { action ->
                if (action.pauseCapture != lastThermalPause) {
                    lastThermalPause = action.pauseCapture
                    stateMachine.dispatch(DrivingEvent.ThermalChanged(action.thermalStatus, action.pauseCapture))
                }
                refreshEffectiveSttModel()
            }
        }
        serviceScope.launch {
            ModelInstallEvents.revision.collectLatest { refreshEffectiveSttModel() }
        }
        serviceScope.launch { refreshEffectiveSttModel() }
        serviceScope.launch {
            stateMachine.state.collectLatest { state -> onStateChanged(state) }
        }
    }

    private fun refreshEffectiveSttModel() {
        val id = modelRuntime.effectiveSttModelId(
            preferredMode = preferredSttMode,
            thermalTier = thermalGovernor.action.value.sttModelTier,
        )
        updateStatus {
            if (effectiveSttModelId == id) this else copy(effectiveSttModelId = id)
        }
    }

    // ------------------------------------------------------------------ Bluetooth
    private suspend fun handleBluetoothState(state: CarConnectionState) {
        when (state) {
            is CarConnectionState.Connected -> handleConnectedProfile(state.profile)
            CarConnectionState.Disconnected, CarConnectionState.BluetoothOff, CarConnectionState.NoPermission -> {
                currentCarProfile = null
                updateStatus { copy(bluetoothConnected = false) }
                refreshNotification()
                scheduleDisconnectGraceIfNeeded()
            }
        }
    }

    private fun scheduleDisconnectGraceIfNeeded() {
        if (!autoArmed || manualArm) return
        if (currentCarProfile != null) return
        if (stateMachine.current() == DrivingState.Idle) return
        if (disconnectGraceJob?.isActive == true) return
        val graceMs = configRepo.audioDefaults.value.disconnectGraceMs
        logger.info("BT", "GRACE_STARTED", "Desconexión Bluetooth; espera de gracia iniciada", metrics = mapOf("graceMs" to graceMs.toDouble()))
        disconnectGraceJob = serviceScope.launch {
            delay(graceMs)
            if (currentCarProfile == null) {
                logger.info("BT", "GRACE_EXPIRED", "Periodo de gracia agotado: se detiene captura, se liberan modelos y se borra el búfer")
                disarmInternal()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private suspend fun handleConnectedProfile(profile: CarProfileEntity) {
        if (!profile.enabled) return
        disconnectGraceJob?.cancel()
        disconnectGraceJob = null
        val wasConnected = currentCarProfile?.id == profile.id
        currentCarProfile = profile
        updateStatus { copy(bluetoothConnected = true, carName = profile.name) }
        refreshNotification()
        if (wasConnected) return
        autoArmed = true
        logger.info("BT", "CAR_READY", "Coche autorizado listo para armar", pii = mapOf("contact" to profile.name))
        if (stateMachine.current() == DrivingState.Idle || stateMachine.current() is DrivingState.Error) {
            if (!mutedNow()) {
                armNow(triggerAfter = false)
            }
        } else if (stateMachine.current() == DrivingState.Armed) {
            ensureArmedCapture()
        }
    }

    // ---------------------------------------------------------------- arm/disarm
    private fun armNow(triggerAfter: Boolean, triggerSource: String = "mic_button") {
        serviceScope.launch {
            if (!PermissionUtils.hasRecordAudio(this@CopilotoForegroundService)) {
                logger.warn("SERVICE", "NO_MIC_PERMISSION", "Falta permiso RECORD_AUDIO para armar")
                updateStatus { copy(statusMessage = "Concede el permiso de micrófono") }
                refreshNotification()
                return@launch
            }
            if (isCallMode(audioManager.mode)) callModeActive = true
            if (callModeActive) {
                if (stateMachine.current() == DrivingState.Idle) stateMachine.dispatch(DrivingEvent.Arm)
                stateMachine.dispatch(DrivingEvent.CallStarted)
                return@launch
            }
            if (stateMachine.current() is DrivingState.Error) stateMachine.dispatch(DrivingEvent.Recover)
            if (stateMachine.current() == DrivingState.Idle) stateMachine.dispatch(DrivingEvent.Arm)
            val after = stateMachine.current()
            if (triggerAfter && after == DrivingState.Armed) {
                requestManualTrigger(triggerSource)
            }
            ensureArmedCapture()
        }
    }

    private fun ensureArmedCapture() {
        if (stateMachine.current() != DrivingState.Armed) return
        if (mutedNow()) {
            triggerLoopJob?.cancel()
            triggerLoopJob = null
            audioSession.stopCapture()
            updateStatus { copy(statusMessage = "Silenciado") }
            refreshNotification()
            return
        }
        if (lastThermalPause || callModeActive) return
        startTriggerLoopIfPossible()
    }

    private fun startTriggerLoopIfPossible() {
        if (triggerLoopJob?.isActive == true) return
        if (handlingTrigger.get()) return
        if (stateMachine.current() != DrivingState.Armed || mutedNow()) return
        val signature = when (val trigger = activeTrigger) {
            TriggerLoadResult.None -> {
                updateStatus { copy(triggerConfigured = false, statusMessage = "Sin disparador: graba uno en Disparador") }
                refreshNotification()
                return
            }
            is TriggerLoadResult.Incompatible -> {
                updateStatus {
                    copy(
                        triggerConfigured = false,
                        statusMessage = "Disparador incompatible (${trigger.profile.pipelineId}): vuelve a grabarlo",
                    )
                }
                refreshNotification()
                return
            }
            is TriggerLoadResult.Ready -> trigger.signature
        }
        val detector = when (val d = modelRuntime.triggerDetector(1)) {
            is AppResult.Failure -> {
                // El mensaje indica exactamente qué ranura falta (melspectrogram o embedding_model).
                logger.warn("TRIGGER", "PIPELINE_UNAVAILABLE", "No se puede armar el disparador: ${d.error.message}")
                updateStatus {
                    copy(
                        triggerConfigured = false,
                        statusMessage = d.error.message,
                        pipelineId = OpenWakeWordPipeline.PIPELINE_ID,
                    )
                }
                refreshNotification()
                return
            }
            is AppResult.Success -> d.value
        }
        val sensitivity = currentCarProfile?.triggerSensitivity ?: 1.0
        val threshold = (signature.profile.threshold * sensitivity).coerceIn(0.3, 0.99)
        val evalEverySteps = maxOf(1, Math.round(thermalGovernor.action.value.triggerHopMs.toDouble() / detector.stepMs).toInt())
        updateStatus {
            copy(
                triggerConfigured = true,
                pipelineId = detector.pipelineId,
                melMs = null,
                embMs = null,
            )
        }
        refreshNotification()
        logger.info(
            "TRIGGER",
            "PIPELINE_READY",
            "Disparador openWakeWord armado",
            metrics = mapOf(
                "threshold" to threshold,
                "stepMs" to detector.stepMs.toDouble(),
                "evalEverySteps" to evalEverySteps.toDouble(),
            ),
            labels = mapOf("pipelineId" to detector.pipelineId),
        )
        triggerLoopJob = serviceScope.launch {
            try {
                when (val started = audioSession.startCapture()) {
                    is AppResult.Failure -> {
                        stateMachine.dispatch(DrivingEvent.Failure(started.error.message))
                        return@launch
                    }
                    is AppResult.Success -> Unit
                }
                val result = audioSession.awaitTrigger(
                    detector = detector,
                    signature = signature,
                    threshold = threshold,
                    evalEverySteps = evalEverySteps,
                    shouldStop = {
                        stateMachine.current() != DrivingState.Armed || handlingTrigger.get() || mutedNow()
                    },
                    onMetrics = { m ->
                        lastTriggerScore = m.score
                        lastSnr = m.snrDb
                        if (m.evaluated) {
                            lastMelMs = m.melMs
                            lastEmbMs = m.embMs
                        }
                        lastPipelineId = m.pipelineId
                        val now = SystemClock.uptimeMillis()
                        if (m.evaluated && (now - lastScoreLogAt >= 500L || m.score >= threshold - 0.05)) {
                            lastScoreLogAt = now
                            logger.debug(
                                "TRIGGER",
                                "SCORE_EVAL",
                                "Evaluación openWakeWord",
                                state = "ARMED",
                                cid = currentCid,
                                metrics = mapOf(
                                    "cosSim" to m.score,
                                    "templateSim" to m.templateScore,
                                    "centroidSim" to m.centroidScore,
                                    "snrDb" to m.snrDb,
                                    "melMs" to m.melMs,
                                    "embMs" to m.embMs,
                                    "eval" to 1.0,
                                ),
                                labels = mapOf("pipelineId" to m.pipelineId),
                            )
                        }
                        if (now - lastStatusMetricsAt >= 100L) {
                            lastStatusMetricsAt = now
                            updateStatus {
                                copy(
                                    triggerScore = m.score,
                                    snrDb = m.snrDb,
                                    melMs = if (m.evaluated) m.melMs else melMs,
                                    embMs = if (m.evaluated) m.embMs else embMs,
                                    pipelineId = m.pipelineId,
                                    audioLevel = m.level,
                                )
                            }
                        }
                    },
                )
                when (result) {
                    is AudioSessionCoordinator.TriggerWaitResult.Detected -> {
                        if (handlingTrigger.compareAndSet(false, true)) {
                            try {
                                lastTriggerScore = result.score
                                lastSnr = result.snrDb
                                lastMelMs = result.melMs
                                lastEmbMs = result.embMs
                                lastPipelineId = detector.pipelineId
                                logger.info(
                                    "TRIGGER",
                                    "DETECTED",
                                    "Disparador temporal validado",
                                    state = "ARMED",
                                    metrics = mapOf(
                                        "cosSim" to result.score,
                                        "templateSim" to result.templateScore,
                                        "centroidSim" to result.centroidScore,
                                        "snrDb" to result.snrDb,
                                        "melMs" to result.melMs,
                                        "embMs" to result.embMs,
                                    ),
                                    labels = mapOf("pipelineId" to detector.pipelineId),
                                )
                                runActivation("wakeword")
                            } finally {
                                handlingTrigger.set(false)
                                triggerLoopJob = null
                            }
                        }
                    }
                    is AudioSessionCoordinator.TriggerWaitResult.Failed -> {
                        logger.warn("TRIGGER", "WAIT_FAILED", "Espera de disparador fallida: ${result.error.message}")
                        stateMachine.dispatch(DrivingEvent.Failure(result.error.message))
                    }
                    AudioSessionCoordinator.TriggerWaitResult.Cancelled -> Unit
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                logger.error("TRIGGER", "LOOP_CRASH", "Error inesperado en el bucle de disparo: ${e.message}")
                stateMachine.dispatch(DrivingEvent.Failure("Error interno del disparador"))
            } finally {
                if (triggerLoopJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    triggerLoopJob = null
                }
            }
        }
    }

    private fun requestManualTrigger(triggerSource: String = "mic_button") {
        if (mutedNow()) return
        if (stateMachine.current() != DrivingState.Armed) return
        triggerLoopJob?.cancel()
        triggerLoopJob = null
        if (!handlingTrigger.compareAndSet(false, true)) return
        activationJob = serviceScope.launch {
            try {
                runActivation(triggerSource)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                logger.error("SERVICE", "ACTIVATION_CRASH", "Error inesperado en la activación: ${e.message}")
                stateMachine.dispatch(DrivingEvent.Cancel)
            } finally {
                handlingTrigger.set(false)
                if (activationJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    activationJob = null
                }
            }
        }
    }

    /** Cancela el Job de activación (manual o de disparador), la espera de VAD y la captura. */
    private fun cancelActiveActivation(reason: String) {
        val manual = activationJob
        activationJob = null
        val trigger = triggerLoopJob
        triggerLoopJob = null
        val hadJobs = manual?.isActive == true || trigger?.isActive == true
        manual?.cancel()
        trigger?.cancel()
        handlingTrigger.set(false)
        audioSession.stopCapture()
        clearPendingUnlock(reason)
        if (hadJobs) {
            logger.info(
                "SERVICE",
                "ACTIVATION_CANCELLED",
                "Activación en curso cancelada; espera de VAD detenida",
                labels = mapOf("reason" to reason),
            )
        }
    }

    private fun disarmAndStop() {
        serviceScope.launch {
            disarmInternal()
            stopForegroundCompat()
            stopSelf()
        }
    }

    private suspend fun disarmInternal() {
        manualArm = false
        autoArmed = false
        disconnectGraceJob?.cancel()
        disconnectGraceJob = null
        muteResumeJob?.cancel()
        muteResumeJob = null
        cancelActiveActivation("disarm")
        cooldownJob?.cancel()
        cooldownJob = null
        pendingNoMatchCooldown = false
        stateMachine.dispatch(DrivingEvent.Disarm)
        cleanupSession()
        muted = false
        mutedUntilMs = 0L
        lastTriggerScore = null
        lastSnr = null
        lastMelMs = null
        lastEmbMs = null
        lastPipelineId = null
        currentCarProfile = null
        val effectiveStt = modelRuntime.effectiveSttModelId(
            preferredMode = preferredSttMode,
            thermalTier = thermalGovernor.action.value.sttModelTier,
        )
        updateStatus {
            DrivingStatus(
                state = DrivingState.Idle,
                statusMessage = "En espera",
                triggerConfigured = activeTrigger is TriggerLoadResult.Ready && modelRuntime.triggerPipelineReady(),
                pipelineId = OpenWakeWordPipeline.PIPELINE_ID,
                effectiveSttModelId = effectiveStt,
                modelSummary = modelRuntime.loadedSummary(),
            )
        }
        refreshNotification()
    }

    private fun cleanupSession() {
        audioSession.stopCapture()
        modelRuntime.releaseAll()
        NotificationBufferService.clearIfRunning()
        sessionTranscript.clear()
        audioFocus.abandon()
        currentCid = null
        lastTriggerScore = null
        lastSnr = null
        lastMelMs = null
        lastEmbMs = null
    }

    private fun stopForegroundCompat() {
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
    }

    // ------------------------------------------------------------ state handling
    private suspend fun onStateChanged(state: DrivingState) {
        updateStatus { copy(state = state, muted = mutedNow(), statusMessage = stateMessage(state)) }
        refreshNotification()
        when (state) {
            DrivingState.Armed -> {
                if (!mutedNow() && !callModeActive && !lastThermalPause) {
                    startTriggerLoopIfPossible()
                } else {
                    triggerLoopJob?.cancel()
                    triggerLoopJob = null
                    audioSession.stopCapture()
                }
            }
            DrivingState.Beep, DrivingState.Listening -> Unit
            DrivingState.Transcribing, DrivingState.Confirming, DrivingState.Acting -> audioSession.stopCapture()
            is DrivingState.Cooldown -> {
                audioSession.stopCapture()
                cooldownJob?.cancel()
                val noMatch = pendingNoMatchCooldown
                pendingNoMatchCooldown = false
                val cfg = configRepo.audioDefaults.value
                val waitMs = CooldownPolicy.effectiveCooldownMs(
                    noMatch = noMatch,
                    cooldownMs = cfg.cooldownMs,
                    noMatchCooldownMs = cfg.noMatchCooldownMs,
                )
                logger.debug(
                    "SERVICE",
                    "COOLDOWN",
                    "Espera antes de rearmar",
                    metrics = mapOf(
                        "cooldownMs" to waitMs.toDouble(),
                        "noMatch" to if (noMatch) 1.0 else 0.0,
                    ),
                    labels = mapOf("mode" to if (noMatch) "no_match" else "general"),
                )
                cooldownJob = serviceScope.launch {
                    delay(waitMs)
                    stateMachine.dispatch(DrivingEvent.CooldownFinished)
                }
            }
            DrivingState.Idle -> {
                cancelActiveActivation("state_idle")
                audioSession.stopCapture()
            }
            DrivingState.PausedCall -> {
                cancelActiveActivation("paused_call")
                audioSession.stopCapture()
                cooldownJob?.cancel()
            }
            is DrivingState.PausedThermal -> {
                cancelActiveActivation("paused_thermal")
                audioSession.stopCapture()
                modelRuntime.releaseAll()
            }
            is DrivingState.Error -> {
                cancelActiveActivation("state_error")
                audioSession.stopCapture()
                updateStatus { copy(lastError = state.message) }
            }
        }
    }

    private fun stateMessage(state: DrivingState): String = when (state) {
        DrivingState.Idle -> "En espera"
        DrivingState.Armed -> "Running: di tu sonido o pulsa el micrófono"
        DrivingState.Beep -> "Disparador detectado"
        DrivingState.Listening -> "Te escucho"
        DrivingState.Transcribing -> "Transcribiendo"
        DrivingState.Confirming -> "Confirma o cancela"
        DrivingState.Acting -> "Ejecutando"
        is DrivingState.Cooldown -> "Un momento…"
        is DrivingState.PausedThermal -> "Pausa por temperatura elevada"
        DrivingState.PausedCall -> "En llamada: escucha en pausa"
        is DrivingState.Error -> "Error: ${state.message}"
    }

    // --------------------------------------------------------------- activation
    private suspend fun runActivation(triggerSource: String) {
        acquireActivationWakeLock()
        try {
            runActivationInner(triggerSource)
        } finally {
            // Garantiza liberar el ducking también si la activación se cancela a mitad
            // (p. ej. ACTION_CANCEL durante VAD) y evita que la siguiente activación
            // reutilice un foco "held" sin volver a solicitarlo.
            audioFocus.abandon()
            releaseActivationWakeLock()
        }
    }

    private fun acquireActivationWakeLock() {
        releaseActivationWakeLock()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "copiloto:activation")
        lock.setReferenceCounted(false)
        lock.acquire(ACTIVATION_WAKE_LOCK_TIMEOUT_MS)
        activationWakeLock = lock
    }

    private fun releaseActivationWakeLock() {
        val lock = activationWakeLock
        activationWakeLock = null
        if (lock != null) {
            runCatching { if (lock.isHeld) lock.release() }
        }
    }

    private suspend fun runActivationInner(triggerSource: String) {
        pendingNoMatchCooldown = false
        val trigger = stateMachine.dispatch(DrivingEvent.Trigger)
        if (trigger.current != DrivingState.Beep) {
            logger.debug("TRIGGER", "IGNORED", "Trigger ignorado en estado ${trigger.previous.label}")
            return
        }
        val cfg = configRepo.audioDefaults.value
        val cid = logger.newCid()
        currentCid = cid
        activationStartedNs = System.nanoTime()
        updateStatus {
            copy(
                lastCid = cid,
                lastError = null,
                lastCommandSummary = null,
                lastParseStatus = "",
                lastParseDetail = "",
                logLine = "Escuchando…",
            )
        }
        refreshNotification()
        logger.info(
            "TRIGGER",
            "ACTIVATED",
            "Disparador validado",
            state = "ARMED",
            cid = cid,
            metrics = mapOf(
                "cosSim" to if (triggerSource == "wakeword") (lastTriggerScore ?: 0.0) else 0.0,
                "snrDb" to (lastSnr ?: 0.0),
                "melMs" to (lastMelMs ?: 0.0),
                "embMs" to (lastEmbMs ?: 0.0),
            ),
            labels = mapOf(
                "pipelineId" to (lastPipelineId ?: OpenWakeWordPipeline.PIPELINE_ID),
                "triggerSource" to triggerSource,
            ),
        )

        audioFocus.requestDuck()
        val vad = when (val v = modelRuntime.vad()) {
            is AppResult.Failure -> {
                failActivation(cid, v.error)
                return
            }
            is AppResult.Success -> v.value
        }

        // Secuencia exacta al activar (voz o botón Mic): detener openWakeWord -> chime
        // drenado -> margen anti-eco -> limpiar VAD/pre-roll -> abrir captura de la orden.
        // El chime nunca entra en el micrófono ni se reproduce después de grabar.
        val listenStart = activationSequencer.run(
            enabled = transcribeChime,
            callActive = callModeActive,
            postChimeGuardMs = cfg.postChimeGuardMs,
            stopWakeWord = { audioSession.stopCapture() },
            playChime = {
                withContext(Dispatchers.IO) { transcriptionTonePlayer.playDetailed() }
            },
            waitGuard = { ms -> if (ms > 0L) delay(ms) },
            resetVadAndPreRoll = { audioSession.resetSpeechState(vad) },
            startCaptureForSpeech = { audioSession.startCaptureForSpeech() },
            isCancelled = { stateMachine.current() != DrivingState.Beep || callModeActive },
            onChimeFinished = { chimeOutcome -> logActivationChime(cid, triggerSource, chimeOutcome) },
        )
        if (listenStart.cancelled) return
        when (val started = listenStart.startResult) {
            is AppResult.Failure -> {
                failActivation(cid, started.error)
                return
            }
            is AppResult.Success -> Unit
            null -> return
        }
        stateMachine.dispatch(DrivingEvent.BeepFinished)
        val capture = when (val c = audioSession.captureSpeech(
            vad = vad,
            maxListenMs = cfg.maxListenMs.toInt(),
            shouldStop = { stateMachine.current() != DrivingState.Listening },
        )) {
            is AppResult.Failure -> {
                failActivation(cid, c.error)
                return
            }
            is AppResult.Success -> c.value
        }
        if (!capture.hadSpeech || capture.samples.size < 1600) {
            logger.info("VAD", "NO_SPEECH", "Sin voz real; no se despierta al STT", cid = cid, state = "LISTENING", metrics = mapOf("listenMs" to capture.durationMs.toDouble()))
            updateStatus { copy(statusMessage = "No te escuché", logLine = "Sin voz") }
            stateMachine.dispatch(DrivingEvent.Cancel)
            audioFocus.abandon()
            return
        }
        val preparedAudio = prepareWhisperAudio(capture, cfg)
        val audioMetrics = whisperAudioMetrics(preparedAudio, capture)
        val audioLabels = captureAudioLabels(capture)
        logger.info(
            "VAD",
            "SPEECH_CAPTURED",
            "Voz capturada",
            cid = cid,
            state = "LISTENING",
            metrics = mapOf("speechMs" to capture.speechMs.toDouble(), "capturedMs" to capture.durationMs.toDouble()) + audioMetrics,
            labels = audioLabels,
        )
        // Detiene AudioRecord y libera NoiseSuppressor/AcousticEchoCanceler antes de
        // transcribir. El chime ya sonó al activar: aquí no se reproduce ningún tono.
        audioSession.stopCapture()
        stateMachine.dispatch(DrivingEvent.CaptureFinished)

        val thermal = thermalGovernor.action.value
        val transcription = when (val stt = transcribe(cid, preparedAudio.samples, thermal, audioMetrics, audioLabels)) {
            is AppResult.Failure -> {
                failActivation(cid, stt.error, spoken = friendlyError(stt.error))
                return
            }
            is AppResult.Success -> stt.value
        }
        val transcript = transcription.text.trim()
        if (sessionTranscript.enabled.value) sessionTranscript.record(transcript)
        if (transcript.isBlank()) {
            updateStatus {
                TranscriptUiState.afterTranscribe(
                    this,
                    transcript = "",
                    modelId = transcription.modelId,
                    sttMs = transcription.latencyMs,
                    outcome = ParseOutcome.NoMatch(""),
                )
            }
            pendingNoMatchCooldown = true
            finishWithSpeech(cid, "No te entendí", recordRule = null, transcript = null)
            return
        }

        val parsed = parserRef.get().parse(transcript)
        updateStatus {
            TranscriptUiState.afterTranscribe(
                this,
                transcript = transcript,
                modelId = transcription.modelId,
                sttMs = transcription.latencyMs,
                outcome = parsed,
            )
        }
        if (parsed is ParseOutcome.NoMatch) {
            logger.info(
                "PARSER",
                "NO_MATCH",
                "Frase sin comando reconocible",
                cid = cid,
                state = "TRANSCRIBING",
                metrics = mapOf(
                    "chars" to transcript.length.toDouble(),
                    "normalizedChars" to parsed.normalizedText.length.toDouble(),
                ),
                labels = mapOf("phase" to "rules", "reason" to "no_match"),
            )
            pendingNoMatchCooldown = true
            finishWithSpeech(cid, "No entendí la orden", recordRule = null, transcript = transcript)
            return
        }
        val matched = parsed as ParseOutcome.Matched
        logger.info(
            "PARSER",
            "MATCH",
            if (matched.fuzzy) "Orden reconocida (coincidencia tolerante)" else "Orden reconocida",
            cid = cid,
            state = "TRANSCRIBING",
            metrics = mapOf("rule" to matched.ruleId.hashCode().toDouble()),
            pii = mapOf("query" to transcript),
            labels = mapOf("rule" to matched.ruleId, "fuzzy" to matched.fuzzy.toString()),
        )
        updateStatus { copy(logLine = matched.ruleId) }
        val parseBase = TranscriptUiState.describeCommand(matched.command)

        if (matched.command == Command.Cancel) {
            finishWithSpeech(cid, "Cancelado", matched.ruleId, transcript)
            return
        }
        if (matched.command == Command.Confirm || matched.command == Command.Deny) {
            finishWithSpeech(cid, "No hay nada que confirmar", matched.ruleId, transcript)
            return
        }
        if (prepareScreenAwareCommand(matched.command, cid)) return

        when (val executed = executeUseCase.execute(matched.command, cid)) {
            is AppResult.Failure -> {
                updateStatus { TranscriptUiState.afterExecutionFailure(this, matched.ruleId, executed.error.message) }
                logger.warn("EXEC", "FAILED", "Orden fallida: ${executed.error.message}", cid = cid)
                failActivation(cid, executed.error, spoken = friendlyError(executed.error), transcript = transcript, ruleId = matched.ruleId)
            }
            is AppResult.Success -> when (val outcome = executed.value) {
                is CommandExecution.Cancelled -> finishWithSpeech(cid, outcome.text, matched.ruleId, transcript)
                is CommandExecution.Spoken -> {
                    stateMachine.dispatch(DrivingEvent.TranscriptReady)
                    logger.info(
                        "EXEC",
                        "DONE",
                        "Orden ejecutada",
                        cid = cid,
                        state = "ACTING",
                        metrics = mapOf(
                            "rule" to matched.ruleId.hashCode().toDouble(),
                            "autoPlay" to if (outcome.autoPlayArmedPackage != null) 1.0 else 0.0,
                        ),
                    )
                    updateStatus {
                        val updated = TranscriptUiState.afterExecutionSuccess(this, parseBase, outcome.text)
                        updated.copy(lastCommandSummary = outcome.text, logLine = outcome.text)
                    }
                    speak(cid, outcome.text)
                    stateMachine.dispatch(DrivingEvent.ActionFinished)
                    recordStat(matched.ruleId, transcript, cid)
                    audioFocus.abandon()
                }
                is CommandExecution.NeedsConfirmation -> {
                    stateMachine.dispatch(DrivingEvent.RequestConfirmation)
                    runConfirmationFlow(cid, outcome.request, cfg, matched.ruleId, transcript)
                }
            }
        }
    }

    private suspend fun runConfirmationFlow(
        cid: String,
        request: ConfirmationRequest,
        cfg: com.copiloto.core.config.AudioDefaultsConfig,
        ruleId: String,
        transcript: String,
    ) {
        logger.info(
            "CONFIRM",
            "REQUESTED",
            if (request.kind == ConfirmationRequest.Kind.CALL) "Confirmación de llamada" else "Confirmación de lectura (modo pasajero)",
            cid = cid,
            state = "CONFIRMING",
            metrics = mapOf("explicitYes" to if (request.requireExplicitYes) 1.0 else 0.0),
        )
        speak(cid, request.announcement)
        audioSession.stopCapture()
        when (val started = audioSession.startCaptureForSpeech()) {
            is AppResult.Failure -> {
                denyConfirmation(cid, ruleId, transcript)
                return
            }
            is AppResult.Success -> Unit
        }
        val vad = when (val v = modelRuntime.vad()) {
            is AppResult.Failure -> {
                denyConfirmation(cid, ruleId, transcript)
                return
            }
            is AppResult.Success -> v.value
        }
        val windowMs = if (request.requireExplicitYes) {
            cfg.confirmWindowMs.toInt().coerceAtLeast(3000)
        } else {
            cfg.confirmWindowMs.toInt().coerceIn(2500, 5000)
        }
        val capture = when (val c = audioSession.captureSpeech(
            vad = vad,
            maxListenMs = windowMs,
            silenceMs = 500,
            minSpeechMs = 150,
            shouldStop = { stateMachine.current() != DrivingState.Confirming },
        )) {
            is AppResult.Failure -> null
            is AppResult.Success -> c.value
        }
        var confirmed = !request.requireExplicitYes // en cuenta atrás, el silencio agota los 3 s y procede
        var heardControl: ControlIntent? = null
        if (capture != null && capture.hadSpeech && capture.samples.size >= 1600) {
            val thermal = thermalGovernor.action.value
            val preparedAudio = prepareWhisperAudio(capture, cfg)
            val audioMetrics = whisperAudioMetrics(preparedAudio, capture)
            val audioLabels = captureAudioLabels(capture)
            val stt = transcribe(cid, preparedAudio.samples, thermal, audioMetrics, audioLabels)
            if (stt is AppResult.Success) {
                val text = stt.value.text.trim()
                if (sessionTranscript.enabled.value && text.isNotEmpty()) sessionTranscript.record(text)
                heardControl = parserRef.get().parseControlResponse(text)
                updateStatus {
                    TranscriptUiState.afterConfirmationTranscript(
                        this,
                        transcript = text,
                        modelId = stt.value.modelId,
                        sttMs = stt.value.latencyMs,
                        detail = "Control: ${heardControl?.name ?: "DESCONOCIDO"}",
                    )
                }
                logger.info(
                    "CONFIRM",
                    "RESPONSE",
                    "Respuesta de confirmación recibida",
                    cid = cid,
                    state = "CONFIRMING",
                    metrics = mapOf("control" to (heardControl?.ordinal ?: -1).toDouble()),
                    pii = mapOf("transcript" to text),
                )
                confirmed = if (request.requireExplicitYes) {
                    heardControl == ControlIntent.CONFIRM
                } else {
                    heardControl != ControlIntent.CANCEL && heardControl != ControlIntent.DENY
                }
            } else if (request.requireExplicitYes) {
                confirmed = false
            }
        }
        if (confirmed) {
            val transition: TransitionResult = stateMachine.dispatch(DrivingEvent.Confirm)
            if (transition.current != DrivingState.Acting) {
                audioFocus.abandon()
                return
            }
            when (val executed = executeUseCase.confirm(request, cid)) {
                is AppResult.Failure -> {
                    failActivation(cid, executed.error, spoken = friendlyError(executed.error), transcript = transcript, ruleId = ruleId)
                }
                is AppResult.Success -> {
                    val spoken = executed.value as CommandExecution.Spoken
                    updateStatus { copy(lastCommandSummary = spoken.text, logLine = spoken.text) }
                    speak(cid, spoken.text)
                    stateMachine.dispatch(DrivingEvent.ActionFinished)
                    recordStat(ruleId, transcript, cid)
                    audioFocus.abandon()
                }
            }
        } else {
            denyConfirmation(cid, ruleId, transcript)
        }
    }

    private suspend fun denyConfirmation(cid: String, ruleId: String, transcript: String) {
        logger.info("CONFIRM", "DENIED", "Confirmación cancelada", cid = cid, state = "CONFIRMING")
        updateStatus { copy(statusMessage = "Cancelado", logLine = "Cancelado") }
        speak(cid, "Cancelado")
        stateMachine.dispatch(DrivingEvent.Deny)
        audioFocus.abandon()
    }

    private suspend fun prepareScreenAwareCommand(command: Command, cid: String): Boolean {
        val commandKind = when (command) {
            is Command.PlayYouTube -> "youtube"
            is Command.Navigate -> "maps"
            else -> return false
        }
        val before = screenStateProvider.current()
        logScreenState("before_command", before, commandKind)
        return when (ScreenAwareLaunchPolicy.decide(before)) {
            ScreenLaunchDecision.LaunchImmediately -> false
            ScreenLaunchDecision.WakeThenLaunch -> {
                launchWakeActivity()
                val after = waitForScreenAwake(2_200L)
                logScreenState("after_wake", after, commandKind)
                if (after.isDeviceLocked) {
                    queuePendingUnlock(command, cid)
                    true
                } else {
                    false
                }
            }
            ScreenLaunchDecision.WakeAndQueueForUnlock -> {
                launchWakeActivity()
                queuePendingUnlock(command, cid)
                true
            }
        }
    }

    private suspend fun waitForScreenAwake(maxMs: Long): ScreenState {
        val deadline = SystemClock.uptimeMillis() + maxMs
        var state = screenStateProvider.current()
        while (SystemClock.uptimeMillis() < deadline) {
            state = screenStateProvider.current()
            if (state.isInteractive && (!state.isKeyguardLocked || state.isDeviceLocked)) return state
            delay(100L)
        }
        return state
    }

    private fun launchWakeActivity() {
        val intent = Intent(this, WakeLaunchActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
        )
        val state = screenStateProvider.current()
        val started = try {
            startActivity(intent)
            true
        } catch (t: RuntimeException) {
            logger.warn(
                "EXEC",
                "WAKE_LAUNCH_FAILED",
                "No se pudo iniciar WakeLaunchActivity",
                labels = mapOf("error" to t.javaClass.simpleName) + state.toLogLabels(),
            )
            false
        }
        if (!started && PermissionUtils.isAccessibilityServiceEnabled(this, CopilotoAccessibilityService::class.java)) {
            AccessibilityLaunchBridge.delegate(
                packageName = packageName,
                action = Intent.ACTION_MAIN,
                componentClass = WakeLaunchActivity::class.java.name,
                mimeType = null,
                extraText = null,
                uri = null,
                flags = intent.flags,
                tag = "WAKE_LAUNCH",
            )
        }
        logger.info(
            "EXEC",
            "WAKE_LAUNCH",
            if (started) "WakeLaunchActivity iniciada" else "WakeLaunchActivity delegada",
            labels = mapOf("started" to started.toString(), "tag" to "WAKE_LAUNCH") + state.toLogLabels(),
        )
    }

    private suspend fun queuePendingUnlock(command: Command, cid: String) {
        val action = when (command) {
            is Command.PlayYouTube -> PendingUnlockAction.PlayYouTube(command.query, command.app)
            is Command.Navigate -> PendingUnlockAction.NavigateMaps(command.destination, command.app)
            else -> return
        }
        val now = SystemClock.uptimeMillis()
        pendingUnlockQueue.enqueue(action, now)
        logger.info(
            "SERVICE",
            "PENDING_UNLOCK_QUEUED",
            "Acción pendiente de desbloqueo guardada en RAM",
            metrics = mapOf("ttlMs" to PendingUnlockQueue.DEFAULT_TTL_MS.toDouble()),
            labels = mapOf("kind" to action.kind) + screenStateProvider.current().toLogLabels(),
        )
        updateStatus {
            copy(lastCommandSummary = action.promptText, logLine = "Pendiente de desbloqueo")
        }
        startPendingUnlockMonitor()
        finishWithSpeech(cid, action.promptText, recordRule = null, transcript = null)
    }

    private fun startPendingUnlockMonitor() {
        pendingUnlockJob?.cancel()
        pendingUnlockJob = serviceScope.launch {
            val deadline = SystemClock.uptimeMillis() + PendingUnlockQueue.DEFAULT_TTL_MS + 1_000L
            while (isActive && SystemClock.uptimeMillis() < deadline) {
                delay(500L)
                if (pendingUnlockQueue.isEmpty()) return@launch
                val now = SystemClock.uptimeMillis()
                val action = pendingUnlockQueue.consumeIfUnlocked(now, screenStateProvider.current())
                if (action != null) {
                    executePendingUnlock(action)
                    return@launch
                }
                if (pendingUnlockQueue.isExpired(now)) {
                    logger.info(
                        "SERVICE",
                        "PENDING_UNLOCK_EXPIRED",
                        "Acción pendiente de desbloqueo expirada",
                        metrics = mapOf("ttlMs" to PendingUnlockQueue.DEFAULT_TTL_MS.toDouble()),
                    )
                    return@launch
                }
            }
            pendingUnlockQueue.clearAll()
        }
    }

    private suspend fun handleUserPresent() {
        if (pendingUnlockQueue.isEmpty()) return
        val state = screenStateProvider.current()
        logScreenState("user_present", state, "pending_unlock")
        val action = pendingUnlockQueue.consumeIfUnlocked(SystemClock.uptimeMillis(), state) ?: return
        pendingUnlockJob?.cancel()
        pendingUnlockJob = null
        executePendingUnlock(action)
    }

    private fun executePendingUnlock(action: PendingUnlockAction) {
        logger.info(
            "SERVICE",
            "PENDING_UNLOCK_RUN",
            "Ejecutando acción pendiente tras desbloqueo",
            labels = mapOf("kind" to action.kind) + screenStateProvider.current().toLogLabels(),
        )
        serviceScope.launch {
            val cid = logger.newCid()
            currentCid = cid
            acquireActivationWakeLock()
            audioFocus.requestDuck()
            try {
                val command = when (action) {
                    is PendingUnlockAction.PlayYouTube -> Command.PlayYouTube(action.query, action.requestedApp)
                    is PendingUnlockAction.NavigateMaps -> Command.Navigate(action.destination, action.navApp)
                }
                when (val executed = executeUseCase.execute(command, cid)) {
                    is AppResult.Failure -> {
                        updateStatus {
                            copy(
                                lastError = executed.error.message,
                                statusMessage = friendlyError(executed.error),
                                logLine = "Error",
                            )
                        }
                        speak(cid, friendlyError(executed.error))
                    }
                    is AppResult.Success -> when (val outcome = executed.value) {
                        is CommandExecution.Spoken -> {
                            updateStatus { copy(lastCommandSummary = outcome.text, logLine = outcome.text) }
                            speak(cid, outcome.text)
                        }
                        is CommandExecution.Cancelled -> speak(cid, outcome.text)
                        is CommandExecution.NeedsConfirmation -> Unit
                    }
                }
            } finally {
                audioFocus.abandon()
                releaseActivationWakeLock()
            }
        }
    }

    private fun clearPendingUnlock(reason: String) {
        pendingUnlockJob?.cancel()
        pendingUnlockJob = null
        val hadPending = pendingUnlockQueue.cancel()
        if (hadPending) {
            logger.info(
                "SERVICE",
                "PENDING_UNLOCK_CLEARED",
                "Acción pendiente de desbloqueo descartada",
                labels = mapOf("reason" to reason),
            )
        }
    }

    private fun logScreenState(stage: String, state: ScreenState, commandKind: String) {
        logger.info(
            "EXEC",
            "SCREEN_STATE",
            "Estado de pantalla",
            labels = mapOf("stage" to stage, "commandKind" to commandKind) + state.toLogLabels(),
        )
    }

    private fun registerUserPresentReceiver() {
        if (userPresentReceiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                this,
                userPresentReceiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            userPresentReceiverRegistered = true
        } catch (t: RuntimeException) {
            logger.warn("SERVICE", "RECEIVER_FAILED", "No se pudo registrar ACTION_USER_PRESENT: ${t.javaClass.simpleName}")
        }
    }

    private fun unregisterUserPresentReceiver() {
        if (!userPresentReceiverRegistered) return
        userPresentReceiverRegistered = false
        runCatching { unregisterReceiver(userPresentReceiver) }
    }

    private suspend fun finishWithSpeech(cid: String, text: String, recordRule: String?, transcript: String?) {
        stateMachine.dispatch(DrivingEvent.TranscriptReady)
        speak(cid, text)
        stateMachine.dispatch(DrivingEvent.ActionFinished)
        if (recordRule != null && transcript != null) recordStat(recordRule, transcript, cid)
        audioFocus.abandon()
    }

    private suspend fun failActivation(
        cid: String,
        error: AppError,
        spoken: String = "No pude completar la orden",
        transcript: String? = null,
        ruleId: String? = null,
    ) {
        logger.warn("SERVICE", "ACTIVATION_FAILED", "Activación fallida: ${error.message}", cid = cid)
        updateStatus { copy(lastError = error.message, statusMessage = spoken, logLine = spoken) }
        when (stateMachine.current()) {
            is DrivingState.Transcribing -> {
                stateMachine.dispatch(DrivingEvent.TranscriptReady)
                speak(cid, spoken)
                stateMachine.dispatch(DrivingEvent.ActionFinished)
            }
            is DrivingState.Acting -> {
                speak(cid, spoken)
                stateMachine.dispatch(DrivingEvent.ActionFinished)
            }
            is DrivingState.Confirming -> {
                speak(cid, spoken)
                stateMachine.dispatch(DrivingEvent.Deny)
            }
            is DrivingState.Beep, is DrivingState.Listening -> {
                speak(cid, spoken)
                stateMachine.dispatch(DrivingEvent.Cancel)
            }
            else -> Unit
        }
        if (ruleId != null && transcript != null) recordStat(ruleId, transcript, cid)
        audioFocus.abandon()
    }

    private fun currentChimeEnvironment(): ChimeAudioEnvironment = ChimeAudioEnvironment(
        audioMode = audioManager.mode,
        streamVolume = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1),
        maxVolume = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1),
    )

    private fun logActivationChime(cid: String, triggerSource: String, outcome: ActivationChimeOutcome) {
        val env = currentChimeEnvironment()
        val result = outcome.playback ?: ChimePlaybackResult(
            played = false,
            audioMode = env.audioMode,
            streamVolume = env.streamVolume,
            maxVolume = env.maxVolume,
            reason = outcome.skippedReason ?: "skipped",
            error = null,
        )
        val message = if (result.played) {
            "Chime al activar el micrófono"
        } else {
            "Chime de activación omitido o no reproducido"
        }
        logger.info(
            "AUDIO",
            "STT_START_CHIME",
            message,
            cid = cid,
            metrics = mapOf(
                "played" to if (result.played) 1.0 else 0.0,
                "durationMs" to result.durationMs.toDouble(),
                "sampleRate" to result.sampleRate.toDouble(),
                "pcmPeak" to result.pcmPeak,
                "pcmRms" to result.pcmRms,
                "minBufferBytes" to result.minBufferBytes.toDouble(),
                "bufferBytes" to result.bufferBytes.toDouble(),
                "bytesWritten" to result.bytesWritten.toDouble(),
                "headFinal" to result.headFinal.toDouble(),
                "audioMode" to result.audioMode.toDouble(),
                "streamVolume" to result.streamVolume.toDouble(),
                "maxVolume" to result.maxVolume.toDouble(),
                "chimeWaitMs" to outcome.chimeWaitMs.toDouble(),
                "postChimeGuardMs" to outcome.guardMs.toDouble(),
            ),
            labels = mapOf(
                "phase" to "listen_start",
                "triggerSource" to triggerSource,
                "trackState" to result.trackState,
                "usage" to result.usage,
                "contentType" to result.contentType,
                "reason" to result.reason,
                "error" to (result.error ?: "none"),
            ),
        )
    }

    private fun prepareWhisperAudio(
        capture: AudioSessionCoordinator.SpeechCaptureResult,
        cfg: com.copiloto.core.config.AudioDefaultsConfig,
    ): PreparedWhisperAudio = WhisperAudioPreprocessor.prepare(
        samples = capture.samples,
        hpfCutoffHz = cfg.hpfCutoffHz,
        noiseGateRms = cfg.whisperNoiseGateRms,
        noiseMaxGain = cfg.whisperNoiseMaxGain,
    )

    private fun captureAudioLabels(capture: AudioSessionCoordinator.SpeechCaptureResult): Map<String, String> = mapOf(
        "audioSource" to capture.audioSource,
        "audioMode" to capture.audioMode,
        "hpfEnabled" to capture.hpfEnabled.toString(),
        "nsActive" to capture.noiseSuppressorActive.toString(),
        "aecActive" to capture.echoCancelerActive.toString(),
    )

    private fun whisperAudioMetrics(
        prepared: PreparedWhisperAudio,
        capture: AudioSessionCoordinator.SpeechCaptureResult,
    ): Map<String, Double> = mapOf(
        "rmsDb" to prepared.rmsDb,
        "peak" to prepared.peak.toDouble(),
        "gainApplied" to prepared.gainApplied.toDouble(),
        "preRollMs" to capture.preRollMs.toDouble(),
        "postRollMs" to capture.postRollMs.toDouble(),
        "clippedSamples" to prepared.clippedSamples.toDouble(),
        "hpfEnabled" to if (prepared.hpfEnabled) 1.0 else 0.0,
        "hpfCutoffHz" to prepared.hpfCutoffHz,
        "nsActive" to if (capture.noiseSuppressorActive) 1.0 else 0.0,
        "aecActive" to if (capture.echoCancelerActive) 1.0 else 0.0,
    )

    private suspend fun transcribe(
        cid: String,
        samples: FloatArray,
        thermal: com.copiloto.core.ml.ThermalAction,
        audioMetrics: Map<String, Double> = emptyMap(),
        audioLabels: Map<String, String> = emptyMap(),
    ): AppResult<com.copiloto.core.ml.TranscriptionResult> {
        val resolution = when (val r = modelRuntime.resolveStt(preferredSttMode, thermal.sttModelTier)) {
            is AppResult.Failure -> return r
            is AppResult.Success -> r.value
        }
        updateStatus {
            copy(
                sttModelId = resolution.modelId,
                sttRequestedModelId = resolution.requestedModelId,
                sttFallback = resolution.fallback,
            )
        }
        val engine = when (val e = modelRuntime.stt(resolution)) {
            is AppResult.Failure -> return e
            is AppResult.Success -> e.value
        }
        sttAudioStore.store(samples, 16000)
        val aliases = aliasRepo.contactAliases().map { it.targetDisplay }
        val priorities = configRepo.appPriorities.value
        val apps = (priorities.youtubeTargets.map { it.displayName.takeIf { name -> name.contains("PipePipe") || name.contains("NewPipe") }.let { if (it == null) null else it.substringBefore(" ") } }.filterNotNull() +
            listOf("YouTube", "Waze", "Google Maps", "Brave", "WhatsApp")).distinct()
        val spec = configRepo.modelsCatalog.value.models[resolution.modelId]
        val configuredPrompt = spec?.initialPrompt?.takeIf { it.isNotBlank() }
        val prompt = InitialPromptBuilder.build(
            apps = apps,
            contacts = aliases.take(8),
            maxChars = 240,
            basePrompt = configuredPrompt,
        )
        val threadsUsed = thermal.whisperThreads.coerceIn(1, spec?.maxThreads ?: 8)
        val beam = spec?.beamSize ?: 1
        val plannedAudioCtx = WhisperDecodePlanner.resolveAudioCtx(
            sampleCount = samples.size,
            sampleRate = 16000,
            useDynamic = spec?.useDynamicAudioCtx ?: true,
            minAudioCtx = spec?.minAudioCtx ?: 256,
            maxAudioCtx = spec?.maxAudioCtx ?: 1500,
        )
        val result = engine.transcribe(
            samples = samples,
            sampleRate = 16000,
            language = spec?.language ?: "es",
            initialPrompt = prompt,
            threads = threadsUsed,
            temperature = 0.0f,
            noTimestamps = spec?.noTimestamps ?: true,
        )
        val audioMs = samples.size * 1000.0 / 16000.0
        val labels = mapOf(
            "modelId" to resolution.modelId,
            "requested" to resolution.requestedModelId,
            "fallback" to resolution.fallback.toString(),
            "preferredMode" to resolution.preferredMode,
            "thermalTier" to resolution.thermalTier,
            "beamSize" to beam.toString(),
            "audioCtx" to plannedAudioCtx.toString(),
        ) + audioLabels
        when (result) {
            is AppResult.Success -> {
                val text = result.value.text.trim()
                val sttMs = result.value.latencyMs.toDouble()
                val rtf = if (audioMs > 0.0) sttMs / audioMs else 0.0
                logger.info(
                    "STT",
                    "TRANSCRIBE_DONE",
                    "Transcripción completada",
                    cid = cid,
                    state = "TRANSCRIBING",
                    metrics = mapOf(
                        "ok" to 1.0,
                        "chars" to text.length.toDouble(),
                        "sttMs" to sttMs,
                        "audioMs" to audioMs,
                        "audioCtx" to result.value.audioCtx.toDouble(),
                        "threads" to threadsUsed.toDouble(),
                        "beamSize" to result.value.beamSize.toDouble(),
                        "rtf" to rtf,
                    ) + audioMetrics,
                    pii = mapOf("transcript" to text),
                    labels = labels + mapOf("audioCtx" to result.value.audioCtx.toString()),
                )
            }
            is AppResult.Failure -> {
                logger.warn(
                    "STT",
                    "TRANSCRIBE_DONE",
                    "Transcripción fallida: ${result.error.message}",
                    cid = cid,
                    state = "TRANSCRIBING",
                    metrics = mapOf(
                        "ok" to 0.0,
                        "sttMs" to 0.0,
                        "audioMs" to audioMs,
                        "audioCtx" to plannedAudioCtx.toDouble(),
                        "threads" to threadsUsed.toDouble(),
                        "beamSize" to beam.toDouble(),
                        "rtf" to 0.0,
                    ) + audioMetrics,
                    labels = labels,
                )
                logger.warn("STT", "FAILED", "Whisper falló: ${result.error.message}", cid = cid)
            }
        }
        return result
    }

    private suspend fun speak(cid: String, text: String) {
        if (text.isBlank()) return
        logger.info("TTS", "SPEAK", "Locución solicitada", cid = cid, metrics = mapOf("chars" to text.length.toDouble()), pii = mapOf("text" to text))
        updateStatus { copy(statusMessage = "Hablando…", logLine = "TTS") }
        val engine = when (val t = modelRuntime.tts()) {
            is AppResult.Failure -> {
                logger.warn("TTS", "UNAVAILABLE", "TTS no disponible: ${t.error.message}", cid = cid)
                withContext(Dispatchers.IO) { earconPlayer.play(EarconType.ERROR) }
                updateStatus { copy(lastError = t.error.message, logLine = "Sin TTS") }
                return
            }
            is AppResult.Success -> t.value
        }
        val speech = when (val s = engine.synthesize(text)) {
            is AppResult.Failure -> {
                logger.warn("TTS", "SYNTH_FAILED", "Piper falló: ${s.error.message}", cid = cid)
                withContext(Dispatchers.IO) { earconPlayer.play(EarconType.ERROR) }
                return
            }
            is AppResult.Success -> s.value
        }
        val audioMs = speech.samples.size * 1000L / speech.sampleRate.coerceAtLeast(1)
        val played = withContext(Dispatchers.IO) { pcmPlayer.play(speech.samples, speech.sampleRate) }
        if (played is AppResult.Failure) {
            logger.warn("TTS", "PLAY_FAILED", "No se pudo reproducir TTS: ${played.error.message}", cid = cid)
            return
        }
        logger.info(
            "TTS",
            "SPOKEN",
            "Locución reproducida",
            cid = cid,
            metrics = mapOf("synthMs" to speech.latencyMs.toDouble(), "audioMs" to audioMs.toDouble()),
        )
    }

    private fun recordStat(ruleId: String, transcript: String, cid: String) {
        val latencyMs = if (activationStartedNs > 0) (System.nanoTime() - activationStartedNs) / 1_000_000L else 0L
        val hash = logger.let { com.copiloto.core.common.PiiRedactor().hashPrefix(transcript, 16) }
        val now = System.currentTimeMillis()
        serviceScope.launch(Dispatchers.IO) {
            runCatching { commandStats.record(ruleId, hash, latencyMs, now) }
                .onFailure { logger.warn("DB", "STATS_FAILED", "No se pudo guardar estadística: ${it.message}", cid = cid) }
        }
        logger.info("EXEC", "LATENCY", "Latencia de extremo a extremo", cid = cid, metrics = mapOf("e2eMs" to latencyMs.toDouble()))
    }

    private fun friendlyError(error: AppError): String = when (error) {
        is AppError.Permission -> when (error.permission) {
            android.Manifest.permission.RECORD_AUDIO -> "Necesito permiso de micrófono"
            android.Manifest.permission.READ_CONTACTS -> "Necesito permiso para leer contactos"
            android.Manifest.permission.CALL_PHONE -> "Necesito permiso para llamar"
            else -> "Me falta un permiso: ${error.message}"
        }
        is AppError.NotFound, is AppError.Unsupported, is AppError.InvalidInput -> error.message
        is AppError.Model -> "Falta importar o cargar un modelo en Ajustes"
        is AppError.Audio -> "No pude acceder al audio"
        else -> "No pude completar la orden"
    }

    // ------------------------------------------------------------------- mute
    private fun mutedNow(): Boolean = muted || (mutedUntilMs > SystemClock.elapsedRealtime())

    private fun handleSilence(minutes: Int?): AppResult<String> {
        if (minutes == null) {
            muted = true
            mutedUntilMs = 0L
            muteResumeJob?.cancel()
            audioFocus.abandon()
            logger.info("SERVICE", "MUTED", "Silencio indefinido activado")
            return AppResult.Success("Silencio activado")
        }
        val until = SystemClock.elapsedRealtime() + minutes * 60_000L
        muted = false
        mutedUntilMs = until
        scheduleMuteResume(minutes * 60_000L)
        logger.info("SERVICE", "MUTED_TIMED", "Silencio temporizado", metrics = mapOf("minutes" to minutes.toDouble()))
        return AppResult.Success("Silencio durante $minutes minutos")
    }

    private fun scheduleMuteResume(delayMs: Long) {
        muteResumeJob?.cancel()
        muteResumeJob = serviceScope.launch {
            delay(delayMs)
            mutedUntilMs = 0L
            muted = false
            logger.info("SERVICE", "MUTE_EXPIRED", "Silencio temporal finalizado")
            if (stateMachine.current() == DrivingState.Armed) {
                ensureArmedCapture()
            }
            updateStatus { copy(muted = false) }
            refreshNotification()
        }
    }

    private fun unmuteInternal() {
        if (muted || mutedUntilMs > 0) {
            muted = false
            mutedUntilMs = 0L
            muteResumeJob?.cancel()
            muteResumeJob = null
            updateStatus { copy(muted = false) }
            if (stateMachine.current() == DrivingState.Armed) ensureArmedCapture()
            refreshNotification()
        }
    }

    private fun toggleMute() {
        if (mutedNow()) {
            unmuteInternal()
            if (stateMachine.current() == DrivingState.Idle) {
                manualArm = true
                armNow(triggerAfter = false)
            }
        } else {
            muted = true
            mutedUntilMs = 0L
            muteResumeJob?.cancel()
            muteResumeJob = null
            cancelActiveActivation("mute")
            audioSession.stopCapture()
            updateStatus { copy(muted = true, statusMessage = "Silenciado") }
            refreshNotification()
            logger.info("SERVICE", "MUTE_BUTTON", "Silenciado desde botón/notificación")
        }
    }

    // ------------------------------------------------------------------ calls
    @SuppressLint("NewApi")
    private fun registerCallModeListener() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val listener = AudioManager.OnModeChangedListener { mode -> handleAudioModeChanged(mode) }
                modeListener = listener
                audioManager.addOnModeChangedListener(Executor { it.run() }, listener)
            } catch (e: RuntimeException) {
                logger.warn("SERVICE", "CALL_MONITOR", "No se pudo registrar monitor de llamadas: ${e.message}")
            }
        }
    }

    private fun handleAudioModeChanged(mode: Int) {
        val inCall = isCallMode(mode)
        if (inCall == callModeActive) return
        callModeActive = inCall
        serviceScope.launch {
            if (inCall) {
                logger.info("SERVICE", "CALL_STARTED", "Llamada activa: captura en pausa")
                stateMachine.dispatch(DrivingEvent.CallStarted)
            } else {
                logger.info("SERVICE", "CALL_ENDED", "Llamada finalizada")
                stateMachine.dispatch(DrivingEvent.CallEnded)
            }
        }
    }

    private fun isCallMode(mode: Int): Boolean =
        mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION

    // ---------------------------------------------------------------- status
    private fun updateStatus(transform: DrivingStatus.() -> DrivingStatus) {
        statusHolder.update { it.transform() }
    }

    override fun onDestroy() {
        logger.info("SERVICE", "DESTROY", "Servicio destruido")
        unregisterUserPresentReceiver()
        clearPendingUnlock("service_destroy")
        releaseActivationWakeLock()
        serviceScope.cancel()
        sttAudioStore.clear()
        runCatching { audioSession.close() }
        runCatching { modelRuntime.releaseAll() }
        runCatching { audioFocus.abandon() }
        runCatching { bluetoothMonitor.close() }
        statusHolder.update {
            DrivingStatus(
                state = DrivingState.Idle,
                statusMessage = "En espera",
                triggerConfigured = false,
                pipelineId = OpenWakeWordPipeline.PIPELINE_ID,
            )
        }
        if (modeListener != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                @Suppress("UNCHECKED_CAST")
                audioManager.removeOnModeChangedListener(modeListener as AudioManager.OnModeChangedListener)
            } catch (_: RuntimeException) {
                // listener ya eliminado
            }
        }
        modeListener = null
        super.onDestroy()
    }

    companion object {
        const val ACTIVATION_WAKE_LOCK_TIMEOUT_MS = 20_000L

        private val ALLOWED_ACTIONS = setOf(
            ServiceContract.ACTION_ARM,
            ServiceContract.ACTION_DISARM,
            ServiceContract.ACTION_TRIGGER,
            ServiceContract.ACTION_TOGGLE_MUTE,
            ServiceContract.ACTION_CANCEL,
            ServiceContract.ACTION_NFC_TRIGGER,
            ServiceContract.ACTION_TILE_TOGGLE,
            ServiceContract.ACTION_COMPANION_ARM,
        )

        private fun actionCode(action: String): Double = when (action) {
            ServiceContract.ACTION_ARM -> 1.0
            ServiceContract.ACTION_DISARM -> 2.0
            ServiceContract.ACTION_TRIGGER -> 3.0
            ServiceContract.ACTION_TOGGLE_MUTE -> 4.0
            ServiceContract.ACTION_CANCEL -> 5.0
            ServiceContract.ACTION_NFC_TRIGGER -> 6.0
            ServiceContract.ACTION_TILE_TOGGLE -> 7.0
            ServiceContract.ACTION_COMPANION_ARM -> 8.0
            else -> 0.0
        }
    }
}
