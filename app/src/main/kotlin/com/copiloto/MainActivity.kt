package com.copiloto

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.SessionTranscriptStore
import com.copiloto.core.designsystem.AppPalette
import com.copiloto.core.designsystem.KittTheme
import com.copiloto.core.domain.DrivingState
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.platform.PermissionUtils
import com.copiloto.core.platform.ServiceContract
import com.copiloto.core.platform.SettingsStore
import com.copiloto.feature.diagnostics.DiagnosticsScreen
import com.copiloto.feature.diagnostics.DiagnosticsViewModel
import com.copiloto.feature.driving.DrivingScreen
import com.copiloto.feature.driving.VoiceCommandsReadiness
import com.copiloto.feature.driving.VoiceCommandsScreen
import com.copiloto.feature.enrollment.EnrollmentScreen
import com.copiloto.feature.enrollment.EnrollmentViewModel
import com.copiloto.feature.settings.SettingsScreen
import com.copiloto.feature.settings.SettingsViewModel
import com.copiloto.service.CopilotoAccessibilityService
import com.copiloto.service.ServiceStartGate
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Serializable
data object DrivingRoute : NavKey

@Serializable
data object CommandsRoute : NavKey

@Serializable
data object EnrollmentRoute : NavKey

@Serializable
data object SettingsRoute : NavKey

@Serializable
data object DiagnosticsRoute : NavKey

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        setContent {
            val settingsStore: SettingsStore = koinInject()
            val paletteId by settingsStore.palette.collectAsStateWithLifecycle(initialValue = AppPalette.DEFAULT.id)
            val palette = AppPalette.fromId(paletteId)
            LaunchedEffect(palette.isLight) {
                val barStyle = if (palette.isLight) {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }
            KittTheme(palette) {
                CopilotoNavHost()
            }
        }
    }
}

@Composable
private fun CopilotoNavHost() {
    val backStack = rememberNavBackStack(DrivingRoute)
    val context = androidx.compose.ui.platform.LocalContext.current
    val statusHolder: DrivingStatusHolder = koinInject()
    val sessionTranscript: SessionTranscriptStore = koinInject()
    val logger: AppLogger = koinInject()
    val status by statusHolder.status.collectAsStateWithLifecycle()
    val transcript by sessionTranscript.lastTranscript.collectAsStateWithLifecycle()
    val transcriptEnabled by sessionTranscript.enabled.collectAsStateWithLifecycle()

    NavDisplay(
        backStack = backStack,
        onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        entryProvider = entryProvider {
            entry<DrivingRoute> {
                DrivingScreen(
                    status = status,
                    transcript = transcript,
                    transcriptEnabled = transcriptEnabled,
                    onMicClick = { handleMicClick(context, status.state, logger) },
                    onMuteClick = { ServiceStartGate.start(context, ServiceContract.ACTION_TOGGLE_MUTE, logger) },
                    onStopClick = { ServiceStartGate.start(context, ServiceContract.ACTION_DISARM, logger) },
                    onStartClick = { ServiceStartGate.start(context, ServiceContract.ACTION_ARM, logger) },
                    onEnrollmentClick = { backStack.add(EnrollmentRoute) },
                    onSettingsClick = { backStack.add(SettingsRoute) },
                    onDiagnosticsClick = { backStack.add(DiagnosticsRoute) },
                    onCommandsClick = { backStack.add(CommandsRoute) },
                )
            }
            entry<CommandsRoute> {
                val readiness = rememberVoiceCommandsReadiness(status.triggerConfigured)
                VoiceCommandsScreen(
                    readiness = readiness,
                    onOpenSettings = { backStack.add(SettingsRoute) },
                    onOpenEnrollment = { backStack.add(EnrollmentRoute) },
                    onBack = { backStack.removeLastOrNull() },
                )
            }
            entry<EnrollmentRoute> {
                val viewModel: EnrollmentViewModel = koinViewModel()
                EnrollmentScreen(viewModel = viewModel, onBack = { backStack.removeLastOrNull() })
            }
            entry<SettingsRoute> {
                val viewModel: SettingsViewModel = koinViewModel()
                SettingsScreen(viewModel = viewModel, onBack = { backStack.removeLastOrNull() })
            }
            entry<DiagnosticsRoute> {
                val viewModel: DiagnosticsViewModel = koinViewModel()
                DiagnosticsScreen(viewModel = viewModel, onBack = { backStack.removeLastOrNull() })
            }
        },
    )
}

@Composable
private fun rememberVoiceCommandsReadiness(triggerConfigured: Boolean): VoiceCommandsReadiness {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return remember(refreshTick, triggerConfigured) {
        VoiceCommandsReadiness(
            triggerConfigured = triggerConfigured,
            notificationsAccess = PermissionUtils.isNotificationListenerEnabled(context),
            readContacts = PermissionUtils.hasReadContacts(context),
            callPhone = PermissionUtils.hasCallPhone(context),
            accessibility = PermissionUtils.isAccessibilityServiceEnabled(context, CopilotoAccessibilityService::class.java),
        )
    }
}

private fun handleMicClick(context: Context, state: DrivingState, logger: AppLogger) {
    val action = when (state) {
        DrivingState.Idle, DrivingState.Armed, is DrivingState.Error -> ServiceContract.ACTION_TRIGGER
        DrivingState.Beep, DrivingState.Listening, DrivingState.Transcribing, DrivingState.Confirming, DrivingState.Acting ->
            ServiceContract.ACTION_CANCEL
        is DrivingState.Cooldown, is DrivingState.PausedThermal, DrivingState.PausedCall -> return
    }
    ServiceStartGate.start(context, action, logger)
}
