package com.copiloto.core.ml

/**
 * Segmentador de voz sobre probabilidades de Silero VAD (ventanas de 32 ms a 16 kHz).
 * Corta tras `silenceMs` de silencio, limita a `maxListenMs` y no marca fin con voz
 * si nunca hubo `minSpeechMs` de habla real (permite cancelar sin despertar al STT).
 */
class VadSegmenter(
    private val frameMs: Int = 32,
    private val threshold: Double = 0.5,
    private val negativeThreshold: Double = 0.35,
    private val silenceMs: Int = 700,
    private val minSpeechMs: Int = 200,
    private val maxListenMs: Int = 8000,
) {
    enum class Event {
        NONE,
        SPEECH_STARTED,
        SPEECH_ENDED,
        SILENCE_TIMEOUT,
        MAX_LENGTH_REACHED,
    }

    data class Update(
        val event: Event,
        val elapsedMs: Int,
        val speechMs: Int,
        val trailingSilenceMs: Int,
        val isSpeaking: Boolean,
    ) {
        val finished: Boolean get() = event == Event.SPEECH_ENDED || event == Event.SILENCE_TIMEOUT || event == Event.MAX_LENGTH_REACHED
    }

    private var elapsedMs = 0
    private var speechMs = 0
    private var trailingSilenceMs = 0
    private var started = false
    private var speaking = false
    private var finished = false

    fun reset() {
        elapsedMs = 0
        speechMs = 0
        trailingSilenceMs = 0
        started = false
        speaking = false
        finished = false
    }

    fun update(probability: Double): Update {
        if (finished) return Update(Event.NONE, elapsedMs, speechMs, trailingSilenceMs, speaking)
        elapsedMs += frameMs

        // Histéresis: para empezar hace falta superar `threshold`; para seguir hablando basta
        // con no caer por debajo de `negativeThreshold`.
        val voiced = if (speaking) probability >= negativeThreshold else probability >= threshold
        if (voiced) {
            speechMs += frameMs
            trailingSilenceMs = 0
        } else {
            trailingSilenceMs += frameMs
        }

        var event = Event.NONE
        if (!started && speechMs >= minSpeechMs) {
            started = true
            speaking = true
            event = Event.SPEECH_STARTED
        } else if (started && !voiced && trailingSilenceMs >= silenceMs) {
            speaking = false
            finished = true
            event = Event.SPEECH_ENDED
        } else if (started && elapsedMs >= maxListenMs) {
            speaking = false
            finished = true
            event = Event.MAX_LENGTH_REACHED
        } else if (!started && elapsedMs >= maxListenMs) {
            speaking = false
            finished = true
            event = Event.SILENCE_TIMEOUT
        }
        return Update(event, elapsedMs, speechMs, trailingSilenceMs, speaking)
    }

    fun hasSpeech(): Boolean = started

    fun isFinished(): Boolean = finished

    /** Muestras de audio a conservar desde el inicio de la ventana de escucha. */
    fun elapsedSamples(sampleRate: Int = 16000): Int = elapsedMs * sampleRate / 1000
}
