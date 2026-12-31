package com.copiloto.feature.driving

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.copiloto.core.designsystem.AppPalette
import com.copiloto.core.designsystem.LocalAppPalette
import com.copiloto.core.domain.DrivingState
import com.copiloto.core.domain.DrivingStatus
import com.copiloto.core.domain.HomeModelStatus

private val OledBlack: Color @Composable get() = MaterialTheme.colorScheme.background
private val Panel: Color @Composable get() = LocalAppPalette.current.surfaceAlt
private val AccentGreen: Color @Composable get() = MaterialTheme.colorScheme.primary
private val AccentAmber: Color @Composable get() = LocalAppPalette.current.warning
private val AccentBlue: Color @Composable get() = LocalAppPalette.current.info
private val AccentOrange: Color @Composable get() = LocalAppPalette.current.attention
private val AccentRed: Color @Composable get() = MaterialTheme.colorScheme.error
private val Muted: Color @Composable get() = LocalAppPalette.current.muted
private val OnSurface: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val OnSurfaceVariant: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
private val OnPrimary: Color @Composable get() = MaterialTheme.colorScheme.onPrimary
private val SurfaceVariant: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant
private val Divider: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
private val OutlineColor: Color @Composable get() = MaterialTheme.colorScheme.outline
private val PaletteSuccess: Color @Composable get() = LocalAppPalette.current.success

@Composable
private fun accentFor(state: DrivingState): Color = when (state) {
    DrivingState.Idle -> Muted
    DrivingState.Armed -> AccentGreen
    DrivingState.Beep, DrivingState.Listening -> AccentAmber
    DrivingState.Transcribing, DrivingState.Confirming, DrivingState.Acting -> AccentBlue
    is DrivingState.Cooldown -> Muted
    is DrivingState.PausedThermal, DrivingState.PausedCall -> AccentOrange
    is DrivingState.Error -> AccentRed
}

internal fun shortStateLabel(state: DrivingState): String = when (state) {
    DrivingState.Idle -> "EN ESPERA"
    DrivingState.Armed -> "Running"
    DrivingState.Beep, DrivingState.Listening -> "ESCUCHANDO"
    DrivingState.Transcribing, DrivingState.Confirming, DrivingState.Acting -> "PROCESANDO"
    is DrivingState.Cooldown -> "ENFRIANDO"
    is DrivingState.PausedThermal -> "CALOR"
    DrivingState.PausedCall -> "LLAMADA"
    is DrivingState.Error -> "ERROR"
}

/**
 * Pantalla de inicio tipo cockpit circular, sin scroll: cabecera y 5 acciones circulares
 * arriba, estado central y micrófono héroe + silencio abajo. La geometría se calcula con
 * [HomeLayoutMetrics] para encajar siempre sin desbordamiento en vertical.
 */
@Composable
fun DrivingScreen(
    status: DrivingStatus,
    transcript: String?,
    transcriptEnabled: Boolean,
    onMicClick: () -> Unit,
    onMuteClick: () -> Unit,
    onStopClick: () -> Unit,
    onEnrollmentClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onDiagnosticsClick: () -> Unit,
    onCommandsClick: () -> Unit,
    onStartClick: () -> Unit = onStopClick,
    modifier: Modifier = Modifier,
) {
    val accent = accentFor(status.state)
    val state = status.state
    val listening = state == DrivingState.Beep || state == DrivingState.Listening
    val processing = state == DrivingState.Transcribing ||
        state == DrivingState.Confirming ||
        state == DrivingState.Acting
    val busyListening = listening || processing
    val micEnabled = !busyListening ||
        state == DrivingState.Listening ||
        state == DrivingState.Confirming ||
        state == DrivingState.Beep
    val active = state != DrivingState.Idle
    val palette = LocalAppPalette.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(OledBlack),
    ) {
        val metrics = HomeLayoutMetrics.compute(
            maxWidthDp = maxWidth.value,
            maxHeightDp = maxHeight.value,
            fontScale = LocalDensity.current.fontScale,
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = metrics.horizontalPaddingDp.dp,
                    vertical = metrics.verticalPaddingDp.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HomeHeader(status = status, accent = accent, metrics = metrics)

            Spacer(Modifier.height(metrics.gapDp.dp))

            TopActionBlock(
                metrics = metrics,
                palette = palette,
                active = active,
                onEnrollmentClick = onEnrollmentClick,
                onSettingsClick = onSettingsClick,
                onDiagnosticsClick = onDiagnosticsClick,
                onCommandsClick = onCommandsClick,
                onStopClick = onStopClick,
                onStartClick = onStartClick,
            )

            Spacer(Modifier.height(metrics.gapDp.dp))

            CenterStatusBlock(
                status = status,
                transcript = transcript,
                transcriptEnabled = transcriptEnabled,
                accent = accent,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )

            Spacer(Modifier.height(metrics.gapDp.dp))

            BottomControls(
                status = status,
                metrics = metrics,
                accent = accent,
                listening = listening,
                processing = processing,
                busyListening = busyListening,
                micEnabled = micEnabled,
                onMicClick = onMicClick,
                onMuteClick = onMuteClick,
            )
        }
    }
}

@Composable
private fun HomeHeader(
    status: DrivingStatus,
    accent: Color,
    metrics: HomeLayoutMetrics,
) {
    val dotColor = if (status.muted) AccentRed else accent
    val stateText = if (status.muted) "SILENCIADO" else shortStateLabel(status.state)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(metrics.headerHeightDp.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Kitt Copiloto",
            color = OnSurface,
            fontSize = 16.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stateText,
            color = dotColor,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TopActionBlock(
    metrics: HomeLayoutMetrics,
    palette: AppPalette,
    active: Boolean,
    onEnrollmentClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onDiagnosticsClick: () -> Unit,
    onCommandsClick: () -> Unit,
    onStopClick: () -> Unit,
    onStartClick: () -> Unit,
) {
    val stopColor = if (active) palette.panelStop else palette.panelStart
    val actions = listOf(
        TopAction(
            label = "VOZ",
            description = "Disparador de voz",
            iconRes = R.drawable.ic_home_voice,
            tone = palette.panelVoice,
            onClick = onEnrollmentClick,
        ),
        TopAction(
            label = "AJUSTES",
            description = "Abrir ajustes",
            iconRes = R.drawable.ic_home_settings,
            tone = palette.panelSettings,
            onClick = onSettingsClick,
        ),
        TopAction(
            label = "DIAG.",
            description = "Abrir diagnóstico",
            iconRes = R.drawable.ic_home_diagnostics,
            tone = palette.panelDiagnostics,
            onClick = onDiagnosticsClick,
        ),
        TopAction(
            label = "COMANDOS",
            description = "Abrir comandos de voz",
            iconRes = R.drawable.ic_home_commands,
            tone = palette.panelCommands,
            onClick = onCommandsClick,
        ),
        TopAction(
            label = if (active) "DETENER" else "INICIAR",
            description = if (active) "Detener el asistente" else "Iniciar el asistente",
            iconRes = if (active) R.drawable.ic_home_stop else R.drawable.ic_home_start,
            tone = stopColor,
            onClick = if (active) onStopClick else onStartClick,
        ),
    )

    if (metrics.topRows == 1) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(
                metrics.gapDp.dp,
                Alignment.CenterHorizontally,
            ),
            verticalAlignment = Alignment.Top,
        ) {
            actions.forEach { action ->
                TopCircleAction(action = action, metrics = metrics)
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(
                    metrics.gapDp.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalAlignment = Alignment.Top,
            ) {
                actions.take(metrics.topFirstRowCount).forEach { action ->
                    TopCircleAction(action = action, metrics = metrics)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(
                    metrics.gapDp.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalAlignment = Alignment.Top,
            ) {
                actions.drop(metrics.topFirstRowCount).forEach { action ->
                    TopCircleAction(action = action, metrics = metrics)
                }
            }
        }
    }
}

private data class TopAction(
    val label: String,
    val description: String,
    val iconRes: Int,
    val tone: Color,
    val onClick: () -> Unit,
)

@Composable
private fun TopCircleAction(
    action: TopAction,
    metrics: HomeLayoutMetrics,
) {
    val labelHeight = (metrics.topLabelHeightDp - 2f).coerceAtLeast(10f).dp
    Column(
        modifier = Modifier
            .width(metrics.topCellWidthDp.dp)
            .clickable(role = Role.Button, onClick = action.onClick)
            .semantics {
                role = Role.Button
                contentDescription = action.description
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(metrics.topCircleDp.dp)
                .clip(CircleShape)
                .background(action.tone.copy(alpha = 0.16f))
                .border(2.dp, action.tone, CircleShape),
        ) {
            Icon(
                painter = painterResource(action.iconRes),
                contentDescription = null,
                tint = action.tone,
                modifier = Modifier.size((metrics.topCircleDp * 0.44f).dp),
            )
        }
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(labelHeight),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = action.label,
                color = OnSurfaceVariant,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CenterStatusBlock(
    status: DrivingStatus,
    transcript: String?,
    transcriptEnabled: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val state = status.state
    val stateTitle = when (val s = state) {
        is DrivingState.PausedThermal -> "CALOR"
        is DrivingState.Error -> "ERROR"
        else -> s.label
    }
    Column(
        modifier = modifier.clipToBounds(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = if (status.muted) "SILENCIADO" else stateTitle,
            color = if (status.muted) AccentRed else accent,
            fontSize = 20.sp,
            lineHeight = 23.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.5.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = status.statusMessage,
            color = OnSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (status.triggerConfigured) "Wakeword listo" else "Sin wakeword",
                color = if (status.triggerConfigured) PaletteSuccess else Muted,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Modelo: ${HomeModelStatus.label(status.effectiveSttModelId)}",
                color = Muted,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.4f),
            )
        }
        Spacer(Modifier.height(6.dp))
        LastCommandCard(
            status = status,
            transcript = transcript,
            transcriptEnabled = transcriptEnabled,
        )
    }
}

@Composable
private fun LastCommandCard(
    status: DrivingStatus,
    transcript: String?,
    transcriptEnabled: Boolean,
) {
    val transcriptLine = when {
        status.lastTranscript.isNotBlank() -> "“${status.lastTranscript}”"
        status.lastCommandSummary?.isNotBlank() == true -> status.lastCommandSummary.orEmpty()
        else -> "Aún no hay órdenes detectadas"
    }
    val parseLine = when {
        status.lastParseStatus.isBlank() ->
            if (status.lastTranscript.isNotBlank() || transcriptEnabled) {
                "Esperando una orden de voz"
            } else {
                "Aquí verás lo que entiende Kitt"
            }
        status.lastParseStatus.startsWith("MATCH (tolerante):") ->
            "Coincidencia tolerante: ${status.lastParseStatus.removePrefix("MATCH (tolerante): ")}"
        status.lastParseStatus.startsWith("MATCH:") ->
            "Comando reconocido: ${status.lastParseStatus.removePrefix("MATCH: ")}"
        status.lastParseStatus == "NO_MATCH" -> "Sin comando reconocible"
        status.lastParseStatus == "CONFIRMACION" -> "Respuesta de confirmación"
        else -> status.lastParseStatus
    } + if (status.lastParseDetail.isNotBlank()) " · ${status.lastParseDetail}" else ""
    val liveTranscript = if (transcriptEnabled && !transcript.isNullOrBlank()) {
        "Transcripción: $transcript"
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Panel)
            .border(1.dp, Divider, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = "Última orden detectada",
            color = AccentBlue,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = transcriptLine,
            color = OnSurface,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        val liveLine = liveTranscript ?: parseLine
        Text(
            text = liveLine,
            color = when {
                status.lastParseStatus == "NO_MATCH" -> AccentAmber
                status.lastParseStatus.startsWith("ERROR") -> AccentRed
                status.lastError != null -> AccentRed
                else -> OnSurfaceVariant
            },
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (liveTranscript != null) {
            Text(
                text = parseLine,
                color = OnSurfaceVariant,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        status.lastError?.takeIf { it.isNotBlank() }?.let { error ->
            Text(
                text = "Error: $error",
                color = AccentRed,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

@Composable
private fun BottomControls(
    status: DrivingStatus,
    metrics: HomeLayoutMetrics,
    accent: Color,
    listening: Boolean,
    processing: Boolean,
    busyListening: Boolean,
    micEnabled: Boolean,
    onMicClick: () -> Unit,
    onMuteClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(metrics.bottomGapDp.dp),
        ) {
            HeroMicButton(
                sizeDp = metrics.micSizeDp,
                status = status,
                accent = accent,
                listening = listening,
                processing = processing,
                busyListening = busyListening,
                enabled = micEnabled,
                onClick = onMicClick,
            )
            MuteButton(
                sizeDp = metrics.muteSizeDp,
                muted = status.muted,
                onClick = onMuteClick,
            )
        }
        if (metrics.bottomHintHeightDp > 0f) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Toca el micrófono o usa el disparador de voz",
                color = Muted,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun HeroMicButton(
    sizeDp: Float,
    status: DrivingStatus,
    accent: Color,
    listening: Boolean,
    processing: Boolean,
    busyListening: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val label = when {
        listening -> "ESCUCHANDO"
        status.state == DrivingState.Transcribing -> "TRANSCR."
        status.state == DrivingState.Confirming -> "CONFIRMA"
        status.state == DrivingState.Acting -> "ACTUANDO"
        status.state is DrivingState.Error -> "REINTENTAR"
        else -> "HABLAR"
    }
    val subLabel = when {
        listening -> "toca para cancelar"
        processing -> "en curso"
        else -> "voz o botón"
    }
    val iconRes = if (listening) R.drawable.ic_home_close else R.drawable.ic_home_mic
    val ringColor = when {
        listening -> AccentAmber
        processing -> AccentBlue
        else -> OnPrimary.copy(alpha = 0.28f)
    }
    val ringWidth = if (busyListening) 5.dp else 2.dp
    val labelSize = (sizeDp * 0.15f).coerceIn(11f, 22f) * when {
        label.length > 10 -> 0.52f
        label.length > 7 -> 0.66f
        label.length > 5 -> 0.82f
        else -> 1f
    }
    val iconSize = when {
        listening || processing -> sizeDp * 0.30f
        else -> sizeDp * 0.34f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(AccentGreen)
            .border(ringWidth, ringColor, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = when {
                    listening -> "Cancelar la escucha en curso"
                    processing -> "Procesando la orden"
                    else -> "Activar micrófono"
                }
            }
            .alpha(if (enabled) 1f else 0.72f),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = OnPrimary,
                modifier = Modifier.size(iconSize.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                color = OnPrimary,
                fontSize = labelSize.sp,
                lineHeight = (labelSize + 2f).sp,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subLabel,
                color = OnPrimary.copy(alpha = 0.82f),
                fontSize = (sizeDp * 0.085f).coerceIn(8f, 12f).sp,
                lineHeight = (sizeDp * 0.10f).coerceIn(9f, 14f).sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun MuteButton(
    sizeDp: Float,
    muted: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (muted) AccentRed.copy(alpha = 0.18f) else SurfaceVariant
    val border = if (muted) AccentRed else OutlineColor
    val fg = if (muted) AccentRed else OnSurface
    val iconRes = if (muted) R.drawable.ic_home_volume_off else R.drawable.ic_home_volume_up
    val iconSize = sizeDp * 0.36f
    val labelSize = (sizeDp * 0.15f).coerceIn(8f, 12f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(bg)
            .border(2.dp, border, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = if (muted) "Quitar silencio" else "Silenciar asistente"
            },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(iconSize.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (muted) "ACTIVAR" else "SILENCIO",
                color = fg,
                fontSize = labelSize.sp,
                lineHeight = (labelSize + 1f).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
