package com.copiloto.feature.diagnostics

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.copiloto.core.designsystem.LocalAppPalette
import com.copiloto.core.designsystem.ResponsiveGroup
import com.copiloto.core.designsystem.ResponsiveOptionGrid
import com.copiloto.core.designsystem.ResponsiveScreenHeader
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    viewModel: DiagnosticsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val wavLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.runWavTest(uri)
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.exportLogs(uri)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPermissions()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Bg),
    ) {
        ResponsiveScreenHeader(title = "Diagnóstico", onBack = onBack)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.message?.let { msg ->
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SuccessPanel).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(msg, color = Accent, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        SmallButton("OK", onClick = { viewModel.clearMessage() })
                    }
                }
            }

            item {
                Section("Estado del asistente") {
                    val s = state.status
                    InfoRow("Estado", s.state.label)
                    InfoRow("Mensaje", s.statusMessage)
                    InfoRow("CID", s.lastCid ?: "—")
                    InfoRow("Coche", if (s.bluetoothConnected) (s.carName ?: "conectado") else "sin conexión")
                    InfoRow("Disparador", if (s.triggerConfigured) "openWakeWord armado" else "solo botón")
                    InfoRow("Pipeline", state.pipelineStatus)
                    if (!state.pipelineReady && state.pipelineMissing.isNotEmpty()) {
                        InfoRow("Ranuras que faltan", state.pipelineMissing.joinToString("; "))
                    }
                    InfoRow("Pipeline ID", s.pipelineId ?: "—")
                    InfoRow("STT efectivo", state.sttSummary.ifBlank { "—" })
                    InfoRow(
                        "STT última orden",
                        s.sttModelId?.let { id ->
                            if (s.sttFallback) "$id (fallback de ${s.sttRequestedModelId ?: "—"})" else id
                        } ?: "—",
                    )
                    if (s.lastTranscript.isNotBlank()) {
                        InfoRow("Whisper oyó", "“${s.lastTranscript}”")
                    }
                    if (s.lastTranscriptModelId.isNotBlank() || s.lastParseStatus.isNotBlank()) {
                        InfoRow(
                            "Parser",
                            listOfNotNull(
                                s.lastParseStatus.takeIf { it.isNotBlank() },
                                s.lastParseDetail.takeIf { it.isNotBlank() },
                            ).joinToString(" · ").ifBlank { "—" },
                        )
                        InfoRow(
                            "Modelo / latencia",
                            "${s.lastTranscriptModelId.ifBlank { "—" }} · ${s.lastTranscriptMs} ms",
                        )
                    }
                    InfoRow("cosSim / SNR", "${s.triggerScore?.let { "%.3f".format(it) } ?: "—"} / ${s.snrDb?.let { "%.1f".format(it) } ?: "—"} dB")
                    InfoRow("melMs / embMs", "${s.melMs?.let { "%.2f".format(it) } ?: "—"} / ${s.embMs?.let { "%.2f".format(it) } ?: "—"} ms")
                    InfoRow("Modelos en RAM", s.modelSummary)
                    InfoRow("Silenciado", if (s.muted) "sí" else "no")
                    s.lastCommandSummary?.let { InfoRow("Última orden", it) }
                    s.lastError?.let { InfoRow("Último error", it) }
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
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ActionButton("EXPORTAR LOGS JSONL", onClick = { exportLauncher.launch("copiloto-logs.jsonl") })
                        SmallButton("REFRESH", onClick = { viewModel.refreshPermissions() })
                    }
                    Text(
                        "Búfer circular de 1000 eventos + rotación 3×2 MB en filesDir/logs. PII redactada (contactos, teléfonos, notificaciones, consultas).",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            item {
                Section("Test offline con archivo WAV") {
                    Text(
                        "Carga un WAV PCM16 de 16 kHz (por ejemplo los fixtures de tools/generate_audio_fixtures.sh) y ejecuta compuerta SNR + endpointing + pipeline openWakeWord real (melMs/embMs y cosSim máximo contra tu plantilla) sin micrófono.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        ActionButton(
                            text = if (state.wavBusy) "PROCESANDO…" else "ELEGIR WAV Y ANALIZAR",
                            enabled = !state.wavBusy,
                            onClick = { wavLauncher.launch(arrayOf("audio/wav", "audio/x-wav", "*/*")) },
                        )
                    }
                    state.wavResult?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = if (it.startsWith("WAV ") && it.contains("cosSim máx=")) Accent else Warn, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            item {
                Section("Último audio enviado a Whisper (solo RAM)") {
                    Text(
                        if (state.sttClipAvailable) {
                            "Clip disponible: ${state.sttClipDurationMs} ms a ${state.sttClipSampleRate} Hz. Nunca se guarda en disco ni en logs."
                        } else {
                            "Aún no hay ningún clip STT en RAM. Se guarda solo el último audio preparado para Whisper y se borra al destruir el servicio."
                        },
                        color = if (state.sttClipAvailable) Accent else Muted,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ActionButton(
                            text = "REPRODUCIR ÚLTIMO AUDIO STT",
                            enabled = state.sttClipAvailable,
                            onClick = { viewModel.playLastSttAudio() },
                        )
                        SmallButton("LIMPIAR AUDIO", onClick = { viewModel.clearSttAudio() }, enabled = state.sttClipAvailable)
                    }
                }
            }

            item {
                Section("Permisos y batería OEM") {
                    state.permissions.forEach { perm ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(perm.label, color = OnSurface, fontSize = 13.sp)
                                perm.detail?.let { Text(it, color = Muted, fontSize = 10.sp) }
                            }
                            Text(
                                text = if (perm.granted) "OK" else "FALTA",
                                color = if (perm.granted) Accent else Warn,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                            SmallButton("ABRIR", onClick = { openPermissionSettings(context, perm.action) })
                        }
                    }
                    Text(
                        "En fabricantes agresivos (Xiaomi, Huawei, Samsung, OPPO) desactiva la optimización de batería y permite autoarranque para Kitt Copiloto desde los ajustes del sistema.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            item {
                Section("Logs JSONL en vivo (más recientes arriba)") {
                    val scroll = rememberScrollState()
                    LaunchedEffect(state.logs.size) {
                        scroll.scrollTo(0)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(300.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SurfaceAlt)
                            .border(1.dp, Line, RoundedCornerShape(10.dp))
                            .verticalScroll(scroll)
                            .padding(8.dp),
                    ) {
                        if (state.logs.isEmpty()) {
                            Text("Sin eventos para el nivel seleccionado", color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                        state.logs.forEach { line ->
                            Text(
                                text = line,
                                color = OnSurfaceVariant,
                                fontSize = 9.sp,
                                lineHeight = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

private fun openPermissionSettings(context: android.content.Context, action: String) {
    val intent = when (action) {
        DiagnosticsViewModel.ACTION_NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        DiagnosticsViewModel.ACTION_LISTENER -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        DiagnosticsViewModel.ACTION_ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        DiagnosticsViewModel.ACTION_BATTERY -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        DiagnosticsViewModel.ACTION_OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        DiagnosticsViewModel.ACTION_BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = Muted, fontSize = 12.sp, modifier = Modifier.weight(0.35f))
        Text(value, color = OnSurface, fontSize = 12.sp, modifier = Modifier.weight(0.65f))
    }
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
        Text(title, color = OnSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        content()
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
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else SurfaceVariant)
            .border(1.dp, if (selected) Accent else Line, RoundedCornerShape(9.dp))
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
        )
    }
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SurfaceVariant)
            .border(1.dp, Line, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (enabled) OnSurface else Muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
