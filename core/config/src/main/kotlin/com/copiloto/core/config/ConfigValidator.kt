package com.copiloto.core.config

/**
 * Validación estructural y de rangos de cada fichero de configuración.
 * Devuelve la lista de problemas encontrados; vacía significa válido.
 */
object ConfigValidator {

    const val SUPPORTED_SCHEMA_VERSION = 1
    const val MODELS_CATALOG_SCHEMA_VERSION = 2

    fun validateAppPriorities(config: AppPrioritiesConfig): List<String> = buildList {
        if (config.schemaVersion != SUPPORTED_SCHEMA_VERSION) add("schemaVersion no soportada: ${config.schemaVersion}")
        if (config.youtubeTargets.isEmpty()) add("youtubeTargets vacío")
        if (config.youtubeTargets.map { it.packageName }.toSet().size != config.youtubeTargets.size) {
            add("youtubeTargets contiene paquetes duplicados")
        }
        config.youtubeTargets.forEach { target ->
            if (target.packageName.isBlank()) add("youtubeTarget sin packageName")
            if (!target.searchUriTemplate.contains("{q}")) add("youtubeTarget ${target.packageName} sin {q}")
            if (target.searchAction.isBlank()) add("youtubeTarget ${target.packageName} sin searchAction")
        }
        if (!config.youtubeBrowserFallbackUrl.contains("{q}")) add("youtubeBrowserFallbackUrl sin {q}")
        if (config.navigationTargets.isEmpty()) add("navigationTargets vacío")
        if (config.navigationTargets.map { it.id }.toSet().size != config.navigationTargets.size) {
            add("navigationTargets contiene ids duplicados")
        }
        config.navigationTargets.forEach { target ->
            if (target.id.isBlank()) add("navigationTarget sin id")
            if (target.uriTemplates.isEmpty()) add("navigationTarget ${target.id} sin uriTemplates")
            if (target.uriTemplates.any { !it.contains("{q}") }) add("navigationTarget ${target.id} con plantilla sin {q}")
        }
        if (config.navigationTargets.none { it.id == config.defaultNavigationTargetId }) {
            add("defaultNavigationTargetId '${config.defaultNavigationTargetId}' no existe")
        }
        if (config.searchEngines.isEmpty()) add("searchEngines vacío")
        if (config.searchEngines[config.defaultSearchEngine] == null) {
            add("defaultSearchEngine '${config.defaultSearchEngine}' no existe en searchEngines")
        }
        config.searchEngines.forEach { (name, template) ->
            if (name.isBlank()) add("motor de búsqueda sin nombre")
            if (!template.contains("{q}")) add("motor de búsqueda '$name' sin {q}")
        }
        if (config.bravePackageName.isBlank()) add("bravePackageName vacío")
    }

    fun validateAudioDefaults(config: AudioDefaultsConfig): List<String> = buildList {
        if (config.schemaVersion != SUPPORTED_SCHEMA_VERSION) add("schemaVersion no soportada: ${config.schemaVersion}")
        if (config.sampleRate != 16000) add("sampleRate debe ser 16000 (pipeline PCM16 fijo)")
        if (config.frameMs !in 10..50) add("frameMs fuera de rango 10..50")
        if (config.hopMs !in 5..config.frameMs) add("hopMs fuera de rango 5..frameMs")
        if (config.ringBufferSeconds !in 0.5..10.0) add("ringBufferSeconds fuera de rango 0.5..10")
        if (config.snrThresholdDb !in 3.0..20.0) add("snrThresholdDb fuera de rango 3..20")
        if (config.snrNoiseFloorAlpha !in 0.001..0.5) add("snrNoiseFloorAlpha fuera de rango 0.001..0.5")
        if (config.cooldownMs !in 1000..10000) add("cooldownMs fuera de rango 1000..10000")
        if (config.noMatchCooldownMs !in 450..config.cooldownMs) add("noMatchCooldownMs fuera de rango 450..cooldownMs")
        if (config.disconnectGraceMs !in 0..300000) add("disconnectGraceMs fuera de rango 0..300000")
        if (config.beepDelayMs !in 0..1000) add("beepDelayMs fuera de rango 0..1000")
        if (config.postChimeGuardMs !in 0L..300L) add("postChimeGuardMs fuera de rango 0..300")
        if (config.vadSilenceMs !in 300..3000) add("vadSilenceMs fuera de rango 300..3000")
        if (config.maxListenMs !in 2000..15000) add("maxListenMs fuera de rango 2000..15000")
        if (config.vadMinSpeechMs !in 50..config.maxListenMs) add("vadMinSpeechMs fuera de rango")
        if (config.vadThreshold !in 0.0..1.0) add("vadThreshold fuera de rango 0..1")
        if (config.triggerThreshold !in 0.0..1.0) add("triggerThreshold fuera de rango 0..1")
        if (config.triggerMinConsecutiveWindows !in 1..10) add("triggerMinConsecutiveWindows fuera de rango 1..10")
        if (config.triggerStepMs !in 20..200) add("triggerStepMs fuera de rango 20..200")
        if (config.triggerStepSamples != config.sampleRate * config.triggerStepMs / 1000) {
            add("triggerStepSamples debe equivaler a triggerStepMs a 16 kHz (1280 para 80 ms)")
        }
        if (config.triggerContextSamples !in 0..config.sampleRate) add("triggerContextSamples fuera de rango")
        if (config.triggerFrames !in 8..128) add("triggerFrames fuera de rango 8..128")
        if (config.triggerWindowMs !in 10..1000) add("triggerWindowMs fuera de rango 10..1000")
        if (config.triggerHopMs !in 20..1000) add("triggerHopMs fuera de rango 20..1000")
        if (config.bandLowHz !in 50.0..7000.0) add("bandLowHz fuera de rango")
        if (config.bandHighHz <= config.bandLowHz || config.bandHighHz > config.sampleRate / 2.0) {
            add("bandHighHz debe ser > bandLowHz y <= Nyquist")
        }
        if (config.captureAudioSource !in setOf("VOICE_RECOGNITION", "MIC")) {
            add("captureAudioSource debe ser VOICE_RECOGNITION o MIC")
        }
        if (config.hpfCutoffHz !in 0.0..400.0) add("hpfCutoffHz fuera de rango 0..400")
        if (config.whisperNoiseGateRms !in 0.0f..0.1f) add("whisperNoiseGateRms fuera de rango 0..0.1")
        if (config.whisperNoiseMaxGain !in 1.0f..6.0f) add("whisperNoiseMaxGain fuera de rango 1..6")
        if (config.vadPreRollMs !in 0..1000) add("vadPreRollMs fuera de rango 0..1000")
        if (config.vadPostRollMs !in 0..1000) add("vadPostRollMs fuera de rango 0..1000")
        if (config.thermalProfiles.isEmpty()) add("thermalProfiles vacío")
        config.thermalProfiles.forEach { profile ->
            if (profile.name.isBlank()) add("thermalProfile sin nombre")
            if (profile.maxThermalStatus !in 0..6) add("thermalProfile ${profile.name} maxThermalStatus fuera de rango")
            if (profile.whisperThreads !in 1..8) add("thermalProfile ${profile.name} whisperThreads fuera de rango")
            if (profile.triggerHopMs !in 20..1000) add("thermalProfile ${profile.name} triggerHopMs fuera de rango")
            if (profile.sttModelTier !in setOf("FAST", "ACCURATE")) add("thermalProfile ${profile.name} sttModelTier inválido")
        }
    }

    fun validateIntentGrammar(config: IntentGrammarConfig): List<String> = buildList {
        if (config.schemaVersion != SUPPORTED_SCHEMA_VERSION) add("schemaVersion no soportada: ${config.schemaVersion}")
        if (config.language.isBlank()) add("language vacío")
        if (config.commands.isEmpty()) add("commands vacío")
        val ids = config.commands.map { it.id }
        if (ids.toSet().size != ids.size) add("ids de comando duplicados")
        config.commands.forEach { command ->
            if (command.id.isBlank()) add("comando sin id")
            if (command.patterns.isEmpty()) add("comando ${command.id} sin patrones")
            command.patterns.forEach { pattern ->
                try {
                    Regex(pattern)
                } catch (e: IllegalArgumentException) {
                    add("patrón inválido en ${command.id}: ${e.message}")
                }
            }
        }
        if (config.cancelWords.isEmpty()) add("cancelWords vacío")
        if (config.confirmWords.isEmpty()) add("confirmWords vacío")
        if (config.denyWords.isEmpty()) add("denyWords vacío")
    }

    fun validatePhoneticAliases(config: PhoneticAliasesConfig): List<String> = buildList {
        if (config.schemaVersion != SUPPORTED_SCHEMA_VERSION) add("schemaVersion no soportada: ${config.schemaVersion}")
        config.aliases.forEach { (from, to) ->
            if (from.isBlank()) add("alias con origen vacío")
            if (to.isBlank()) add("alias '$from' con destino vacío")
        }
    }

    fun validateNotificationPolicy(config: NotificationPolicyConfig): List<String> = buildList {
        if (config.schemaVersion != SUPPORTED_SCHEMA_VERSION) add("schemaVersion no soportada: ${config.schemaVersion}")
        if (config.whatsappPackages.isEmpty()) add("whatsappPackages vacío")
        if (config.messagePackages.isEmpty()) add("messagePackages vacío")
        if (config.maxBuffered !in 10..500) add("maxBuffered fuera de rango 10..500")
        if (config.maxMessagesPerRead !in 1..20) add("maxMessagesPerRead fuera de rango 1..20")
        if (config.groupSameSenderWindowMs !in 1000..3600000) add("groupSameSenderWindowMs fuera de rango")
        config.ignoredSystemRegexes.forEach { regex ->
            try {
                Regex(regex, RegexOption.IGNORE_CASE)
            } catch (e: IllegalArgumentException) {
                add("regex de sistema inválida '$regex': ${e.message}")
            }
        }
    }

    fun validateModelsCatalog(config: ModelsCatalogConfig): List<String> = buildList {
        if (config.schemaVersion != MODELS_CATALOG_SCHEMA_VERSION) {
            add("schemaVersion no soportada: ${config.schemaVersion} (se espera $MODELS_CATALOG_SCHEMA_VERSION)")
        }
        if (config.models.isEmpty()) add("models vacío")
        val profile = config.activeProfile
        val referenced = listOf(
            "melExtractor" to profile.melExtractor,
            "embeddingExtractor" to profile.embeddingExtractor,
            "vad" to profile.vad,
            "sttFast" to profile.sttFast,
            "sttAccurate" to profile.sttAccurate,
            "tts" to profile.tts,
        )
        referenced.forEach { (slot, id) ->
            val spec = config.models[id]
            if (spec == null) add("activeProfile.$slot referencia modelo inexistente '$id'")
        }
        val expectedKind = mapOf(
            "melExtractor" to ModelKind.MEL_SPECTROGRAM,
            "embeddingExtractor" to ModelKind.EMBEDDING,
            "vad" to ModelKind.VAD,
            "sttFast" to ModelKind.STT,
            "sttAccurate" to ModelKind.STT,
            "tts" to ModelKind.TTS,
        )
        referenced.forEach { (slot, id) ->
            val spec = config.models[id] ?: return@forEach
            val kind = expectedKind.getValue(slot)
            if (spec.kind != kind) add("activeProfile.$slot ('$id') debe ser de tipo $kind")
        }
        val melSpec = config.models[profile.melExtractor]
        val embeddingSpec = config.models[profile.embeddingExtractor]
        if (melSpec != null && embeddingSpec != null) {
            if (melSpec.numMels != embeddingSpec.numMels) add("melExtractor y embeddingExtractor deben coincidir en numMels")
            if (melSpec.pipelineId.isNullOrBlank() || melSpec.pipelineId != embeddingSpec.pipelineId) {
                add("melExtractor y embeddingExtractor deben compartir pipelineId")
            }
        }
        config.models.forEach { (id, spec) ->
            if (id.isBlank()) add("modelo sin id")
            if (spec.displayName.isBlank()) add("modelo '$id' sin displayName")
            if (spec.minBytes <= 0) add("modelo '$id' minBytes inválido")
            val dtype = spec.dtype
            when (spec.kind) {
                ModelKind.MEL_SPECTROGRAM -> {
                    if (spec.fileName.isNullOrBlank()) add("modelo '$id' sin fileName")
                    if (spec.sampleRate != 16000) add("modelo '$id' sampleRate debe ser 16000")
                    if ((spec.chunkSamples ?: 0) !in 160..4096) add("modelo '$id' chunkSamples inválido")
                    if ((spec.contextSamples ?: -1) !in 0..spec.sampleRate!!) add("modelo '$id' contextSamples inválido")
                    if ((spec.numMels ?: 0) !in 8..128) add("modelo '$id' numMels inválido")
                    if (spec.inputScale !in setOf("INT16_FLOAT", "FLOAT_MINUS1_1")) add("modelo '$id' inputScale debe ser INT16_FLOAT o FLOAT_MINUS1_1")
                    val transform = spec.melTransform
                    if (transform == null) {
                        add("modelo '$id' sin melTransform")
                    } else {
                        if (transform.scale !in 0.001..10.0) add("modelo '$id' melTransform.scale fuera de rango")
                        if (transform.offset !in -100.0..100.0) add("modelo '$id' melTransform.offset fuera de rango")
                    }
                    if (dtype !in setOf("FLOAT32", "INT8")) add("modelo '$id' dtype debe ser FLOAT32 o INT8")
                    if (spec.inputName.isNullOrBlank() || spec.outputName.isNullOrBlank()) add("modelo '$id' sin inputName/outputName")
                    if (spec.pipelineId.isNullOrBlank()) add("modelo '$id' sin pipelineId")
                }
                ModelKind.EMBEDDING -> {
                    if (spec.fileName.isNullOrBlank()) add("modelo '$id' sin fileName")
                    if (spec.sampleRate != null && spec.sampleRate != 16000) add("modelo '$id' sampleRate debe ser 16000")
                    if ((spec.frames ?: 0) !in 8..128) add("modelo '$id' frames inválido")
                    if ((spec.numMels ?: 0) !in 8..128) add("modelo '$id' numMels inválido")
                    if ((spec.embeddingDim ?: 0) !in 8..1024) add("modelo '$id' embeddingDim inválido")
                    if (dtype !in setOf("FLOAT32", "INT8")) add("modelo '$id' dtype debe ser FLOAT32 o INT8")
                    if (spec.layout !in setOf("NHWC", "NCHW")) add("modelo '$id' layout debe ser NHWC o NCHW")
                    if (spec.inputName.isNullOrBlank() || spec.outputName.isNullOrBlank()) add("modelo '$id' sin inputName/outputName")
                    if (spec.pipelineId.isNullOrBlank()) add("modelo '$id' sin pipelineId")
                    if (spec.pipelineId == "openwakeword_v1" && spec.layout != "NHWC") add("modelo '$id' openwakeword_v1 requiere layout NHWC")
                    val threshold = spec.defaultThreshold
                    if (threshold == null || threshold !in 0.0..1.0) add("modelo '$id' defaultThreshold inválido")
                    val minConsecutive = spec.minConsecutiveWindows
                    if (minConsecutive == null || minConsecutive !in 1..10) add("modelo '$id' minConsecutiveWindows inválido")
                }
                ModelKind.VAD -> {
                    if (spec.fileName.isNullOrBlank()) add("modelo '$id' sin fileName")
                    if (spec.inputName.isNullOrBlank() || spec.outputName.isNullOrBlank()) add("modelo '$id' sin inputName/outputName")
                    if (spec.sampleRate != 16000) add("modelo '$id' sampleRate debe ser 16000")
                    if ((spec.windowSamples ?: 0) !in 256..2048) add("modelo '$id' windowSamples inválido")
                    if (spec.threshold == null || spec.threshold !in 0.0..1.0) add("modelo '$id' threshold inválido")
                }
                ModelKind.STT -> {
                    if (spec.fileName.isNullOrBlank()) add("modelo '$id' sin fileName")
                    if (spec.format != "GGML") add("modelo '$id' format debe ser GGML")
                    if (spec.language.isNullOrBlank()) add("modelo '$id' sin language")
                    if (spec.temperature == null || spec.temperature !in 0.0..1.0) add("modelo '$id' temperature inválida")
                    spec.beamSize?.let { beam ->
                        if (beam !in 1..5) add("modelo '$id' beamSize inválido (1..5)")
                    }
                    val minCtx = spec.minAudioCtx
                    val maxCtx = spec.maxAudioCtx
                    if (minCtx != null && minCtx !in 128..1500) add("modelo '$id' minAudioCtx inválido (128..1500)")
                    if (maxCtx != null && maxCtx !in 128..1500) add("modelo '$id' maxAudioCtx inválido (128..1500)")
                    if (minCtx != null && maxCtx != null && minCtx > maxCtx) add("modelo '$id' minAudioCtx > maxAudioCtx")
                    spec.initialPrompt?.let { prompt ->
                        if (prompt.length > 300) add("modelo '$id' initialPrompt demasiado largo (máx. 300)")
                    }
                }
                ModelKind.TTS -> {
                    if (spec.directoryName.isNullOrBlank()) add("modelo '$id' sin directoryName")
                    if (spec.requiredFiles.isEmpty()) add("modelo '$id' sin requiredFiles")
                }
            }
        }
    }

    fun validate(file: ConfigFile, rawJson: String): List<String> = try {
        when (file) {
            ConfigFile.APP_PRIORITIES -> validateAppPriorities(ConfigRepository.json.decodeFromString(AppPrioritiesConfig.serializer(), rawJson))
            ConfigFile.AUDIO_DEFAULTS -> validateAudioDefaults(ConfigRepository.json.decodeFromString(AudioDefaultsConfig.serializer(), rawJson))
            ConfigFile.INTENT_GRAMMAR -> validateIntentGrammar(ConfigRepository.json.decodeFromString(IntentGrammarConfig.serializer(), rawJson))
            ConfigFile.PHONETIC_ALIASES -> validatePhoneticAliases(ConfigRepository.json.decodeFromString(PhoneticAliasesConfig.serializer(), rawJson))
            ConfigFile.NOTIFICATION_POLICY -> validateNotificationPolicy(ConfigRepository.json.decodeFromString(NotificationPolicyConfig.serializer(), rawJson))
            ConfigFile.MODELS_CATALOG -> validateModelsCatalog(ConfigRepository.json.decodeFromString(ModelsCatalogConfig.serializer(), rawJson))
        }
    } catch (e: kotlinx.serialization.SerializationException) {
        listOf("JSON inválido: ${e.message?.lineSequence()?.firstOrNull() ?: "formato incorrecto"}")
    } catch (e: IllegalArgumentException) {
        listOf("JSON inválido: ${e.message}")
    }

}
