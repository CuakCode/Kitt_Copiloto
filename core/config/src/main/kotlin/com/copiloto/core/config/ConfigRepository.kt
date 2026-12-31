package com.copiloto.core.config

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

enum class ConfigFile(
    val assetName: String,
    val fileName: String,
    val expectedSchemaVersion: Int,
) {
    APP_PRIORITIES("app_priorities.json", "app_priorities.json", 1),
    AUDIO_DEFAULTS("audio_defaults.json", "audio_defaults.json", 1),
    INTENT_GRAMMAR("intent_grammar.json", "intent_grammar.json", 1),
    PHONETIC_ALIASES("phonetic_aliases.json", "phonetic_aliases.json", 1),
    NOTIFICATION_POLICY("notification_policy.json", "notification_policy.json", 1),
    MODELS_CATALOG("models_catalog.json", "models_catalog.json", 2),
}

enum class ConfigSource { ASSET, OVERRIDE }

data class ConfigSnapshot<T>(
    val value: T,
    val source: ConfigSource,
)

interface ConfigAssetSource {
    fun read(name: String): String?
}

interface ConfigOverrideStore {
    fun read(fileName: String): String?
    fun write(fileName: String, content: String)
    fun delete(fileName: String)
    fun exists(fileName: String): Boolean
}

/** Almacén de sobrescrituras en `filesDir/config` con escritura atómica. */
class FileConfigOverrideStore(private val dir: File) : ConfigOverrideStore {
    override fun read(fileName: String): String? {
        val file = File(dir, fileName)
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    override fun write(fileName: String, content: String) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("No se pudo crear el directorio de configuración: ${dir.absolutePath}")
        }
        val target = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("No se pudo reemplazar ${target.absolutePath}")
            }
        }
    }

    override fun delete(fileName: String) {
        val file = File(dir, fileName)
        if (file.exists() && !file.delete()) {
            throw IllegalStateException("No se pudo eliminar ${file.absolutePath}")
        }
    }

    override fun exists(fileName: String): Boolean = File(dir, fileName).isFile
}

/**
 * Repositorio de configuración con carga en caliente.
 * Prioridad: `filesDir/config/<archivo>` (validado) -> asset empaquetado.
 * Si la sobrescritura falla la validación se registra WARN y se usa el asset.
 */
class ConfigRepository(
    private val assets: ConfigAssetSource,
    private val store: ConfigOverrideStore,
    private val logger: AppLogger,
) {
    private val _appPriorities = MutableStateFlow(load(ConfigFile.APP_PRIORITIES, AppPrioritiesConfig.serializer(), ConfigValidator::validateAppPriorities).value)
    val appPriorities: StateFlow<AppPrioritiesConfig> = _appPriorities.asStateFlow()

    private val _audioDefaults = MutableStateFlow(load(ConfigFile.AUDIO_DEFAULTS, AudioDefaultsConfig.serializer(), ConfigValidator::validateAudioDefaults).value)
    val audioDefaults: StateFlow<AudioDefaultsConfig> = _audioDefaults.asStateFlow()

    private val _intentGrammar = MutableStateFlow(load(ConfigFile.INTENT_GRAMMAR, IntentGrammarConfig.serializer(), ConfigValidator::validateIntentGrammar).value)
    val intentGrammar: StateFlow<IntentGrammarConfig> = _intentGrammar.asStateFlow()

    private val _phoneticAliases = MutableStateFlow(load(ConfigFile.PHONETIC_ALIASES, PhoneticAliasesConfig.serializer(), ConfigValidator::validatePhoneticAliases).value)
    val phoneticAliases: StateFlow<PhoneticAliasesConfig> = _phoneticAliases.asStateFlow()

    private val _notificationPolicy = MutableStateFlow(load(ConfigFile.NOTIFICATION_POLICY, NotificationPolicyConfig.serializer(), ConfigValidator::validateNotificationPolicy).value)
    val notificationPolicy: StateFlow<NotificationPolicyConfig> = _notificationPolicy.asStateFlow()

    private val _modelsCatalog = MutableStateFlow(load(ConfigFile.MODELS_CATALOG, ModelsCatalogConfig.serializer(), ConfigValidator::validateModelsCatalog).value)
    val modelsCatalog: StateFlow<ModelsCatalogConfig> = _modelsCatalog.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun importConfig(file: ConfigFile, content: String): AppResult<Unit> = when (file) {
        ConfigFile.APP_PRIORITIES -> applyImport(file, content, AppPrioritiesConfig.serializer(), ConfigValidator::validateAppPriorities) {
            _appPriorities.value = it
        }
        ConfigFile.AUDIO_DEFAULTS -> applyImport(file, content, AudioDefaultsConfig.serializer(), ConfigValidator::validateAudioDefaults) {
            _audioDefaults.value = it
        }
        ConfigFile.INTENT_GRAMMAR -> applyImport(file, content, IntentGrammarConfig.serializer(), ConfigValidator::validateIntentGrammar) {
            _intentGrammar.value = it
        }
        ConfigFile.PHONETIC_ALIASES -> applyImport(file, content, PhoneticAliasesConfig.serializer(), ConfigValidator::validatePhoneticAliases) {
            _phoneticAliases.value = it
        }
        ConfigFile.NOTIFICATION_POLICY -> applyImport(file, content, NotificationPolicyConfig.serializer(), ConfigValidator::validateNotificationPolicy) {
            _notificationPolicy.value = it
        }
        ConfigFile.MODELS_CATALOG -> applyImport(file, content, ModelsCatalogConfig.serializer(), ConfigValidator::validateModelsCatalog) {
            _modelsCatalog.value = it
        }
    }

    fun exportConfig(file: ConfigFile): AppResult<String> = when (file) {
        ConfigFile.APP_PRIORITIES -> AppResult.Success(json.encodeToString(AppPrioritiesConfig.serializer(), _appPriorities.value))
        ConfigFile.AUDIO_DEFAULTS -> AppResult.Success(json.encodeToString(AudioDefaultsConfig.serializer(), _audioDefaults.value))
        ConfigFile.INTENT_GRAMMAR -> AppResult.Success(json.encodeToString(IntentGrammarConfig.serializer(), _intentGrammar.value))
        ConfigFile.PHONETIC_ALIASES -> AppResult.Success(json.encodeToString(PhoneticAliasesConfig.serializer(), _phoneticAliases.value))
        ConfigFile.NOTIFICATION_POLICY -> AppResult.Success(json.encodeToString(NotificationPolicyConfig.serializer(), _notificationPolicy.value))
        ConfigFile.MODELS_CATALOG -> AppResult.Success(json.encodeToString(ModelsCatalogConfig.serializer(), _modelsCatalog.value))
    }

    fun resetToDefault(file: ConfigFile): AppResult<Unit> = try {
        store.delete(file.fileName)
        reload(file)
        logger.info("CONFIG", "CONFIG_RESET", "Configuración restablecida a fábrica")
        AppResult.Success(Unit)
    } catch (e: IllegalStateException) {
        AppResult.Failure(AppError.Config("No se pudo restablecer ${file.fileName}: ${e.message}", e))
    }

    fun reloadAll() {
        _appPriorities.value = load(ConfigFile.APP_PRIORITIES, AppPrioritiesConfig.serializer(), ConfigValidator::validateAppPriorities).value
        _audioDefaults.value = load(ConfigFile.AUDIO_DEFAULTS, AudioDefaultsConfig.serializer(), ConfigValidator::validateAudioDefaults).value
        _intentGrammar.value = load(ConfigFile.INTENT_GRAMMAR, IntentGrammarConfig.serializer(), ConfigValidator::validateIntentGrammar).value
        _phoneticAliases.value = load(ConfigFile.PHONETIC_ALIASES, PhoneticAliasesConfig.serializer(), ConfigValidator::validatePhoneticAliases).value
        _notificationPolicy.value = load(ConfigFile.NOTIFICATION_POLICY, NotificationPolicyConfig.serializer(), ConfigValidator::validateNotificationPolicy).value
        _modelsCatalog.value = load(ConfigFile.MODELS_CATALOG, ModelsCatalogConfig.serializer(), ConfigValidator::validateModelsCatalog).value
        _revision.value += 1
    }

    private fun reload(file: ConfigFile) {
        when (file) {
            ConfigFile.APP_PRIORITIES -> _appPriorities.value = load(file, AppPrioritiesConfig.serializer(), ConfigValidator::validateAppPriorities).value
            ConfigFile.AUDIO_DEFAULTS -> _audioDefaults.value = load(file, AudioDefaultsConfig.serializer(), ConfigValidator::validateAudioDefaults).value
            ConfigFile.INTENT_GRAMMAR -> _intentGrammar.value = load(file, IntentGrammarConfig.serializer(), ConfigValidator::validateIntentGrammar).value
            ConfigFile.PHONETIC_ALIASES -> _phoneticAliases.value = load(file, PhoneticAliasesConfig.serializer(), ConfigValidator::validatePhoneticAliases).value
            ConfigFile.NOTIFICATION_POLICY -> _notificationPolicy.value = load(file, NotificationPolicyConfig.serializer(), ConfigValidator::validateNotificationPolicy).value
            ConfigFile.MODELS_CATALOG -> _modelsCatalog.value = load(file, ModelsCatalogConfig.serializer(), ConfigValidator::validateModelsCatalog).value
        }
        _revision.value += 1
    }

    private fun <T> applyImport(
        file: ConfigFile,
        content: String,
        serializer: KSerializer<T>,
        validate: (T) -> List<String>,
        update: (T) -> Unit,
    ): AppResult<Unit> = when (val parsed = parseAndValidate(file, content, serializer, validate)) {
        is AppResult.Success -> {
            val writeError = runCatching { store.write(file.fileName, content) }.exceptionOrNull()
            if (writeError != null) {
                AppResult.Failure(AppError.Config("No se pudo guardar ${file.fileName}: ${writeError.message}", writeError))
            } else {
                update(parsed.value)
                _revision.value += 1
                logger.info("CONFIG", "CONFIG_IMPORT", "Configuración importada y aplicada en caliente: ${file.fileName}")
                AppResult.Success(Unit)
            }
        }
        is AppResult.Failure -> {
            logger.warn("CONFIG", "CONFIG_IMPORT_REJECTED", "Importación rechazada para ${file.fileName}: ${parsed.error.message}")
            parsed
        }
    }

    private fun <T> load(
        file: ConfigFile,
        serializer: KSerializer<T>,
        validate: (T) -> List<String>,
    ): ConfigSnapshot<T> {
        val overrideText = store.read(file.fileName)
        if (overrideText != null) {
            when (val parsed = parseAndValidate(file, overrideText, serializer, validate)) {
                is AppResult.Success -> {
                    logger.debug("CONFIG", "CONFIG_LOAD", "Cargada sobrescritura de usuario: ${file.fileName}", metrics = mapOf("source" to 1.0))
                    return ConfigSnapshot(parsed.value, ConfigSource.OVERRIDE)
                }
                is AppResult.Failure -> {
                    logger.warn(
                        "CONFIG",
                        "CONFIG_FALLBACK",
                        "Sobrescritura inválida para ${file.fileName}; se usa el asset de fábrica: ${parsed.error.message}",
                    )
                }
            }
        }
        val assetText = assets.read(file.assetName)
            ?: throw IllegalStateException("Asset de configuración ausente: ${file.assetName}")
        return when (val parsed = parseAndValidate(file, assetText, serializer, validate)) {
            is AppResult.Success -> {
                logger.debug("CONFIG", "CONFIG_LOAD", "Cargado asset de fábrica: ${file.fileName}", metrics = mapOf("source" to 0.0))
                ConfigSnapshot(parsed.value, ConfigSource.ASSET)
            }
            is AppResult.Failure -> {
                logger.error("CONFIG", "CONFIG_ASSET_INVALID", "Asset de fábrica inválido ${file.fileName}: ${parsed.error.message}")
                throw IllegalStateException("Asset de configuración inválido ${file.assetName}: ${parsed.error.message}")
            }
        }
    }

    private fun <T> parseAndValidate(
        file: ConfigFile,
        text: String,
        serializer: KSerializer<T>,
        validate: (T) -> List<String>,
    ): AppResult<T> {
        // Comprobación explícita de schemaVersion antes de decodificar: una copia antigua
        // (p. ej. models_catalog.json v1) se rechaza con un mensaje claro y se hace fallback.
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return AppResult.Failure(AppError.Config("JSON inválido: ${e.message?.lineSequence()?.firstOrNull() ?: "estructura incorrecta"}", e))
        } catch (e: IllegalArgumentException) {
            return AppResult.Failure(AppError.Config("JSON inválido: ${e.message}", e))
        }
        val declaredVersion = (root as? kotlinx.serialization.json.JsonObject)
            ?.get("schemaVersion")
            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }
        if (declaredVersion != file.expectedSchemaVersion) {
            return AppResult.Failure(
                AppError.Config(
                    "schemaVersion ${declaredVersion ?: "ausente"} no soportada para ${file.fileName}; se espera ${file.expectedSchemaVersion}",
                ),
            )
        }
        return try {
            val value = json.decodeFromString(serializer, text)
            val issues = validate(value)
            if (issues.isEmpty()) {
                AppResult.Success(value)
            } else {
                AppResult.Failure(AppError.Config(issues.joinToString("; ")))
            }
        } catch (e: SerializationException) {
            AppResult.Failure(AppError.Config("JSON inválido: ${e.message?.lineSequence()?.firstOrNull() ?: "estructura incorrecta"}", e))
        } catch (e: IllegalArgumentException) {
            AppResult.Failure(AppError.Config("JSON inválido: ${e.message}", e))
        }
    }

    companion object {
        val json: Json = Json {
            ignoreUnknownKeys = false
            isLenient = false
            encodeDefaults = true
            prettyPrint = true
            prettyPrintIndent = "  "
        }
    }
}
