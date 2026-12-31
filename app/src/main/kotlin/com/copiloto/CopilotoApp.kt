package com.copiloto

import android.app.Application
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.LogLevel
import com.copiloto.core.common.SessionTranscriptStore
import com.copiloto.core.config.ConfigRepository
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.ml.EffectiveSttModel
import com.copiloto.core.ml.ModelCatalogStatusChecker
import com.copiloto.core.ml.ModelInstallEvents
import com.copiloto.core.ml.ThermalGovernor
import com.copiloto.core.platform.NotificationPolicyState
import com.copiloto.core.platform.SettingsStore
import com.copiloto.di.appModule
import com.copiloto.feature.diagnostics.di.diagnosticsModule
import com.copiloto.feature.enrollment.di.enrollmentModule
import com.copiloto.feature.settings.di.settingsModule
import com.copiloto.notify.CopilotoNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.logger.Level

class CopilotoApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        CopilotoNotifications.createChannels(this)
        startKoin {
            androidLogger(Level.ERROR)
            androidContext(this@CopilotoApp)
            modules(
                appModule,
                enrollmentModule,
                settingsModule,
                diagnosticsModule,
            )
        }
        val koin = GlobalContext.get()
        val logger = koin.get<AppLogger>()
        val config = koin.get<ConfigRepository>()
        val settings = koin.get<SettingsStore>()
        val sessionTranscript = koin.get<SessionTranscriptStore>()
        val statusHolder = koin.get<DrivingStatusHolder>()
        val thermalGovernor = koin.get<ThermalGovernor>()
        val statusChecker = ModelCatalogStatusChecker(File(filesDir, "models"))
        NotificationPolicyState.logger = logger
        NotificationPolicyState.policy = config.notificationPolicy.value

        appScope.launch {
            settings.logLevel.collectLatest { name ->
                logger.setLevel(LogLevel.entries.firstOrNull { it.name == name } ?: LogLevel.INFO)
            }
        }
        appScope.launch {
            settings.saveTranscriptRam.collectLatest { sessionTranscript.setEnabled(it) }
        }
        appScope.launch {
            settings.extraBlockedPackages.collectLatest { NotificationPolicyState.extraBlockedPackages = it }
        }
        appScope.launch {
            config.notificationPolicy.collectLatest { NotificationPolicyState.policy = it }
        }
        appScope.launch {
            combine(
                settings.preferredSttMode,
                config.revision,
                ModelInstallEvents.revision,
                thermalGovernor.action,
            ) { mode, _, _, action -> mode to action.sttModelTier }
                .collectLatest { (mode, thermalTier) ->
                    val id = EffectiveSttModel.id(
                        catalog = config.modelsCatalog.value,
                        checker = statusChecker,
                        preferredMode = mode,
                        thermalTier = thermalTier,
                    )
                    statusHolder.update { current ->
                        if (current.effectiveSttModelId == id) current else current.copy(effectiveSttModelId = id)
                    }
                }
        }
    }
}
