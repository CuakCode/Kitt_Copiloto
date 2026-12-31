package com.copiloto.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ResponsiveGroup {
    SEARCH_ENGINES,
    LOG_LEVELS,
    OPTION_MODES,
}

/** Lógica pura de columnas para móvil vertical Android 16 (360–412 dp) y pantallas anchas. */
object ResponsiveGrid {
    fun columnsFor(
        widthDp: Float,
        fontScale: Float,
        itemCount: Int,
        group: ResponsiveGroup,
    ): Int {
        if (itemCount <= 0) return 1
        return when (group) {
            ResponsiveGroup.SEARCH_ENGINES -> when {
                fontScale >= 1.25f -> 2
                widthDp >= 480f -> minOf(4, itemCount)
                else -> 2
            }
            ResponsiveGroup.LOG_LEVELS -> when {
                widthDp >= 480f -> minOf(6, itemCount)
                else -> minOf(3, itemCount)
            }
            ResponsiveGroup.OPTION_MODES -> when {
                fontScale >= 1.25f -> 1
                widthDp >= 480f -> minOf(3, itemCount)
                else -> minOf(2, itemCount)
            }
        }.coerceAtLeast(1)
    }
}

/**
 * Cabecera responsive: botón volver wrapContentWidth (nunca fillMaxWidth) y título con
 * weight(1f), una sola línea y elipsis solo como último recurso.
 */
@Composable
fun ResponsiveScreenHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    backEnabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(cs.surfaceVariant)
                .border(1.dp, cs.outlineVariant, RoundedCornerShape(10.dp))
                .clickable(enabled = backEnabled, role = Role.Button, onClick = onBack)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = "‹ ATRÁS",
                color = if (backEnabled) cs.onSurface else cs.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                text = title,
                color = cs.onBackground,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            subtitle?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        trailing?.invoke()
    }
}

/** Rejilla simétrica de opciones; el llamador decide el contenido de cada celda. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResponsiveOptionGrid(
    group: ResponsiveGroup,
    itemCount: Int,
    modifier: Modifier = Modifier,
    itemContent: @Composable (index: Int) -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = ResponsiveGrid.columnsFor(
            widthDp = maxWidth.value,
            fontScale = LocalDensity.current.fontScale,
            itemCount = itemCount,
            group = group,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            var start = 0
            while (start < itemCount) {
                val end = minOf(start + columns, itemCount)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (index in start until end) {
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { itemContent(index) }
                    }
                    repeat(columns - (end - start)) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
                start = end
            }
        }
    }
}

/** FlowRow para grupos cortos que deben envolver de forma natural. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResponsiveOptionFlow(
    group: ResponsiveGroup,
    itemCount: Int,
    modifier: Modifier = Modifier,
    itemContent: @Composable (index: Int) -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = ResponsiveGrid.columnsFor(
            widthDp = maxWidth.value,
            fontScale = LocalDensity.current.fontScale,
            itemCount = itemCount,
            group = group,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = columns,
        ) {
            for (index in 0 until itemCount) itemContent(index)
        }
    }
}
