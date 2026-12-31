package com.copiloto.feature.settings

import android.Manifest
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.view.ViewGroup
import android.widget.ImageView
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.copiloto.core.audio.ChimeAudioEnvironment
import com.copiloto.core.audio.ConfirmationTonePlayer
import com.copiloto.core.config.ConfigFile
import com.copiloto.core.designsystem.AppPalette
import com.copiloto.core.designsystem.LocalAppPalette
import com.copiloto.core.designsystem.ResponsiveGroup
import com.copiloto.core.designsystem.ResponsiveOptionFlow
import com.copiloto.core.designsystem.ResponsiveOptionGrid
import com.copiloto.core.designsystem.ResponsiveScreenHeader
import com.copiloto.core.database.CarProfileEntity
import com.copiloto.core.platform.AudioMode
import com.copiloto.core.platform.PermissionUtils
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel

private val Bg: Color @Composable get() = MaterialTheme.colorScheme.background
private val Card: Color @Composable get() = MaterialTheme.colorScheme.surface
private val Line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
private val Accent: Color @Composable get() = MaterialTheme.colorScheme.primary
private val Warn: Color @Composable get() = LocalAppPalette.current.warning
private val Danger: Color @Composable get() = MaterialTheme.colorScheme.error
private val Muted: Color @Composable get() = LocalAppPalette.current.muted
private val OnSurface: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val OnPrimary: Color @Composable get() = MaterialTheme.colorScheme.onPrimary
private val OnSurfaceVariant: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
private val SurfaceVariant: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant
private val SurfaceAlt: Color @Composable get() = LocalAppPalette.current.surfaceAlt
private val SuccessPanel: Color @Composable get() = LocalAppPalette.current.success.copy(alpha = 0.14f)
private val WarningPanel: Color @Composable get() = LocalAppPalette.current.warning.copy(alpha = 0.14f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val aliasViewModel: AliasAutocompleteViewModel = koinViewModel()
    val aliasState by aliasViewModel.state.collectAsStateWithLifecycle()
    val bluetoothPickerViewModel: BluetoothDevicePickerViewModel = koinViewModel()
    val bluetoothPickerState by bluetoothPickerViewModel.state.collectAsStateWithLifecycle()
    val notificationAppsViewModel: NotificationAppsViewModel = koinViewModel()
    val notificationAppsState by notificationAppsViewModel.state.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? Activity

    var modelSha by remember { mutableStateOf("") }
    var pendingModelId by remember { mutableStateOf<String?>(null) }
    var exportContent by remember { mutableStateOf<String?>(null) }
    var pendingImportFile by remember { mutableStateOf<ConfigFile?>(null) }
    var configFile by remember { mutableStateOf(ConfigFile.APP_PRIORITIES) }

    var carName by remember { mutableStateOf("") }
    var carMac by remember { mutableStateOf("") }
    var carMic by remember { mutableStateOf("") }
    var searxng by remember(state.searxngTemplate) { mutableStateOf(state.searxngTemplate) }
    var chimeStatus by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refreshSystemStatus()
    }
    val contactsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        aliasViewModel.onContactsPermissionUpdated(granted)
        viewModel.refreshSystemStatus()
    }
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) bluetoothPickerViewModel.loadBondedDevices() else bluetoothPickerViewModel.onPermissionDenied()
        viewModel.refreshSystemStatus()
    }
    val openModelLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = pendingModelId
        if (id != null && uri != null) viewModel.importSingleModel(id, uri, modelSha)
        pendingModelId = null
    }
    val openTreeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        viewModel.onPiperTreeResult(uri, modelSha)
    }
    val importConfigLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val file = pendingImportFile
        if (file != null && uri != null) viewModel.importConfigFromUri(file, uri)
        pendingImportFile = null
    }
    val exportConfigLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val content = exportContent
        if (uri != null && content != null) viewModel.writeTextToUri(uri, content)
        exportContent = null
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemStatus()
                viewModel.refreshModels()
                viewModel.refreshCdm()
                aliasViewModel.refreshContactsPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        viewModel.refreshSystemStatus()
        aliasViewModel.refreshContactsPermission()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Bg),
    ) {
        ResponsiveScreenHeader(
            title = "Ajustes",
            onBack = onBack,
            trailing = {
                if (state.busy) {
                    Text(
                        "procesando…",
                        color = Accent,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            },
        )

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.message?.let { message ->
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SuccessPanel)
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(message, color = Accent, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        SmallButton("OK", onClick = { viewModel.clearMessage() })
                    }
                }
            }

            item {
                Section("Apariencia / Paleta de colores") {
                    Text(
                        "El cambio se aplica al instante en toda la app. OLED actual conserva la paleta original.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AppPalette.entries.forEach { palette ->
                            val selected = AppPalette.fromId(state.palette) == palette
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) Accent.copy(alpha = 0.14f) else SurfaceVariant)
                                    .border(1.dp, if (selected) Accent else Line, RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Button) { viewModel.setPalette(palette.id) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.background)
                                        .border(1.dp, palette.outline, RoundedCornerShape(8.dp))
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(palette.surface))
                                    Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(palette.primary))
                                    Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(palette.error))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(palette.displayName, color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "fondo #${"%06X".format(palette.backgroundArgb and 0xFFFFFF)} · acento #${"%06X".format(palette.primaryArgb and 0xFFFFFF)}",
                                        color = Muted,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                if (selected) Text("✓", color = Accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            item {
                Section("Permisos y arranque en segundo plano") {
                    PermissionRow("Micrófono (RECORD_AUDIO)", state.permissions.recordAudio)
                    PermissionRow("Contactos (READ_CONTACTS)", state.permissions.contacts)
                    PermissionRow("Llamadas (CALL_PHONE)", state.permissions.callPhone)
                    PermissionRow("Notificaciones (POST_NOTIFICATIONS)", state.permissions.notifications)
                    PermissionRow("Bluetooth (BLUETOOTH_CONNECT)", state.permissions.bluetooth)
                    PermissionRow("Acceso a notificaciones", state.permissions.notificationListener)
                    PermissionRow("Aparecer sobre otras apps (lanzar apps en 2.º plano)", state.permissions.overlay)
                    PermissionRow("Batería sin restricciones", state.permissions.batteryUnrestricted)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ActionButton("SOLICITAR PERMISOS", onClick = {
                            val perms = ArrayList<String>()
                            perms.add(Manifest.permission.RECORD_AUDIO)
                            perms.add(Manifest.permission.CALL_PHONE)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                            permissionLauncher.launch(perms.toTypedArray())
                        })
                        ActionButton("ACCESO NOTIFICACIONES", onClick = {
                            openSettings(context, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        })
                        ActionButton("BATERÍA", onClick = {
                            openSettings(context, Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        })
                        ActionButton("SOBRE OTRAS APPS", onClick = {
                            openSettings(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                        })
                        ActionButton("BLUETOOTH", onClick = {
                            openSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)
                        })
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Android 14-16 puede bloquear el arranque en segundo plano del micrófono: usa el tile de Ajustes rápidos, una etiqueta NFC, la vinculación CompanionDeviceManager o toca la notificación de respaldo.",
                        color = Muted,
                        fontSize = 11.sp,
                    )
                }
            }

            item {
                Section("Seguridad vial y privacidad") {
                    ToggleRow(
                        title = "Modo pasajero",
                        subtitle = "Antes de leer un mensaje pregunta «Nuevo mensaje de [remitente], ¿lo leo?»",
                        checked = state.passengerMode,
                        onCheckedChange = { viewModel.setPassengerMode(it) },
                    )
                    ToggleRow(
                        title = "Confirmación explícita de llamadas",
                        subtitle = "Si está activo pide «sí» para llamar; si no, anuncia 3 segundos y permite cancelar con la voz o el botón",
                        checked = state.explicitCallConfirmation,
                        onCheckedChange = { viewModel.setExplicitCallConfirmation(it) },
                    )
                    ToggleRow(
                        title = "Guardar texto transcrito en RAM (solo sesión actual)",
                        subtitle = "Desactivado por defecto. Nunca se escribe a disco ni a logs; se borra al desarmar",
                        checked = state.saveTranscriptRam,
                        onCheckedChange = { viewModel.setSaveTranscriptRam(it) },
                    )
                }
            }

            item {
                Section("Audio y ruido de coche") {
                    Text("Modo de audio (ruido de coche)", color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Se aplica en caliente al iniciar la captura de la orden. El disparador openWakeWord sigue recibiendo PCM crudo sin estos filtros.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    ToggleRow(
                        title = "Sonido al activar el micrófono",
                        subtitle = "Chime doble al activar por voz o botón Mic, antes de abrir el micrófono; se omite en llamadas o si cancelas.",
                        checked = state.transcribeChime,
                        onCheckedChange = { viewModel.setTranscribeChime(it) },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        SmallButton("PROBAR", onClick = {
                            chimeStatus = "Probando chime…"
                            coroutineScope.launch {
                                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                                val env = ChimeAudioEnvironment(
                                    audioMode = audioManager.mode,
                                    streamVolume = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1),
                                    maxVolume = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1),
                                )
                                val result = withContext(Dispatchers.IO) {
                                    ConfirmationTonePlayer(audioEnvironmentProvider = { env }).playDetailed()
                                }
                                chimeStatus = when {
                                    result.played && result.streamVolume == 0 ->
                                        "Chime sin volumen (0/${result.maxVolume}) · ${result.reason}"
                                    result.played ->
                                        "Chime enviado (vol ${result.streamVolume}/${result.maxVolume}, ok)"
                                    else ->
                                        "Chime falló: ${result.reason} · vol ${result.streamVolume}/${result.maxVolume}" +
                                            (result.error?.let { " · $it" } ?: "")
                                }
                            }
                        })
                    }
                    chimeStatus?.let { status ->
                        Text(
                            text = status,
                            color = Muted,
                            fontSize = 11.sp,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    val audioModes = listOf(
                        AudioMode.STANDARD to "Estándar",
                        AudioMode.CAR_NOISE to "Coche",
                        AudioMode.SPEAKER_MUSIC to "Altavoz/Música",
                    )
                    ResponsiveOptionFlow(
                        group = ResponsiveGroup.OPTION_MODES,
                        itemCount = audioModes.size,
                    ) { index ->
                        val (mode, label) = audioModes[index]
                        SmallChip(
                            text = label,
                            selected = state.audioMode == mode.id,
                            onClick = { viewModel.setAudioMode(mode.id) },
                        )
                    }
                    val selectedAudioMode = audioModes.firstOrNull { it.first.id == state.audioMode }?.first
                    if (selectedAudioMode != null) {
                        Text(
                            selectedAudioMode.description + " HPF Butterworth 110 Hz configurable en audio_defaults.json.",
                            color = Muted,
                            fontSize = 11.sp,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
            }

            item {
                Section("Coches Bluetooth (lista blanca)") {
                    if (state.carProfiles.isEmpty()) {
                        Text("Aún no hay coches autorizados. Añade la MAC de tu coche o vincúlalo con CompanionDeviceManager.", color = Muted, fontSize = 12.sp)
                    }
                    state.carProfiles.forEach { car ->
                        CarRow(
                            car = car,
                            linked = state.associatedCdm.contains(car.macAddress.uppercase(Locale.ROOT)),
                            onToggle = { viewModel.toggleCar(car) },
                            onLess = { viewModel.changeSensitivity(car, -0.05) },
                            onMore = { viewModel.changeSensitivity(car, +0.05) },
                            onDelete = { viewModel.deleteCar(car.id) },
                            onAssociate = { viewModel.associateCdm(activity, car.macAddress) },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LabeledField("Nombre del coche", carName, { carName = it })
                    LabeledField("MAC (AA:BB:CC:DD:EE:FF)", carMac, { carMac = it })
                    Text(
                        "Solo se leen los dispositivos Bluetooth ya emparejados en este móvil para seleccionar su MAC localmente.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        ActionButton(
                            "ELEGIR DISPOSITIVO VINCULADO",
                            onClick = {
                                val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    Manifest.permission.BLUETOOTH_CONNECT
                                } else {
                                    Manifest.permission.BLUETOOTH
                                }
                                if (PermissionUtils.hasBluetoothConnect(context)) {
                                    bluetoothPickerViewModel.loadBondedDevices()
                                } else {
                                    bluetoothPermissionLauncher.launch(permission)
                                }
                            },
                        )
                    }
                    if (bluetoothPickerState.visible) {
                        Spacer(Modifier.height(4.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(SurfaceVariant)
                                .border(1.dp, Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
                        ) {
                            if (bluetoothPickerState.loading) {
                                Text(
                                    "Leyendo dispositivos vinculados…",
                                    color = Accent,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                            bluetoothPickerState.devices.forEach { device ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(role = Role.Button) {
                                            carMac = device.address
                                            if (carName.isBlank()) carName = device.displayName
                                            bluetoothPickerViewModel.onDeviceSelected(device)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(device.displayName, color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        Text(device.address, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    }
                                    Text(
                                        device.kindLabel,
                                        color = if (device.isAudio) Accent else Muted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Line))
                            }
                        }
                    }
                    bluetoothPickerState.message?.let { message ->
                        Text(
                            message,
                            color = Warn,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    bluetoothPickerState.selectedMac?.let { selectedMac ->
                        Text(
                            "Dispositivo seleccionado: ${bluetoothPickerState.selectedName ?: "sin nombre"} · $selectedMac",
                            color = Accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    LabeledField("Micrófono preferido (id o nombre, opcional)", carMic, { carMic = it })
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ActionButton("AÑADIR COCHE", onClick = {
                            viewModel.addCar(carName, carMac, carMic)
                            if (carName.isNotBlank() && carMac.isNotBlank()) {
                                carName = ""
                                carMac = ""
                                carMic = ""
                                bluetoothPickerViewModel.clearSelection()
                            }
                        })
                        ActionButton("VINCULAR CDM", onClick = { viewModel.associateCdm(activity, carMac) })
                    }
                    if (state.associatedCdm.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Asociados CDM: ${state.associatedCdm.joinToString(", ")}", color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            item {
                Section("Modelos (importar por SAF, sin descargas)") {
                    Text(
                        "Los modelos nunca se descargan ni se empaquetan en el APK. Se copian desde almacenamiento local a filesDir/models y se validan (tamaño, cabecera, dtype/forma de tensores, sesión ONNX y SHA-256 opcional).",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (state.pipelineReady) SuccessPanel else WarningPanel)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = if (state.pipelineReady) "Pipeline openWakeWord listo" else "Pipeline openWakeWord incompleto",
                            color = if (state.pipelineReady) Accent else Warn,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = state.pipelineStatus,
                            color = if (state.pipelineReady) Accent else Warn,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        if (!state.pipelineReady) {
                            Spacer(Modifier.height(4.dp))
                            Text("Faltan ranuras:", color = Warn, fontSize = 11.sp)
                            state.pipelineMissing.forEach { slot -> Text("• $slot", color = Warn, fontSize = 11.sp) }
                        }
                        Text(
                            "Optimizado para palabras o frases cortas (p. ej., «copiloto», «piloto», «hola coche»). Importa melspectrogram.onnx en la ranura Melspectrogram y embedding_model.onnx en la ranura Embedding; si los intercambias, la validación los rechaza.",
                            color = Muted,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Modelo Whisper (STT) preferido", color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    val sttModes = listOf(
                        "AUTO" to "Automático",
                        "FAST" to "Rápido",
                        "ACCURATE" to "Preciso",
                    )
                    ResponsiveOptionFlow(
                        group = ResponsiveGroup.OPTION_MODES,
                        itemCount = sttModes.size,
                    ) { index ->
                        val (mode, label) = sttModes[index]
                        SmallChip(
                            text = label,
                            selected = state.preferredSttMode == mode,
                            onClick = { viewModel.setPreferredSttMode(mode) },
                        )
                    }
                    Text(
                        text = state.sttSummary,
                        color = when {
                            state.sttSummary.startsWith("Sin modelo") -> Danger
                            state.sttFallback -> Warn
                            else -> Accent
                        },
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        softWrap = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    state.lastSttSummary?.let { last ->
                        Text(
                            text = last,
                            color = Muted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            softWrap = true,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LabeledField(
                        "SHA-256 esperado (opcional; en CARPETA se ignora con aviso)",
                        modelSha,
                        { modelSha = it.filter { ch -> ch.isLetterOrDigit() } },
                    )
                    state.models.forEach { model ->
                        val importingThis = state.importingModelId == model.id
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = model.displayName,
                                color = OnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                softWrap = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = if (model.installed) "● INSTALADO" else "● PENDIENTE",
                                    color = if (model.installed) Accent else Warn,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    text = "${model.id} · ${model.kind}",
                                    color = Muted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = model.detail,
                                    color = if (model.installed) Accent else Warn,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    softWrap = true,
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SmallButton(
                                    text = when {
                                        importingThis -> "IMPORTANDO…"
                                        model.kind == "TTS" -> "CARPETA"
                                        else -> "IMPORTAR"
                                    },
                                    enabled = state.importingModelId == null,
                                    onClick = {
                                        if (model.kind == "TTS") {
                                            viewModel.onPiperPickerStart()
                                            openTreeLauncher.launch(null)
                                        } else {
                                            pendingModelId = model.id
                                            openModelLauncher.launch(arrayOf("*/*"))
                                        }
                                    },
                                )
                            }
                            state.modelFeedback[model.id]?.let { feedback ->
                                Text(
                                    text = feedback.text,
                                    color = feedbackColor(feedback.tone),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    softWrap = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    Text(
                        "openWakeWord: melspectrogram.onnx (entrada [batch, samples] FLOAT32, salida [1,1,8,32]) y embedding_model.onnx (entrada [1,76,32,1] FLOAT32, salida [1,1,1,96]). Whisper: ggml-base-q5_1.bin / ggml-small-q8_0.bin. VAD: silero_vad.onnx (v5, 16 kHz). Piper: carpeta con es_ES.onnx, tokens.txt y espeak-ng-data/.",
                        color = Muted,
                        fontSize = 11.sp,
                    )
                }
            }

            item {
                Section("Prioridad de apps y motores de búsqueda") {
                    Text("Orden de búsqueda en YouTube (se usa la primera app instalada):", color = Muted, fontSize = 12.sp)
                    state.youtubeOrder.forEachIndexed { index, (pkg, name) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${index + 1}. $name", color = OnSurface, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            SmallButton("▲", onClick = { viewModel.moveYouTube(index, -1) }, enabled = index > 0)
                            Spacer(Modifier.padding(horizontal = 2.dp))
                            SmallButton("▼", onClick = { viewModel.moveYouTube(index, +1) }, enabled = index < state.youtubeOrder.size - 1)
                        }
                        Text(pkg, color = Muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Motor de búsqueda por defecto (Brave):", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    ResponsiveOptionGrid(
                        group = ResponsiveGroup.SEARCH_ENGINES,
                        itemCount = state.searchEngines.size,
                    ) { index ->
                        val engine = state.searchEngines[index]
                        SmallChip(
                            text = engine.replaceFirstChar { it.uppercase(Locale.ROOT) },
                            selected = engine == state.defaultSearchEngine,
                            onClick = { viewModel.setDefaultSearchEngine(engine) },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LabeledField("URL SearXNG propia (con {q})", searxng, { searxng = it })
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ActionButton("GUARDAR URL SEARXNG", onClick = { viewModel.updateSearxngTemplate(searxng) })
                    }
                    Text(
                        "Si añades paquetes nuevos a app_priorities.json, decláralos también en <queries> del manifiesto (Android 11+).",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            item {
                Section("Privacidad de notificaciones") {
                    Text("Paquetes bloqueados por defecto (banca, 2FA, correo corporativo): configurables en notification_policy.json.", color = Muted, fontSize = 12.sp)
                    Text(
                        "La lista local de apps usa solo el permiso normal de lanzador (<queries>), sin QUERY_ALL_PACKAGES ni red. Los nombres, paquetes y búsquedas no se registran en logs.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Lista negra adicional del usuario:", color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    if (notificationAppsState.blocked.isEmpty()) {
                        Text("(vacía)", color = Muted, fontSize = 12.sp)
                    }
                    notificationAppsState.blocked.sorted().forEach { pkg ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(pkg, color = OnSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                            SmallButton("QUITAR", onClick = { notificationAppsViewModel.removePackage(pkg) })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = notificationAppsState.query,
                        onValueChange = { value ->
                            notificationAppsViewModel.onQueryChanged(value)
                            notificationAppsViewModel.openPicker()
                        },
                        label = { Text("Buscar app por nombre o paquete", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .onFocusChanged { focus ->
                                if (focus.isFocused) notificationAppsViewModel.openPicker()
                            },
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SmallButton(
                            if (notificationAppsState.pickerVisible) "OCULTAR LISTA" else "VER APPS INSTALADAS",
                            onClick = { notificationAppsViewModel.togglePicker() },
                        )
                        notificationAppsState.error?.let { _ ->
                            SmallButton(
                                "REINTENTAR",
                                onClick = { notificationAppsViewModel.loadApps() },
                            )
                        }
                    }
                    if (notificationAppsState.pickerVisible) {
                        Spacer(Modifier.height(6.dp))
                        if (notificationAppsState.loading) {
                            Text("Leyendo aplicaciones instaladas…", color = Accent, fontSize = 11.sp, modifier = Modifier.padding(6.dp))
                        }
                        notificationAppsState.error?.let { error ->
                            Text(error, color = Warn, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                        if (notificationAppsState.rows.isNotEmpty()) {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SurfaceVariant)
                                    .border(1.dp, Line, RoundedCornerShape(12.dp)),
                            ) {
                                items(notificationAppsState.rows, key = { it.app.packageName }) { row ->
                                    InstalledAppPickerRow(
                                        row = row,
                                        loadIcon = { pkg -> notificationAppsViewModel.loadIcon(pkg) },
                                        onClick = { notificationAppsViewModel.addPackage(row.app.packageName) },
                                    )
                                }
                            }
                        } else if (!notificationAppsState.loading && notificationAppsState.error == null && notificationAppsState.loaded) {
                            Text("No hay aplicaciones que coincidan con la búsqueda.", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    notificationAppsState.message?.let { message ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(message, color = Accent, fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(6.dp))
                            SmallButton("OK", onClick = { notificationAppsViewModel.clearMessage() })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    LabeledField(
                        "Paquete a bloquear manualmente (com.banco.app)",
                        notificationAppsState.manualInput,
                        notificationAppsViewModel::onManualInputChanged,
                    )
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ActionButton("AÑADIR A LISTA NEGRA", onClick = { notificationAppsViewModel.addManual() })
                    }
                }
            }

            item {
                Section("Alias personales de contactos") {
                    Text("Ejemplos: «mamá» → «Ana López», «taller» → «Taller Ruiz». Se aplican con normalización fonética y Jaro-Winkler/Levenshtein.", color = Muted, fontSize = 12.sp)
                    Text(
                        "El autocompletado usa solo la agenda local de este dispositivo y funciona sin conexión. Los contactos, teléfonos y búsquedas no se guardan en los logs. Puedes escribir el nombre manualmente aunque no concedas permiso.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (!aliasState.contactsPermissionGranted) {
                        Spacer(Modifier.height(8.dp))
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ActionButton(
                                text = if (aliasState.permissionRequired) "REINTENTAR PERMISO DE CONTACTOS" else "AUTOCOMPLETAR CON CONTACTOS",
                                onClick = { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) },
                            )
                        }
                        if (aliasState.permissionRequired) {
                            Text(
                                "Sin acceso a contactos: escribe el nombre manualmente o vuelve a pedir el permiso. El alias se puede guardar igual.",
                                color = Warn,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (state.contactAliases.isEmpty()) {
                        Text("(sin alias)", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    state.contactAliases.forEach { (alias, target) ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("$alias → $target", color = OnSurface, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            SmallButton("BORRAR", onClick = { viewModel.deleteAlias(alias) })
                        }
                    }
                    LabeledField("Alias hablado", aliasState.aliasName, aliasViewModel::onAliasNameChanged)
                    OutlinedTextField(
                        value = aliasState.targetName,
                        onValueChange = aliasViewModel::onTargetChanged,
                        label = { Text("Nombre de contacto", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    )
                    if (aliasState.showSuggestions && aliasState.suggestions.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(SurfaceVariant)
                                .border(1.dp, Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
                        ) {
                            aliasState.suggestions.forEach { suggestion ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(role = Role.Button) { aliasViewModel.onSuggestionSelected(suggestion) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(suggestion.displayName, color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        suggestion.subtitle?.let { subtitle ->
                                            Text(subtitle, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                    Text("ELEGIR", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Line))
                            }
                        }
                        Text(
                            "Sugerencias locales de tu agenda. Toca una para rellenar el nombre o sigue escribiendo.",
                            color = Muted,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    } else if (aliasState.loading) {
                        Text("Buscando en contactos locales…", color = Accent, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ActionButton("AÑADIR ALIAS", onClick = {
                            val alias = aliasState.aliasName
                            val target = aliasState.targetName
                            viewModel.addAlias(
                                alias = alias,
                                target = target,
                                contactLookupKey = aliasState.selectedLookupKey,
                                contactPhone = aliasState.selectedPhone,
                                contactLabel = aliasState.selectedLabel,
                            )
                            if (alias.isNotBlank() && target.isNotBlank()) {
                                aliasViewModel.clearForm()
                            }
                        })
                    }
                }
            }

            item {
                Section("Configuración JSON avanzada (importar / exportar por SAF)") {
                    Text("Archivos en assets/config con sobrescritura validada en filesDir/config. Un JSON inválido se rechaza sin romper la app.", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ConfigFile.entries.forEach { file ->
                            SmallChip(
                                text = file.fileName.removeSuffix(".json"),
                                selected = file == configFile,
                                onClick = { configFile = file },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ActionButton("IMPORTAR ${configFile.fileName}", onClick = {
                            pendingImportFile = configFile
                            importConfigLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        })
                        ActionButton("EXPORTAR", onClick = {
                            when (val result = viewModel.exportConfig(configFile)) {
                                is com.copiloto.core.common.AppResult.Success -> {
                                    exportContent = result.value
                                    exportConfigLauncher.launch(configFile.fileName)
                                }
                                is com.copiloto.core.common.AppResult.Failure -> Unit
                            }
                        })
                    }
                }
            }

            item {
                Section("Nivel de logs") {
                    val levels = listOf("OFF", "ERROR", "WARN", "INFO", "DEBUG", "TRACE")
                    ResponsiveOptionGrid(
                        group = ResponsiveGroup.LOG_LEVELS,
                        itemCount = levels.size,
                    ) { index ->
                        val level = levels[index]
                        SmallChip(
                            text = level,
                            selected = state.logLevel == level,
                            onClick = { viewModel.setLogLevel(level) },
                        )
                    }
                    Text("Los logs JSONL se guardan en filesDir/logs con rotación (3×2 MB) y redacción de PII. El texto transcrito nunca se registra salvo que actives la RAM de sesión.", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun feedbackColor(tone: ModelFeedbackTone): Color = when (tone) {
    ModelFeedbackTone.OK -> Accent
    ModelFeedbackTone.INFO -> OnSurface
    ModelFeedbackTone.WARN -> Warn
    ModelFeedbackTone.ERROR -> Danger
}

private fun openSettings(context: android.content.Context, action: String, data: Uri? = null) {
    val intent = Intent(action).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        when {
            action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION -> this.data = data
            data != null && action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS -> this.data = data
            else -> putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    }
    runCatching { context.startActivity(intent) }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = OnSurface,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (granted) "CONCEDIDO" else "PENDIENTE",
            color = if (granted) Accent else Warn,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CarRow(
    car: CarProfileEntity,
    linked: Boolean,
    onToggle: () -> Unit,
    onLess: () -> Unit,
    onMore: () -> Unit,
    onDelete: () -> Unit,
    onAssociate: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceVariant)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(car.name, color = OnSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(car.macAddress, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Text(
                    "Sensibilidad ${"%.2f".format(car.triggerSensitivity)} · mic: ${car.preferredMicId ?: "auto"}",
                    color = Muted,
                    fontSize = 11.sp,
                )
            }
            Switch(checked = car.enabled, onCheckedChange = { onToggle() })
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SmallButton("−", onClick = onLess)
            Text("${"%.2f".format(car.triggerSensitivity)}", color = OnSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            SmallButton("+", onClick = onMore)
            SmallButton(if (linked) "CDM ✓" else "VINCULAR CDM", onClick = onAssociate)
            SmallButton("BORRAR", onClick = onDelete, danger = true)
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Muted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun LabeledField(label: String, value: String, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Card)
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(
            title,
            color = OnSurface,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun InstalledAppPickerRow(
    row: InstalledAppRow,
    loadIcon: suspend (String) -> Drawable?,
    onClick: () -> Unit,
) {
    val icon by produceState<Drawable?>(initialValue = null, row.app.packageName) {
        value = withContext(Dispatchers.IO) { loadIcon(row.app.packageName) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            AndroidView(
                factory = { ctx ->
                    ImageView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(36, 36)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    }
                },
                update = { view -> view.setImageDrawable(icon) },
                modifier = Modifier.size(36.dp),
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(SurfaceAlt),
            ) {
                Text(
                    row.app.label.trim().take(1).uppercase(Locale.ROOT).ifEmpty { "?" },
                    color = OnSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(row.app.label, color = OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, softWrap = true)
            Text(
                row.app.packageName,
                color = Muted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (row.added) "AÑADIDA ✓" else "AÑADIR",
            color = if (row.added) Accent else OnSurfaceVariant,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SmallChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else SurfaceVariant)
            .border(1.dp, if (selected) Accent else Line, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (selected) Accent else OnSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) Accent else SurfaceVariant)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (enabled) OnPrimary else Muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SmallButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (danger) Danger.copy(alpha = 0.15f) else SurfaceVariant)
            .border(1.dp, if (danger) Danger.copy(alpha = 0.5f) else Line, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = when { !enabled -> Muted; danger -> Danger; else -> OnSurface },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
