package com.copiloto.feature.driving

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.copiloto.core.designsystem.AppPalette
import com.copiloto.core.designsystem.LocalAppPalette
import com.copiloto.core.designsystem.ResponsiveScreenHeader
import com.copiloto.core.domain.VoiceCommandCatalog
import com.copiloto.core.domain.VoiceCommandCategory
import com.copiloto.core.domain.VoiceCommandEntry
import com.copiloto.core.domain.VoiceCommandExample

data class VoiceCommandsReadiness(
    val triggerConfigured: Boolean = false,
    val notificationsAccess: Boolean = false,
    val readContacts: Boolean = false,
    val callPhone: Boolean = false,
    val accessibility: Boolean = false,
)

private val CmdBg: Color @Composable get() = MaterialTheme.colorScheme.background
private val CmdCard: Color @Composable get() = MaterialTheme.colorScheme.surface
private val CmdCardAlt: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant
private val CmdLine: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
private val CmdAccent: Color @Composable get() = MaterialTheme.colorScheme.primary
private val CmdWarn: Color @Composable get() = LocalAppPalette.current.warning
private val CmdDanger: Color @Composable get() = MaterialTheme.colorScheme.error
private val CmdMuted: Color @Composable get() = LocalAppPalette.current.muted
private val CmdBlue: Color @Composable get() = LocalAppPalette.current.info
private val CmdSurfaceText: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val CmdOnPrimary: Color @Composable get() = MaterialTheme.colorScheme.onPrimary
private val CmdSuccessPanel: Color @Composable get() = LocalAppPalette.current.success.copy(alpha = 0.14f)

@Composable
fun VoiceCommandsScreen(
    readiness: VoiceCommandsReadiness,
    onOpenSettings: () -> Unit,
    onOpenEnrollment: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<VoiceCommandCategory?>(null) }
    val entries = remember(selectedCategory, query) {
        VoiceCommandCatalog.filtered(selectedCategory, query)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CmdBg),
    ) {
        ResponsiveScreenHeader(
            title = "Comandos de voz",
            subtitle = "Kitt Copiloto · catálogo validado con el parser real",
            onBack = onBack,
        )
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { InvocationCard() }
            item { ReadinessCard(readiness, onOpenSettings, onOpenEnrollment) }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Buscar comando o frase", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            CategoryChip(
                                label = "TODAS",
                                selected = selectedCategory == null,
                                onClick = { selectedCategory = null },
                            )
                        }
                        items(VoiceCommandCategory.entries, key = { it.id }) { category ->
                            CategoryChip(
                                label = category.title.uppercase(),
                                selected = selectedCategory == category,
                                onClick = { selectedCategory = category },
                            )
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item {
                    Text(
                        "No hay comandos que coincidan con el filtro. Prueba con otra categoría o borra la búsqueda.",
                        color = CmdWarn,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            }

            items(entries, key = { it.id }) { entry ->
                CommandCard(entry = entry, readiness = readiness)
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun InvocationCard() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CmdCard)
            .border(1.dp, CmdLine, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("INVOCAR", color = CmdAccent, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
        Text(
            "Di tu palabra de disparo y la orden (por ejemplo, «Kitt Copiloto, pon en YouTube…») o pulsa el botón MIC en Inicio. También puedes usar el disparador manos libres si lo has grabado.",
            color = CmdSurfaceText,
            fontSize = 12.sp,
        )
        Text("CANCELAR", color = CmdDanger, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
        Text(
            "Di «Cancela», «Para» u «Olvídalo», o pulsa el botón CANCELAR mientras escucha. En una confirmación responde «Sí» o «No».",
            color = CmdSurfaceText,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun ReadinessCard(
    readiness: VoiceCommandsReadiness,
    onOpenSettings: () -> Unit,
    onOpenEnrollment: () -> Unit,
) {
    val missing = buildList {
        if (!readiness.triggerConfigured) add("disparador manos libres")
        if (!readiness.notificationsAccess) add("acceso a notificaciones")
        if (!readiness.readContacts) add("permiso de contactos")
        if (!readiness.callPhone) add("permiso de llamadas")
    }
    val needsSettings = !readiness.notificationsAccess || !readiness.readContacts || !readiness.callPhone
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (missing.isEmpty()) CmdSuccessPanel else CmdCardAlt)
            .border(1.dp, if (missing.isEmpty()) CmdAccent.copy(alpha = 0.5f) else CmdWarn.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Estado de requisitos", color = CmdSurfaceText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        StatusLine("Disparador manos libres", readiness.triggerConfigured, required = true)
        StatusLine("Acceso a notificaciones", readiness.notificationsAccess, required = true)
        StatusLine("Permiso de contactos", readiness.readContacts, required = true)
        StatusLine("Permiso de llamadas", readiness.callPhone, required = true)
        StatusLine("Autoplay accesible (opcional)", readiness.accessibility, required = false)
        Text(
            if (missing.isEmpty()) "Todo listo para los comandos que requieren permisos. El autoplay accesible es opcional." else
                "Pendiente: ${missing.joinToString(", ")}. Las tarjetas afectadas lo indican abajo.",
            color = if (missing.isEmpty()) CmdAccent else CmdWarn,
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (needsSettings || !readiness.accessibility || !readiness.triggerConfigured) {
            Row(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!readiness.triggerConfigured) {
                    CmdButton("DISPARADOR", onOpenEnrollment, modifier = Modifier.weight(1f))
                }
                if (needsSettings || !readiness.accessibility) {
                    CmdButton("AJUSTES", onOpenSettings, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun StatusLine(label: String, ok: Boolean, required: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = CmdSurfaceText,
            fontSize = 13.sp,
            softWrap = true,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = when {
                ok -> "LISTO"
                required -> "PENDIENTE"
                else -> "OPCIONAL"
            },
            color = if (ok) CmdAccent else if (required) CmdWarn else CmdMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CommandCard(entry: VoiceCommandEntry, readiness: VoiceCommandsReadiness) {
    val warning = when (entry.id) {
        "read_whatsapp", "read_notification" -> if (!readiness.notificationsAccess) "Falta acceso a notificaciones." else null
        "call_contact" -> if (!readiness.readContacts || !readiness.callPhone) "Faltan permisos de contactos o llamadas." else null
        "play_media", "open_video_and_search" ->
            if (!readiness.accessibility) "Autoplay accesible opcional no activado: se abrirá la búsqueda sin pulsar el primer resultado." else null
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CmdCard)
            .border(1.dp, CmdLine, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            entry.category.title.uppercase(),
            color = CmdBlue,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
        )
        Text(entry.title, color = CmdSurfaceText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(entry.description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            entry.examples.forEach { example -> ExampleRow(example) }
        }
        entry.requirement?.let { requirement ->
            Text(
                "Requisito: $requirement",
                color = if (warning != null) CmdWarn else CmdMuted,
                fontSize = 11.sp,
            )
        }
        warning?.let {
            Text(it, color = CmdWarn, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ExampleRow(example: VoiceCommandExample) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("«${example.phrase}»", color = CmdSurfaceText, fontSize = 12.sp, modifier = Modifier.weight(1f))
        if (example.tolerantExample) {
            Text(
                "TOLERANTE",
                color = CmdAccent,
                fontSize = 9.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(CmdAccent.copy(alpha = 0.12f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun CategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) CmdAccent.copy(alpha = 0.18f) else CmdCardAlt)
            .border(1.dp, if (selected) CmdAccent else CmdLine, RoundedCornerShape(10.dp))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = if (selected) CmdAccent else CmdSurfaceText,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CmdButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(CmdAccent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = CmdOnPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
