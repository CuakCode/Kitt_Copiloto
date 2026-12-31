#include <jni.h>
#include <whisper.h>

#include <algorithm>
#include <cstring>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

#include "dsp_utils.h"
#include "jni_functions.h"

namespace {

thread_local std::string g_lastError;

struct WhisperHandle {
  whisper_context* ctx = nullptr;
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
Java_com_copiloto_core_mlnative_WhisperNative_00024Companion_nativeCreate(
    JNIEnv* env, jobject, jstring jModelPath) {
  try {
    const std::string modelPath = toUtf8(env, jModelPath);
    if (modelPath.empty()) {
      g_lastError = "Ruta de modelo Whisper vacia";
      return 0;
    }
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = false;
    whisper_context* ctx = whisper_init_from_file_with_params(modelPath.c_str(), cparams);
    if (ctx == nullptr) {
      g_lastError = "whisper_init_from_file_with_params fallo: " + modelPath;
      return 0;
    }
    auto* handle = new WhisperHandle();
    handle->ctx = ctx;
    return reinterpret_cast<jlong>(handle);
  } catch (const std::exception& e) {
    g_lastError = std::string("Excepcion creando contexto Whisper: ") + e.what();
    return 0;
  } catch (...) {
    g_lastError = "Error desconocido creando contexto Whisper";
    return 0;
  }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_nativeTranscribe(
    JNIEnv* env, jobject, jlong handlePtr, jfloatArray jSamples, jint sampleRate, jint threads,
    jstring jLanguage, jstring jInitialPrompt, jfloat temperature, jboolean noTimestamps, jint beamSize,
    jint audioCtx) {
  auto* handle = reinterpret_cast<WhisperHandle*>(handlePtr);
  if (handle == nullptr || handle->ctx == nullptr) {
    g_lastError = "Contexto Whisper no inicializado";
    return nullptr;
  }
  if (jSamples == nullptr) {
    g_lastError = "Audio de entrada nulo";
    return nullptr;
  }
  try {
    const jsize sampleCount = env->GetArrayLength(jSamples);
    if (sampleCount <= 0) {
      g_lastError = "Audio de entrada vacio";
      return nullptr;
    }
    std::vector<float> pcm(static_cast<size_t>(sampleCount));
    env->GetFloatArrayRegion(jSamples, 0, sampleCount, pcm.data());
    if (sampleRate != WHISPER_SAMPLE_RATE) {
      std::vector<float> resampled;
      copiloto::dsp::resampleLinear(pcm.data(), pcm.size(), sampleRate, WHISPER_SAMPLE_RATE, resampled);
      pcm.swap(resampled);
    }
    if (pcm.size() < 1600) {
      g_lastError = "Audio demasiado corto para Whisper (<100 ms)";
      return nullptr;
    }
    std::string language = toUtf8(env, jLanguage);
    if (language.empty()) language = "es";
    if (whisper_lang_id(language.c_str()) < 0) {
      g_lastError = "Idioma Whisper no soportado: " + language;
      return nullptr;
    }
    const std::string initialPrompt = toUtf8(env, jInitialPrompt);

    std::lock_guard<std::mutex> lock(handle->mutex);
    const int beam = std::clamp(static_cast<int>(beamSize), 1, 5);
    whisper_full_params params = beam > 1
        ? whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH)
        : whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = std::max(1, static_cast<int>(threads));
    params.translate = false;
    params.no_context = true;
    params.no_timestamps = noTimestamps != 0;
    params.single_segment = true;
    params.print_special = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.token_timestamps = false;
    params.initial_prompt = initialPrompt.empty() ? nullptr : initialPrompt.c_str();
    params.carry_initial_prompt = false;
    params.language = language.c_str();
    params.detect_language = false;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.temperature = static_cast<float>(temperature);
    // Sin reintentos lentos por temperatura sobre ruido de coche.
    params.temperature_inc = 0.0f;
    params.no_speech_thold = 0.7f;
    if (audioCtx > 0) {
      const int maxCtx = whisper_n_audio_ctx(handle->ctx);
      if (maxCtx > 0) params.audio_ctx = std::min(static_cast<int>(audioCtx), maxCtx);
    }
    if (beam > 1) {
      params.beam_search.beam_size = beam;
      params.greedy.best_of = 1;
    } else {
      params.greedy.best_of = 1;
    }

    const int rc = whisper_full(handle->ctx, params, pcm.data(), static_cast<int>(pcm.size()));
    if (rc != 0) {
      g_lastError = "whisper_full devolvio codigo " + std::to_string(rc);
      return nullptr;
    }
    std::string text;
    const int segments = whisper_full_n_segments(handle->ctx);
    for (int i = 0; i < segments; ++i) {
      const char* segment = whisper_full_get_segment_text(handle->ctx, i);
      if (segment != nullptr) text += segment;
    }
    // Recorta espacios iniciales/finales.
    const auto first = text.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) {
      text.clear();
    } else {
      const auto last = text.find_last_not_of(" \t\r\n");
      text = text.substr(first, last - first + 1);
    }
    return env->NewStringUTF(text.c_str());
  } catch (const std::exception& e) {
    g_lastError = std::string("Excepcion transcribiendo: ") + e.what();
    return nullptr;
  } catch (...) {
    g_lastError = "Error desconocido transcribiendo";
    return nullptr;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_nativeRelease(JNIEnv*, jobject, jlong handlePtr) {
  auto* handle = reinterpret_cast<WhisperHandle*>(handlePtr);
  if (handle == nullptr) return;
  {
    std::lock_guard<std::mutex> lock(handle->mutex);
    if (handle->ctx != nullptr) {
      whisper_free(handle->ctx);
      handle->ctx = nullptr;
    }
  }
  delete handle;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_nativeLastError(JNIEnv* env, jobject) {
  return env->NewStringUTF(g_lastError.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_00024Companion_nativeLastError(JNIEnv* env, jobject) {
  return env->NewStringUTF(g_lastError.c_str());
}
