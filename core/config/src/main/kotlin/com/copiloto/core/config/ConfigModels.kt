package com.copiloto.core.config

import kotlinx.serialization.Serializable

/** Identificador del pipeline de disparador basado en openWakeWord (melspectrogram + embedding). */
const val OPENWAKEWORD_PIPELINE_ID = "openwakeword_v1"

@Serializable
data class AppPrioritiesConfig(
    val schemaVersion: Int = 1,
    val youtubeTargets: List<YouTubeTarget> = emptyList(),
    val youtubeBrowserFallbackUrl: String = "",
    val browserPackages: List<String> = emptyList(),
    val navigationTargets: List<NavigationTarget> = emptyList(),
    val defaultNavigationTargetId: String = "defaultGps",
    val searchEngines: Map<String, String> = emptyMap(),
    val defaultSearchEngine: String = "brave",
    val bravePackageName: String = "com.brave.browser",
)

@Serializable
data class YouTubeTarget(
    val packageName: String,
    val displayName: String,
    val searchAction: String = "android.intent.action.SEARCH",
    val searchUriTemplate: String,
    val useSearchExtra: Boolean = true,
    val accessibilityAutoPlay: Boolean = false,
)

@Serializable
data class NavigationTarget(
    val id: String,
    val displayName: String,
    val packageNames: List<String> = emptyList(),
    val uriTemplates: List<String>,
)

@Serializable
data class AudioDefaultsConfig(
    val schemaVersion: Int = 1,
    val sampleRate: Int = 16000,
    val frameMs: Int = 30,
    val hopMs: Int = 10,
    val ringBufferSeconds: Double = 2.0,
    val snrThresholdDb: Double = 8.0,
    val snrNoiseFloorAlpha: Double = 0.02,
    val cooldownMs: Long = 3500,
    /** Espera tras el TTS de «No entendí la orden» antes de volver a ARMED (anti-eco). */
    val noMatchCooldownMs: Long = 550,
    val disconnectGraceMs: Long = 30000,
    val beepDelayMs: Long = 120,
    /** Margen tras el chime de activación antes de abrir el micrófono (0..300 ms). */
    val postChimeGuardMs: Long = 80,
    val vadSilenceMs: Long = 700,
    val vadMinSpeechMs: Long = 200,
    val maxListenMs: Long = 8000,
    val vadThreshold: Double = 0.5,
    val confirmWindowMs: Long = 3000,
    val duckingDelayMs: Long = 60,
    val triggerThreshold: Double = 0.86,
    val triggerMinConsecutiveWindows: Int = 2,
    /** Salto nativo del pipeline openWakeWord: 1280 muestras / 80 ms. */
    val triggerStepMs: Int = 80,
    val triggerStepSamples: Int = 1280,
    val triggerContextSamples: Int = 480,
    val triggerFrames: Int = 76,
    val triggerWindowMs: Int = 80,
    val triggerHopMs: Int = 80,
    /** Campos heredados del pipeline log-mel propio; no se aplican al espectrograma openWakeWord. */
    val bandLowHz: Double = 1800.0,
    val bandHighHz: Double = 5200.0,
    /** Fuente de AudioRecord para la captura de voz: VOICE_RECOGNITION (por defecto) o MIC. */
    val captureAudioSource: String = "VOICE_RECOGNITION",
    /** Filtro paso alto Butterworth de 2.º orden aplicado solo a la copia de Whisper (Hz; 0 lo desactiva). */
    val hpfCutoffHz: Double = 110.0,
    /** RMS (escala [-1,1]) por debajo del cual se limita la ganancia para no amplificar ruido de carretera. */
    val whisperNoiseGateRms: Float = 0.006f,
    /** Ganancia máxima aplicada cuando la señal está en la zona de ruido/suelo. */
    val whisperNoiseMaxGain: Float = 2.0f,
    /** Pre-roll (ms) previo al primer frame de voz conservado para Whisper. */
    val vadPreRollMs: Int = 400,
    /** Post-roll (ms) tras el final de voz conservado para Whisper. */
    val vadPostRollMs: Int = 450,
    val thermalProfiles: List<ThermalProfile> = emptyList(),
)

@Serializable
data class ThermalProfile(
    val name: String,
    val maxThermalStatus: Int,
    val sttModelTier: String = "FAST",
    val whisperThreads: Int = 2,
    val triggerHopMs: Int = 10,
    val pauseCapture: Boolean = false,
)

@Serializable
data class IntentGrammarConfig(
    val schemaVersion: Int = 1,
    val language: String = "es",
    val fillerWords: List<String> = emptyList(),
    val cancelWords: List<String> = emptyList(),
    val confirmWords: List<String> = emptyList(),
    val denyWords: List<String> = emptyList(),
    val numbers: Map<String, Int> = emptyMap(),
    val commands: List<CommandGrammarRule> = emptyList(),
    val shortcuts: Map<String, String> = emptyMap(),
)

@Serializable
data class CommandGrammarRule(
    val id: String,
    val patterns: List<String>,
)

@Serializable
data class PhoneticAliasesConfig(
    val schemaVersion: Int = 1,
    val aliases: Map<String, String> = emptyMap(),
    val appNames: Map<String, String> = emptyMap(),
)

@Serializable
data class NotificationPolicyConfig(
    val schemaVersion: Int = 1,
    val whatsappPackages: List<String> = emptyList(),
    val messagePackages: List<String> = emptyList(),
    val blockedPackages: List<String> = emptyList(),
    val ignoredSystemRegexes: List<String> = emptyList(),
    val ignoredCategories: List<String> = emptyList(),
    val ongoingFlagsIgnored: Boolean = true,
    val groupSameSenderWindowMs: Long = 120000,
    val maxBuffered: Int = 60,
    val maxMessagesPerRead: Int = 5,
)

@Serializable
enum class ModelKind {
    MEL_SPECTROGRAM,
    EMBEDDING,
    VAD,
    STT,
    TTS,
}

@Serializable
data class MelTransformSpec(
    val scale: Double = 0.1,
    val offset: Double = 2.0,
)

@Serializable
data class ModelSpec(
    val kind: ModelKind,
    val displayName: String,
    val fileName: String? = null,
    val directoryName: String? = null,
    val minBytes: Long = 1024,
    val featureType: String? = null,
    val sampleRate: Int? = null,
    val numMels: Int? = null,
    val windowSamples: Int? = null,
    val hopSamples: Int? = null,
    val frames: Int? = null,
    val embeddingDim: Int? = null,
    /** Número de muestras nuevas por paso del melspectrogram (1280 = 80 ms a 16 kHz). */
    val chunkSamples: Int? = null,
    /** Escala del PCM de entrada: INT16_FLOAT (valores -32768..32767) o FLOAT_MINUS1_1. */
    val inputScale: String? = null,
    /** Transformación aplicada a cada trama mel: x * scale + offset. */
    val melTransform: MelTransformSpec? = null,
    /** Tipo de tensor esperado: FLOAT32 o INT8. */
    val dtype: String? = null,
    /** Disposición de la ventana de embeddings: NHWC (openWakeWord) o NCHW. */
    val layout: String? = null,
    /** Identificador de pipeline que debe coincidir con las plantillas guardadas. */
    val pipelineId: String? = null,
    val inputName: String? = null,
    val outputName: String? = null,
    val defaultThreshold: Double? = null,
    val minConsecutiveWindows: Int? = null,
    val quantization: String? = null,
    val stateName: String? = null,
    val srName: String? = null,
    val outputStateName: String? = null,
    val contextSamples: Int? = null,
    val threshold: Double? = null,
    val format: String? = null,
    val language: String? = null,
    val temperature: Double? = null,
    val noTimestamps: Boolean? = null,
    val maxThreads: Int? = null,
    /** Estrategia de decodificación Whisper: 1 = greedy, 2..5 = beam search acotado. */
    val beamSize: Int? = null,
    /** Activa `audio_ctx` dinámico para no codificar siempre 30 s en órdenes cortas. */
    val useDynamicAudioCtx: Boolean? = null,
    /** Límites del `audio_ctx` dinámico (frames de encoder; 1500 = 30 s). */
    val minAudioCtx: Int? = null,
    val maxAudioCtx: Int? = null,
    /** Prompt inicial corto configurable para sesgar vocabulario (p. ej. "Pon en YouTube"). */
    val initialPrompt: String? = null,
    val requiredFiles: List<String> = emptyList(),
    val speakerId: Int? = null,
    val speed: Double? = null,
)

@Serializable
data class ActiveModelProfile(
    val melExtractor: String = "openwakeword_mel",
    val embeddingExtractor: String = "openwakeword_embedding",
    val vad: String = "silero_vad",
    val sttFast: String = "whisper_fast",
    val sttAccurate: String = "whisper_accurate",
    val tts: String = "piper_es",
)

@Serializable
data class ModelsCatalogConfig(
    val schemaVersion: Int = 2,
    val models: Map<String, ModelSpec> = emptyMap(),
    val activeProfile: ActiveModelProfile = ActiveModelProfile(),
)
