package com.copiloto.core.platform

/** Modo de captura/supresión de ruido para la orden (nunca afecta al PCM de openWakeWord). */
enum class AudioMode(
    val id: String,
    val title: String,
    val description: String,
) {
    STANDARD(
        id = "STANDARD",
        title = "Estándar (alta fidelidad)",
        description = "VOICE_RECOGNITION + HPF 110 Hz.",
    ),
    CAR_NOISE(
        id = "CAR_NOISE",
        title = "Coche (supresión de ruido)",
        description = "VOICE_RECOGNITION + HPF 110 Hz + NoiseSuppressor.",
    ),
    SPEAKER_MUSIC(
        id = "SPEAKER_MUSIC",
        title = "Altavoz/Música (cancelación de eco)",
        description = "VOICE_COMMUNICATION + HPF 110 Hz + NoiseSuppressor y AcousticEchoCanceler si están disponibles.",
    );

    companion object {
        fun fromId(raw: String?): AudioMode = entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: STANDARD
    }
}
