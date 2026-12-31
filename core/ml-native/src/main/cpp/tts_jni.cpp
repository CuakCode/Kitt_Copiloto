#include <jni.h>

#include <algorithm>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>

#include "jni_functions.h"
#include "sherpa-onnx/csrc/offline-tts.h"

namespace {

thread_local std::string g_lastError;

struct TtsHandle {
  std::unique_ptr<sherpa_onnx::OfflineTts> tts;
  int32_t sampleRate = 0;
  int32_t numSpeakers = 0;
  std::mutex mutex;
};

std::string toUtf8(JNIEnv* env, jstring value) {
  if (value == nullptr) return {};
  const char* chars = env->GetStringUTFChars(value, nullptr);
  if (chars == nullptr) return {};
  std::string out(chars);
  env->ReleaseStringUTFChars(value, chars);
  return out;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeCreate(
    JNIEnv* env, jobject, jstring jModelPath, jstring jTokensPath, jstring jLexiconPath,
    jstring jDataDir, jint numThreads) {
  try {
    const std::string modelPath = toUtf8(env, jModelPath);
    const std::string tokensPath = toUtf8(env, jTokensPath);
    const std::string lexiconPath = toUtf8(env, jLexiconPath);
    const std::string dataDir = toUtf8(env, jDataDir);
    if (modelPath.empty() || tokensPath.empty()) {
      g_lastError = "Modelo o tokens de Piper vacios";
      return 0;
    }
    sherpa_onnx::OfflineTtsConfig config;
    config.model.vits.model = modelPath;
    config.model.vits.tokens = tokensPath;
    config.model.vits.lexicon = lexiconPath;
    config.model.vits.data_dir = dataDir;
    config.model.num_threads = std::max(1, static_cast<int>(numThreads));
    config.model.debug = false;
    config.model.provider = "cpu";
    config.max_num_sentences = 1;
    config.silence_scale = 0.2f;
    if (!config.Validate()) {
      g_lastError = "Configuracion Piper invalida (revisa .onnx, tokens.txt y espeak-ng-data)";
      return 0;
    }
    auto* handle = new TtsHandle();
    handle->tts = std::make_unique<sherpa_onnx::OfflineTts>(config);
    handle->sampleRate = handle->tts->SampleRate();
    handle->numSpeakers = handle->tts->NumSpeakers();
    if (handle->sampleRate <= 0) {
      delete handle;
      g_lastError = "Sample rate de Piper invalido";
      return 0;
    }
    return reinterpret_cast<jlong>(handle);
  } catch (const std::exception& e) {
    g_lastError = std::string("Excepcion creando Piper TTS: ") + e.what();
    return 0;
  } catch (...) {
    g_lastError = "Error desconocido creando Piper TTS";
    return 0;
  }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeSampleRate(
    JNIEnv*, jobject, jlong handlePtr) {
  auto* handle = reinterpret_cast<TtsHandle*>(handlePtr);
  return handle == nullptr ? 0 : handle->sampleRate;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeNumSpeakers(
    JNIEnv*, jobject, jlong handlePtr) {
  auto* handle = reinterpret_cast<TtsHandle*>(handlePtr);
  return handle == nullptr ? 0 : handle->numSpeakers;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeSynthesize(
    JNIEnv* env, jobject, jlong handlePtr, jstring jText, jint speakerId, jfloat speed) {
  auto* handle = reinterpret_cast<TtsHandle*>(handlePtr);
  if (handle == nullptr || handle->tts == nullptr) {
    g_lastError = "Motor Piper no inicializado";
    return nullptr;
  }
  try {
    const std::string text = toUtf8(env, jText);
    if (text.empty()) {
      g_lastError = "Texto vacio para TTS";
      return nullptr;
    }
    std::lock_guard<std::mutex> lock(handle->mutex);
    sherpa_onnx::GenerationConfig gen;
    gen.sid = std::max(0, static_cast<int>(speakerId));
    gen.speed = speed > 0.1f ? speed : 1.0f;
    gen.silence_scale = 0.2f;
    sherpa_onnx::GeneratedAudio audio = handle->tts->Generate(text, gen);
    if (audio.samples.empty()) {
      g_lastError = "Piper no genero audio";
      return nullptr;
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(audio.samples.size()));
    if (result == nullptr) {
      g_lastError = "Sin memoria para devolver audio TTS";
      return nullptr;
    }
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(audio.samples.size()), audio.samples.data());
    return result;
  } catch (const std::exception& e) {
    g_lastError = std::string("Excepcion sintetizando voz: ") + e.what();
    return nullptr;
  } catch (...) {
    g_lastError = "Error desconocido sintetizando voz";
    return nullptr;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeRelease(JNIEnv*, jobject, jlong handlePtr) {
  auto* handle = reinterpret_cast<TtsHandle*>(handlePtr);
  if (handle == nullptr) return;
  {
    std::lock_guard<std::mutex> lock(handle->mutex);
    handle->tts.reset();
  }
  delete handle;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeLastError(JNIEnv* env, jobject) {
  return env->NewStringUTF(g_lastError.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeLastError(
    JNIEnv* env, jobject) {
  return env->NewStringUTF(g_lastError.c_str());
}
