#pragma once

#include <cstddef>
#include <vector>

namespace copiloto::dsp {

/** RMS de una senal float. */
double rms(const float* x, size_t n);

/** Remuestreo lineal sin dependencias externas (se usa antes de Whisper si el PCM no es 16 kHz). */
void resampleLinear(const float* in, size_t inCount, int inRate, int outRate, std::vector<float>& out);

/**
 * Filtro biquad paso banda RBJ (ganancia constante en el pico), in-place, sin asignaciones.
 * Mismo contrato que `BiquadFilter.bandPass` en Kotlin para mantener paridad de resultados.
 */
void biquadBandpassInPlace(float* x, size_t n, double sampleRate, double lowHz, double highHz, double q);

/** Energia (suma de cuadrados) por banda mediante Goertzel; util para diagnostico y tests. */
double goertzelPower(const float* x, size_t n, double sampleRate, double freqHz);

}  // namespace copiloto::dsp
