#include <jni.h>
#include <android/log.h>

#include "jni_functions.h"

namespace {

constexpr const char* kTag = "CopilotoNative";

#define COPILOTO_JNI_METHOD(name, signature, function) \
  { const_cast<char*>(name), const_cast<char*>(signature), reinterpret_cast<void*>(function) }

bool registerClass(JNIEnv* env, const char* className, const JNINativeMethod* methods, jint count) {
  jclass clazz = env->FindClass(className);
  if (clazz == nullptr) {
    if (env->ExceptionCheck()) env->ExceptionClear();
    __android_log_print(ANDROID_LOG_ERROR, kTag, "JNI_OnLoad: FindClass fallo para %s", className);
    return false;
  }
  const jint rc = env->RegisterNatives(clazz, methods, count);
  env->DeleteLocalRef(clazz);
  if (rc != JNI_OK) {
    if (env->ExceptionCheck()) {
      env->ExceptionDescribe();
      env->ExceptionClear();
    }
    __android_log_print(
        ANDROID_LOG_ERROR, kTag, "JNI_OnLoad: RegisterNatives fallo para %s (rc=%d, metodos=%d)",
        className, static_cast<int>(rc), static_cast<int>(count));
    return false;
  }
  __android_log_print(
      ANDROID_LOG_INFO, kTag, "JNI_OnLoad: %d metodos registrados en %s",
      static_cast<int>(count), className);
  return true;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
  JNIEnv* env = nullptr;
  if (vm == nullptr || vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || env == nullptr) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "JNI_OnLoad: GetEnv fallo");
    return JNI_ERR;
  }

  const JNINativeMethod dspMethods[] = {
      COPILOTO_JNI_METHOD("nativeBiquadBandpass", "([FDDDD)V",
                          Java_com_copiloto_core_mlnative_NativeDsp_nativeBiquadBandpass),
      COPILOTO_JNI_METHOD("nativeRms", "([F)D",
                          Java_com_copiloto_core_mlnative_NativeDsp_nativeRms),
      COPILOTO_JNI_METHOD("nativeResample", "([FII)[F",
                          Java_com_copiloto_core_mlnative_NativeDsp_nativeResample),
      COPILOTO_JNI_METHOD("nativeGoertzelPower", "([FDD)D",
                          Java_com_copiloto_core_mlnative_NativeDsp_nativeGoertzelPower),
  };
  const JNINativeMethod whisperCompanionMethods[] = {
      COPILOTO_JNI_METHOD("nativeCreate", "(Ljava/lang/String;)J",
                          Java_com_copiloto_core_mlnative_WhisperNative_00024Companion_nativeCreate),
      COPILOTO_JNI_METHOD("nativeLastError", "()Ljava/lang/String;",
                          Java_com_copiloto_core_mlnative_WhisperNative_00024Companion_nativeLastError),
  };
  const JNINativeMethod whisperMethods[] = {
      COPILOTO_JNI_METHOD("nativeTranscribe",
                          "(J[FIILjava/lang/String;Ljava/lang/String;FZII)Ljava/lang/String;",
                          Java_com_copiloto_core_mlnative_WhisperNative_nativeTranscribe),
      COPILOTO_JNI_METHOD("nativeRelease", "(J)V",
                          Java_com_copiloto_core_mlnative_WhisperNative_nativeRelease),
      COPILOTO_JNI_METHOD("nativeLastError", "()Ljava/lang/String;",
                          Java_com_copiloto_core_mlnative_WhisperNative_nativeLastError),
  };
  const JNINativeMethod sherpaCompanionMethods[] = {
      COPILOTO_JNI_METHOD("nativeCreate",
                          "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)J",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeCreate),
      COPILOTO_JNI_METHOD("nativeSampleRate", "(J)I",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeSampleRate),
      COPILOTO_JNI_METHOD("nativeNumSpeakers", "(J)I",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeNumSpeakers),
      COPILOTO_JNI_METHOD("nativeLastError", "()Ljava/lang/String;",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeLastError),
  };
  const JNINativeMethod sherpaMethods[] = {
      COPILOTO_JNI_METHOD("nativeSynthesize", "(JLjava/lang/String;IF)[F",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeSynthesize),
      COPILOTO_JNI_METHOD("nativeRelease", "(J)V",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeRelease),
      COPILOTO_JNI_METHOD("nativeLastError", "()Ljava/lang/String;",
                          Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeLastError),
  };

  const bool ok =
      registerClass(env, "com/copiloto/core/mlnative/NativeDsp", dspMethods,
                    static_cast<jint>(sizeof(dspMethods) / sizeof(dspMethods[0]))) &&
      registerClass(env, "com/copiloto/core/mlnative/WhisperNative$Companion",
                    whisperCompanionMethods,
                    static_cast<jint>(sizeof(whisperCompanionMethods) / sizeof(whisperCompanionMethods[0]))) &&
      registerClass(env, "com/copiloto/core/mlnative/WhisperNative", whisperMethods,
                    static_cast<jint>(sizeof(whisperMethods) / sizeof(whisperMethods[0]))) &&
      registerClass(env, "com/copiloto/core/mlnative/SherpaTtsNative$Companion",
                    sherpaCompanionMethods,
                    static_cast<jint>(sizeof(sherpaCompanionMethods) / sizeof(sherpaCompanionMethods[0]))) &&
      registerClass(env, "com/copiloto/core/mlnative/SherpaTtsNative", sherpaMethods,
                    static_cast<jint>(sizeof(sherpaMethods) / sizeof(sherpaMethods[0])));
  if (!ok) return JNI_ERR;
  __android_log_print(ANDROID_LOG_INFO, kTag, "JNI_OnLoad: todas las firmas nativas validadas");
  return JNI_VERSION_1_6;
}
