#include "dsp_utils.h"

#include <algorithm>
#include <cmath>

namespace copiloto::dsp {

double rms(const float* x, size_t n) {
  if (x == nullptr || n == 0) return 0.0;
  double sum = 0.0;
  for (size_t i = 0; i < n; ++i) {
    const double v = static_cast<double>(x[i]);
    sum += v * v;
  }
  return std::sqrt(sum / static_cast<double>(n));
}

void resampleLinear(const float* in, size_t inCount, int inRate, int outRate, std::vector<float>& out) {
  if (in == nullptr || inCount == 0 || inRate <= 0 || outRate <= 0) {
    out.clear();
    return;
  }
  if (inRate == outRate) {
    out.assign(in, in + inCount);
    return;
  }
  const double ratio = static_cast<double>(inRate) / static_cast<double>(outRate);
  const size_t outCount = static_cast<size_t>(std::llround(static_cast<double>(inCount) / ratio));
  out.resize(outCount);
  for (size_t i = 0; i < outCount; ++i) {
    const double srcPos = static_cast<double>(i) * ratio;
    const size_t idx = static_cast<size_t>(srcPos);
    const double frac = srcPos - static_cast<double>(idx);
    const float a = in[idx < inCount ? idx : inCount - 1];
    const float b = in[(idx + 1) < inCount ? (idx + 1) : inCount - 1];
    out[i] = static_cast<float>(static_cast<double>(a) * (1.0 - frac) + static_cast<double>(b) * frac);
  }
}

void biquadBandpassInPlace(float* x, size_t n, double sampleRate, double lowHz, double highHz, double q) {
  if (x == nullptr || n == 0 || sampleRate <= 0.0) return;
  const double nyquist = sampleRate * 0.5;
  const double low = std::clamp(lowHz, 10.0, nyquist * 0.95);
  const double high = std::clamp(highHz, low + 1.0, nyquist * 0.98);
  const double center = std::sqrt(low * high);
  const double quality = q > 0.0 ? q : std::clamp(center / (high - low), 0.3, 12.0);
  const double w0 = 2.0 * M_PI * center / sampleRate;
  const double alpha = std::sin(w0) / (2.0 * quality);
  const double cosW0 = std::cos(w0);
  const double a0 = 1.0 + alpha;
  const double b0 = alpha / a0;
  const double b1 = 0.0;
  const double b2 = -alpha / a0;
  const double a1 = (-2.0 * cosW0) / a0;
  const double a2 = (1.0 - alpha) / a0;

  double z1 = 0.0;
  double z2 = 0.0;
  for (size_t i = 0; i < n; ++i) {
    const double input = static_cast<double>(x[i]);
    const double y = b0 * input + z1;
    z1 = b1 * input - a1 * y + z2;
    z2 = b2 * input - a2 * y;
    x[i] = static_cast<float>(y);
  }
}

double goertzelPower(const float* x, size_t n, double sampleRate, double freqHz) {
  if (x == nullptr || n == 0 || sampleRate <= 0.0) return 0.0;
  const double omega = 2.0 * M_PI * freqHz / sampleRate;
  const double coeff = 2.0 * std::cos(omega);
  double s0 = 0.0;
  double s1 = 0.0;
  double s2 = 0.0;
  for (size_t i = 0; i < n; ++i) {
    s0 = static_cast<double>(x[i]) + coeff * s1 - s2;
    s2 = s1;
    s1 = s0;
  }
  const double power = s1 * s1 + s2 * s2 - coeff * s1 * s2;
  return power / static_cast<double>(n * n);
}

}  // namespace copiloto::dsp
