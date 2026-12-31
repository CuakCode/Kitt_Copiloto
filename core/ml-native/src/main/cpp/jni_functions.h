#pragma once

#include <jni.h>

// Declaraciones de todos los metodos JNI propios con los nombres manglados exactos que
// genera Kotlin (incluyendo `_00024Companion` para los metodos de companion object).
// Se usan tanto para exportar los simbolos Java_* como para la tabla RegisterNatives de
// JNI_OnLoad, garantizando que cualquier firma incorrecta falle al cargar la libreria.

extern "C" {

JNIEXPORT void JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeBiquadBandpass(
    JNIEnv* env, jobject thiz, jfloatArray jSamples, jdouble sampleRate, jdouble lowHz,
    jdouble highHz, jdouble q);
JNIEXPORT jdouble JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeRms(JNIEnv* env, jobject thiz, jfloatArray jSamples);
JNIEXPORT jfloatArray JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeResample(
    JNIEnv* env, jobject thiz, jfloatArray jSamples, jint inRate, jint outRate);
JNIEXPORT jdouble JNICALL
Java_com_copiloto_core_mlnative_NativeDsp_nativeGoertzelPower(
    JNIEnv* env, jobject thiz, jfloatArray jSamples, jdouble sampleRate, jdouble freqHz);

JNIEXPORT jlong JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_00024Companion_nativeCreate(
    JNIEnv* env, jobject thiz, jstring jModelPath);
JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_00024Companion_nativeLastError(
    JNIEnv* env, jobject thiz);
JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_nativeTranscribe(
    JNIEnv* env, jobject thiz, jlong handlePtr, jfloatArray jSamples, jint sampleRate, jint threads,
    jstring jLanguage, jstring jInitialPrompt, jfloat temperature, jboolean noTimestamps, jint beamSize,
    jint audioCtx);
JNIEXPORT void JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_nativeRelease(
    JNIEnv* env, jobject thiz, jlong handlePtr);
JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_WhisperNative_nativeLastError(JNIEnv* env, jobject thiz);

JNIEXPORT jlong JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeCreate(
    JNIEnv* env, jobject thiz, jstring jModelPath, jstring jTokensPath, jstring jLexiconPath,
    jstring jDataDir, jint numThreads);
JNIEXPORT jint JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeSampleRate(
    JNIEnv* env, jobject thiz, jlong handlePtr);
JNIEXPORT jint JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeNumSpeakers(
    JNIEnv* env, jobject thiz, jlong handlePtr);
JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_00024Companion_nativeLastError(
    JNIEnv* env, jobject thiz);
JNIEXPORT jfloatArray JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeSynthesize(
    JNIEnv* env, jobject thiz, jlong handlePtr, jstring jText, jint speakerId, jfloat speed);
JNIEXPORT void JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeRelease(
    JNIEnv* env, jobject thiz, jlong handlePtr);
JNIEXPORT jstring JNICALL
Java_com_copiloto_core_mlnative_SherpaTtsNative_nativeLastError(JNIEnv* env, jobject thiz);

}  // extern "C"
