package com.copiloto.feature.driving

/**
 * Métricas puras de la pantalla de conducción para garantizar cero scroll y cero desbordamiento
 * en Android 16 vertical. Todos los tamaños están en dp y se calculan con ancho/alto disponibles
 * ya descontados los insets del contenedor principal y el padding lateral/vertical de la pantalla.
 */
data class HomeLayoutMetrics(
    val topCircleDp: Float,
    val topRows: Int,
    val topFirstRowCount: Int,
    val topSecondRowCount: Int,
    val topCellWidthDp: Float,
    val micSizeDp: Float,
    val muteSizeDp: Float,
    val gapDp: Float,
    val bottomGapDp: Float,
    val horizontalPaddingDp: Float,
    val verticalPaddingDp: Float,
    val headerHeightDp: Float,
    val topLabelHeightDp: Float,
    val topBlockHeightDp: Float,
    val middleMinHeightDp: Float,
    val bottomHintHeightDp: Float,
    val bottomBlockHeightDp: Float,
    val requiredHeightDp: Float,
    val contentWidthDp: Float,
    val maxHeightDp: Float,
) {
    val fitsHeight: Boolean get() = requiredHeightDp <= maxHeightDp + 0.01f

    companion object {
        const val HORIZONTAL_PADDING_DP = 16f
        const val VERTICAL_PADDING_DP = 12f
        const val HEADER_HEIGHT_DP = 30f
        const val TOP_MIN_DP = 48f
        const val TOP_MAX_DP = 58f
        const val MIC_MIN_DP = 96f
        const val MIC_MAX_DP = 164f
        const val MUTE_MIN_DP = 64f
        const val MUTE_MAX_DP = 80f
        const val BOTTOM_GAP_DP = 20f
        const val GAP_MIN_DP = 8f
        const val GAP_MAX_DP = 18f

        fun compute(
            maxWidthDp: Float,
            maxHeightDp: Float,
            fontScale: Float,
        ): HomeLayoutMetrics {
            val width = maxWidthDp.coerceAtLeast(280f)
            val height = maxHeightDp.coerceAtLeast(420f)
            val scale = fontScale.coerceIn(0.8f, 2.0f)
            val contentWidth = (width - HORIZONTAL_PADDING_DP * 2f).coerceAtLeast(1f)

            var gap = (GAP_MIN_DP + ((height - 600f) / 300f).coerceIn(0f, 1f) * (GAP_MAX_DP - GAP_MIN_DP))
                .coerceIn(GAP_MIN_DP, GAP_MAX_DP)
            val topRows = if (width < 336f || scale >= 1.35f) 2 else 1
            val topFirst = if (topRows == 1) 5 else 3
            val topSecond = if (topRows == 1) 0 else 2
            var topCellWidth = if (topRows == 1) {
                ((contentWidth - gap * 4f) / 5f).coerceAtLeast(TOP_MIN_DP)
            } else {
                ((contentWidth - gap * 2f) / 3f).coerceAtLeast(TOP_MIN_DP)
            }

            val heightFactor = ((height - 600f) / 300f).coerceIn(0f, 1f)
            var mic = (MIC_MIN_DP + heightFactor * (MIC_MAX_DP - MIC_MIN_DP)).coerceIn(MIC_MIN_DP, MIC_MAX_DP)
            // El Mic y Silencio comparten fila inferior: nunca deben superar el ancho útil.
            mic = minOf(mic, (contentWidth - MUTE_MIN_DP - BOTTOM_GAP_DP).coerceAtLeast(MIC_MIN_DP))

            var mute = (mic * 0.5f).coerceIn(MUTE_MIN_DP, MUTE_MAX_DP)
            mute = minOf(mute, mic / 1.5f).coerceAtLeast(MUTE_MIN_DP)

            var top = (contentWidth / (5f * 1.15f) - gap * 0.2f).coerceIn(TOP_MIN_DP, TOP_MAX_DP)
            top = minOf(top, mute - 8f, TOP_MAX_DP).coerceAtLeast(TOP_MIN_DP)

            val labelHeight = 16f * scale + 4f
            var middleMin = 136f * scale
            val hint = if (height >= 660f) 18f * scale else 0f

            fun build(): HomeLayoutMetrics {
                val topBlock = topRows * (top + labelHeight) + (topRows - 1) * 6f
                val bottomBlock = maxOf(mic, mute) + hint
                val required = VERTICAL_PADDING_DP * 2f + HEADER_HEIGHT_DP + topBlock +
                    gap + middleMin + gap + bottomBlock
                return HomeLayoutMetrics(
                    topCircleDp = top,
                    topRows = topRows,
                    topFirstRowCount = topFirst,
                    topSecondRowCount = topSecond,
                    topCellWidthDp = topCellWidth,
                    micSizeDp = mic,
                    muteSizeDp = mute,
                    gapDp = gap,
                    bottomGapDp = BOTTOM_GAP_DP,
                    horizontalPaddingDp = HORIZONTAL_PADDING_DP,
                    verticalPaddingDp = VERTICAL_PADDING_DP,
                    headerHeightDp = HEADER_HEIGHT_DP,
                    topLabelHeightDp = labelHeight,
                    topBlockHeightDp = topBlock,
                    middleMinHeightDp = middleMin,
                    bottomHintHeightDp = hint,
                    bottomBlockHeightDp = bottomBlock,
                    requiredHeightDp = required,
                    contentWidthDp = contentWidth,
                    maxHeightDp = maxHeightDp,
                )
            }

            var metrics = build()
            // Si una pantalla es aún más baja que el mínimo nominal, reduce primero el Mic,
            // luego los gaps y por último el bloque central manteniendo siempre la jerarquía.
            while (metrics.requiredHeightDp > maxHeightDp && mic > MIC_MIN_DP) {
                mic = (mic - 4f).coerceAtLeast(MIC_MIN_DP)
                mute = minOf((mic * 0.5f).coerceIn(MUTE_MIN_DP, MUTE_MAX_DP), mic / 1.5f).coerceAtLeast(MUTE_MIN_DP)
                top = minOf(top, mute - 8f, TOP_MAX_DP).coerceAtLeast(TOP_MIN_DP)
                metrics = build()
            }
            while (metrics.requiredHeightDp > maxHeightDp && gap > GAP_MIN_DP) {
                gap = (gap - 1f).coerceAtLeast(GAP_MIN_DP)
                topCellWidth = if (topRows == 1) {
                    ((contentWidth - gap * 4f) / 5f).coerceAtLeast(TOP_MIN_DP)
                } else {
                    ((contentWidth - gap * 2f) / 3f).coerceAtLeast(TOP_MIN_DP)
                }
                metrics = build()
            }
            if (metrics.requiredHeightDp > maxHeightDp) {
                val fixed = VERTICAL_PADDING_DP * 2f + HEADER_HEIGHT_DP + metrics.topBlockHeightDp +
                    metrics.gapDp * 2f + metrics.bottomBlockHeightDp
                middleMin = (maxHeightDp - fixed).coerceAtLeast(1f)
                metrics = build()
            }
            return metrics
        }
    }
}
