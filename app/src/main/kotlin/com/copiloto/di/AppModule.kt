package com.copiloto.di

import com.copiloto.core.audio.AudioFocusManager
import com.copiloto.core.audio.EarconPlayer
import com.copiloto.core.audio.MicRoutingManager
import com.copiloto.core.audio.PcmAudioPlayer
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.LogLevel
import com.copiloto.core.common.SessionSttAudioStore
import com.copiloto.core.common.SessionTranscriptStore
import com.copiloto.core.common.fold
import com.copiloto.core.config.AndroidConfigAssetSource
import com.copiloto.core.config.ConfigRepository
import com.copiloto.core.config.configOverrideStore
import com.copiloto.core.database.AliasRepository
import com.copiloto.core.database.CarProfileDao
import com.copiloto.core.database.CarProfileRepository
import com.copiloto.core.database.CommandStatDao
import com.copiloto.core.database.CommandStatsRepository
import com.copiloto.core.database.CopilotoDatabase
import com.copiloto.core.database.CopilotoDatabaseFactory
import com.copiloto.core.database.PhoneticAliasDao
import com.copiloto.core.database.TriggerDao
import com.copiloto.core.database.TriggerRepository
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.ml.ModelCatalogStatusChecker
import com.copiloto.core.ml.ModelImporter
import com.copiloto.core.ml.ThermalGovernor
import com.copiloto.core.mlnative.NativeLibraryLoader
import com.copiloto.core.platform.AndroidBondedDeviceProvider
import com.copiloto.core.platform.BluetoothMonitor
import com.copiloto.core.platform.BondedDeviceProvider
import com.copiloto.core.platform.CompanionDeviceHelper
import com.copiloto.core.platform.AndroidContactsLookup
import com.copiloto.core.platform.ContactResolver
import com.copiloto.core.platform.ContactsLookup
import com.copiloto.core.platform.DeviceStatusProvider
import com.copiloto.core.platform.IntentLauncher
import com.copiloto.core.platform.PermissionUtils
import com.copiloto.core.platform.SettingsStore
import com.copiloto.service.CopilotoAccessibilityService
import com.copiloto.service.ModelRuntime
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.module

val appModule = module {
    single(named("appScope")) { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    single {
        AppLogger(
            initialLevel = LogLevel.INFO,
            logDir = File(androidContext().filesDir, "logs"),
        ).also { NativeLibraryLoader.attachLogger(it) }
    }
    single { SessionTranscriptStore() }
    single { SessionSttAudioStore() }
    single {
        ConfigRepository(
            assets = AndroidConfigAssetSource(androidContext().assets),
            store = configOverrideStore(androidContext().filesDir),
            logger = get(),
        )
    }
    single { SettingsStore(androidContext(), get(named("appScope"))) }

    single<CopilotoDatabase> {
        CopilotoDatabaseFactory.create(androidContext()).fold(
            onSuccess = { it },
            onFailure = { error ->
                get<AppLogger>().error("DB", "OPEN_FAILED", "No se pudo abrir la base de datos: ${error.message}")
                throw IllegalStateException("Base de datos no disponible: ${error.message}", error.cause)
            },
        )
    }
    single<CarProfileDao> { get<CopilotoDatabase>().carProfileDao() }
    single<TriggerDao> { get<CopilotoDatabase>().triggerDao() }
    single<PhoneticAliasDao> { get<CopilotoDatabase>().phoneticAliasDao() }
    single<CommandStatDao> { get<CopilotoDatabase>().commandStatDao() }

    single { CarProfileRepository(get()) }
    single { TriggerRepository(get()) }
    single { AliasRepository(get()) }
    single { CommandStatsRepository(get()) }
    single { DrivingStatusHolder() }

    single { BluetoothMonitor(androidContext(), get()) }
    single<BondedDeviceProvider> { AndroidBondedDeviceProvider(androidContext()) }
    single { CompanionDeviceHelper(androidContext(), get()) }
    single { ContactResolver(androidContext(), get()) }
    single<ContactsLookup> { AndroidContactsLookup(androidContext()) }
    single { DeviceStatusProvider(androidContext()) }

    single { AudioFocusManager(androidContext(), get()) }
    single { EarconPlayer(16000) }
    single { MicRoutingManager(androidContext(), get()) }
    single { PcmAudioPlayer() }

    single { ThermalGovernor(androidContext(), { get<ConfigRepository>().audioDefaults.value }, get()) }

    single {
        val modelsRoot = File(androidContext().filesDir, "models")
        ModelImporter(modelsRoot, get())
    }
    single { ModelCatalogStatusChecker(File(androidContext().filesDir, "models")) }
    single {
        ModelRuntime(
            modelsRoot = File(androidContext().filesDir, "models"),
            catalogProvider = { get<ConfigRepository>().modelsCatalog.value },
            logger = get(),
        )
    }

    single {
        IntentLauncher(
            context = androidContext(),
            logger = get(),
            prioritiesProvider = { get<ConfigRepository>().appPriorities.value },
            accessibilityEnabledProvider = {
                PermissionUtils.isAccessibilityServiceEnabled(androidContext(), CopilotoAccessibilityService::class.java)
            },
        )
    }
}
