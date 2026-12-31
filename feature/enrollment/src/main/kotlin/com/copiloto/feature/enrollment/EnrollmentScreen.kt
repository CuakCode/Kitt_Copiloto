package com.copiloto.feature.enrollment

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.copiloto.core.designsystem.LocalAppPalette
import com.copiloto.core.designsystem.ResponsiveScreenHeader
import com.copiloto.core.domain.EnrollmentPlan
import com.copiloto.core.domain.TriggerEnrollmentUseCase

private val Bg: Color @Composable get() = MaterialTheme.colorScheme.background
private val Card: Color @Composable get() = MaterialTheme.colorScheme.surface
private val Line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
private val Accent: Color @Composable get() = MaterialTheme.colorScheme.primary
private val Warn: Color @Composable get() = LocalAppPalette.current.warning
private val Danger: Color @Composable get() = MaterialTheme.colorScheme.error
private val Muted: Color @Composable get() = LocalAppPalette.current.muted
private val OnSurface: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val OnPrimary: Color @Composable get() = MaterialTheme.colorScheme.onPrimary
private val SurfaceVariant: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant

@Composable
fun EnrollmentScreen(
    viewModel: EnrollmentViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshModel() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Bg),
    ) {
        ResponsiveScreenHeader(
            title = "Asistente de disparador",
            onBack = onBack,
            backEnabled = !state.isRecording,
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Section("1 · Pipeline openWakeWord") {
                    Text(
                        text = if (state.pipelineReady) "Pipeline listo" else "Pipeline incompleto",
                        color = if (state.pipelineReady) Accent else Danger,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(state.modelDetail, color = Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    if (!state.pipelineReady) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Falta importar en Ajustes > Modelos:",
                            color = Warn,
                            fontSize = 12.sp,
                        )
                        state.missingSlots.forEach { slot ->
                            Text("• $slot", color = Warn, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Optimizado para palabras o frases cortas (p. ej., «copiloto», «piloto», «hola coche»). El extractor Mel y el modelo de embeddings se importan por separado como melspectrogram.onnx y embedding_model.onnx.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                }
            }

            item {
                Section("2 · Graba entre 3 y 5 tomas de la palabra (máx. 2,5 s)") {
                    Text(
                        "Se recorta el silencio con márgenes amplios (600 ms antes / 400 ms después) para no amputar el ataque ni el final, y se rechazan tomas con clipping, palabra <300 ms, >2 s o sin sonido. No se normaliza la amplitud: openWakeWord usa la escala original del micrófono.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        BigAction(
                            text = if (state.takes.count { it.accepted } >= TriggerEnrollmentUseCase.MAX_TAKES) "MÁXIMO 5 TOMAS" else "GRABAR TOMA",
                            enabled = !state.isRecording && state.pipelineReady && state.takes.count { it.accepted } < TriggerEnrollmentUseCase.MAX_TAKES,
                            onClick = { viewModel.recordTake() },
                            modifier = Modifier.weight(1f),
                        )
                        SmallButton(
                            "DESHACER",
                            onClick = { viewModel.removeLastTake() },
                            enabled = !state.isRecording && state.acceptedCount > 0,
                        )
                    }
                    if (state.isRecording) {
                        Spacer(Modifier.height(8.dp))
                        Text(state.recordingLabel, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { state.recordingProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                            color = Accent,
                            trackColor = SurfaceVariant,
                        )
                    }
                    if (state.takes.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        state.takes.forEach { take ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (take.accepted) "●" else "✕",
                                    color = if (take.accepted) Accent else Danger,
                                    fontSize = 14.sp,
                                )
                                Spacer(Modifier.padding(horizontal = 4.dp))
                                Column {
                                    Text("Toma ${take.index}: ${take.summary}", color = if (take.accepted) OnSurface else Danger, fontSize = 13.sp)
                                    if (!take.accepted && take.message != null) {
                                        Text(take.message, color = Danger, fontSize = 11.sp)
                                    }
                                    if (take.accepted && take.warning != null) {
                                        Text(take.warning, color = Warn, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Tomas aceptadas: ${state.acceptedCount} / ${TriggerEnrollmentUseCase.MAX_TAKES} (mínimo ${TriggerEnrollmentUseCase.MIN_TAKES})",
                        color = if (state.acceptedCount >= TriggerEnrollmentUseCase.MIN_TAKES) Accent else Warn,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            item {
                if (state.acceptedCount >= TriggerEnrollmentUseCase.MIN_TAKES) {
                    SaveNowCard(state = state, onSave = { viewModel.save() })
                }
            }

            item {
                Section("4 · Calibración negativa opcional (10 s de música del coche)") {
                    Text(
                        "Graba 10 segundos con la música del coche al volumen habitual. Se calculan embeddings cada 80 ms y se mide el peor pico de similitud temporal contra tus plantillas para ajustar el umbral y avisarte si la música se confunde con tu palabra.",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    BigAction(
                        text = if (state.negativeRecorded) "REPETIR CALIBRACIÓN (10 s)" else "GRABAR 10 s DE MÚSICA",
                        enabled = !state.isRecording && state.pipelineReady && state.acceptedCount >= TriggerEnrollmentUseCase.MIN_TAKES,
                        onClick = { viewModel.recordNegative() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.isRecording) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { state.recordingProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                            color = Accent,
                            trackColor = SurfaceVariant,
                        )
                    }
                    if (state.negativeRecorded) {
                        Spacer(Modifier.height(8.dp))
                        Text("Calibración lista: ${state.negativeWindows} embeddings analizados (pasos de 80 ms)", color = Accent, fontSize = 13.sp)
                    } else {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Opcional: puedes guardar sin música; se usará el umbral por defecto (0,87). Grabarla mejora la autocalibración si hay falsos positivos.",
                            color = Warn,
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            state.plan?.let { plan ->
                item { PlanCard(plan) }
            }

            item {
                state.message?.let { msg ->
                    Text(msg, color = if (state.saved) Accent else Warn, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigAction(
                        text = if (state.saving) "GUARDANDO…" else "GUARDAR DISPARADOR",
                        enabled = state.plan != null && state.acceptedCount >= TriggerEnrollmentUseCase.MIN_TAKES && !state.saving && !state.isRecording,
                        onClick = { viewModel.save() },
                        modifier = Modifier.weight(1f),
                    )
                    SmallButton("REINICIAR", onClick = { viewModel.resetAll() }, enabled = !state.isRecording && !state.saving)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun SaveNowCard(state: EnrollmentUiState, onSave: () -> Unit) {
    val plan = state.plan
    Section("3 · Guardar disparador") {
        if (plan != null) {
            val summary = if (plan.calibratedWithNegative) {
                "Calibrado con música · umbral ${"%.2f".format(plan.threshold)} · ${state.acceptedCount} tomas"
            } else {
                "Sin música · umbral por defecto ${"%.2f".format(plan.threshold)} · ${state.acceptedCount} tomas"
            }
            Text(summary, color = if (plan.calibratedWithNegative) Accent else Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (!plan.calibratedWithNegative) {
                Text(
                    "Puedes guardar ya. Si más adelante notas falsos positivos, vuelve a grabar 10 s de música para autocalibrar.",
                    color = Muted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            plan.warnings
                .filter { it.code == "MUSIC_TOO_CLOSE" || it.code == "THRESHOLD_ABOVE_POSITIVE" }
                .forEach { warning ->
                    Text("• ${warning.message}", color = Danger, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
        } else {
            Text("Se necesitan al menos ${TriggerEnrollmentUseCase.MIN_TAKES} tomas válidas para guardar.", color = Warn, fontSize = 12.sp)
        }
        state.message?.takeIf { it.isNotBlank() }?.let { msg ->
            Spacer(Modifier.height(6.dp))
            Text(msg, color = if (state.saved) Accent else Warn, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(10.dp))
        BigAction(
            text = if (state.saving) "GUARDANDO…" else "GUARDAR DISPARADOR",
            enabled = plan != null && state.acceptedCount >= TriggerEnrollmentUseCase.MIN_TAKES && !state.saving && !state.isRecording,
            onClick = onSave,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PlanCard(plan: EnrollmentPlan) {
    Section("5 · Resultado del enrollment (${plan.pipelineId} · ${plan.embeddingDim}-d)") {
        MetricRow("Umbral automático", "%.2f".format(plan.threshold), Accent)
        MetricRow(
            "Calibración con música",
            if (plan.calibratedWithNegative) "sí" else "no (umbral por defecto)",
            if (plan.calibratedWithNegative) Accent else Warn,
        )
        MetricRow("Similitud mínima positiva (LOO)", "%.2f".format(plan.positiveMinScore), OnSurface)
        MetricRow("Similitud media positiva", "%.2f".format(plan.positiveMeanScore), OnSurface)
        MetricRow(
            "Similitud máxima de la música",
            plan.negativeMaxScore?.let { "%.2f".format(it) } ?: "sin calibrar",
            if (plan.negativeMaxScore != null && plan.negativeMaxScore!! > plan.positiveMinScore - 0.10) Danger else OnSurface,
        )
        if (plan.warnings.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            plan.warnings.forEach { warning ->
                val isDanger = warning.code == "MUSIC_TOO_CLOSE" || warning.code == "THRESHOLD_ABOVE_POSITIVE"
                Text(
                    text = "• ${warning.message}",
                    color = if (isDanger) Danger else Warn,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = Muted, fontSize = 13.sp)
        Text(value, color = valueColor, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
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
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun ChoiceChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else SurfaceVariant)
            .border(1.dp, if (selected) Accent else Line, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (selected) Accent else OnSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BigAction(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 58.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) Accent else SurfaceVariant)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = if (enabled) OnPrimary else Muted,
            fontSize = 14.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit, enabled: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceVariant)
            .border(1.dp, Line, RoundedCornerShape(12.dp))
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
