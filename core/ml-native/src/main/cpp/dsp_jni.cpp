#include <jni.h>

#include <vector>

#include "dsp_utils.h"
#include "jni_functions.h"

extern "C" JNIEXPORT void JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeBiquadBandpass(
    JNIEnv* env, jobject, jfloatArray jSamples, jdouble sampleRate, jdouble lowHz, jdouble highHz, jdouble q) {
  if (jSamples == nullptr) return;
  const jsize n = env->GetArrayLength(jSamples);
  if (n <= 0) return;
  std::vector<float> buffer(static_cast<size_t>(n));
  env->GetFloatArrayRegion(jSamples, 0, n, buffer.data());
  copiloto::dsp::biquadBandpassInPlace(buffer.data(), buffer.size(), sampleRate, lowHz, highHz, q);
  env->SetFloatArrayRegion(jSamples, 0, n, buffer.data());
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeRms(JNIEnv* env, jobject, jfloatArray jSamples) {
  if (jSamples == nullptr) return 0.0;
  const jsize n = env->GetArrayLength(jSamples);
  if (n <= 0) return 0.0;
  std::vector<float> buffer(static_cast<size_t>(n));
  env->GetFloatArrayRegion(jSamples, 0, n, buffer.data());
  return copiloto::dsp::rms(buffer.data(), buffer.size());
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeResample(
    JNIEnv* env, jobject, jfloatArray jSamples, jint inRate, jint outRate) {
  if (jSamples == nullptr || inRate <= 0 || outRate <= 0) return nullptr;
  const jsize n = env->GetArrayLength(jSamples);
  if (n <= 0) return env->NewFloatArray(0);
  std::vector<float> input(static_cast<size_t>(n));
  env->GetFloatArrayRegion(jSamples, 0, n, input.data());
  std::vector<float> output;
  copiloto::dsp::resampleLinear(input.data(), input.size(), inRate, outRate, output);
  jfloatArray result = env->NewFloatArray(static_cast<jsize>(output.size()));
  if (result != nullptr && !output.empty()) {
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(output.size()), output.data());
  }
  return result;
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeGoertzelPower(
    JNIEnv* env, jobject, jfloatArray jSamples, jdouble sampleRate, jdouble freqHz) {
  if (jSamples == nullptr) return 0.0;
  const jsize n = env->GetArrayLength(jSamples);
  if (n <= 0) return 0.0;
  std::vector<float> buffer(static_cast<size_t>(n));
  env->GetFloatArrayRegion(jSamples, 0, n, buffer.data());
  return copiloto::dsp::goertzelPower(buffer.data(), buffer.size(), sampleRate, freqHz);
}
