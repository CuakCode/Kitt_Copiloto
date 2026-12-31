cmake_minimum_required(VERSION 3.22.1)
project(copiloto_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Limita la concurrencia de Ninja en contenedores de 4 GB / 2 CPU aunque Gradle ignore
# CMAKE_BUILD_PARALLEL_LEVEL (pools nativos de CMake + Ninja).
set(CMAKE_JOB_POOLS "compile=2;link=1")
set(CMAKE_JOB_POOL_COMPILE compile)
set(CMAKE_JOB_POOL_LINK link)

# API 36: segmentos ELF alineados a páginas de 16 KB.
add_link_options(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)

set(SHERPA_DEPS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/sherpa-deps")
set(FETCHCONTENT_SOURCE_DIR_KALDI_NATIVE_FBANK "${SHERPA_DEPS}/kaldi-native-fbank" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_KALDI_NATIVE_IO "${SHERPA_DEPS}/kaldi-native-io" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_KISSFFT "${SHERPA_DEPS}/kissfft" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_OPENFST "${SHERPA_DEPS}/openfst" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_UTF8PROC "${SHERPA_DEPS}/utf8proc" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_KALDIFST "${SHERPA_DEPS}/kaldifst" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_KALDI_DECODER "${SHERPA_DEPS}/kaldi-decoder" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_KALDI_HMM_GMM "${SHERPA_DEPS}/kaldi-hmm-gmm" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_JSON "${SHERPA_DEPS}/json" CACHE PATH "" FORCE)
set("FETCHCONTENT_SOURCE_DIR_SIMPLE-SENTENCEPIECE" "${SHERPA_DEPS}/simple-sentencepiece" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_ESPEAK_NG "${SHERPA_DEPS}/espeak-ng" CACHE PATH "" FORCE)
set(FETCHCONTENT_SOURCE_DIR_PIPER_PHONEMIZE "${SHERPA_DEPS}/piper-phonemize" CACHE PATH "" FORCE)

# ONNX Runtime 1.31.0 compartido con la dependencia Gradle onnxruntime-android.
# Se enlaza contra libonnxruntime.so del AAR (misma version que usa el codigo Java).
set(ORT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/onnxruntime")
set(ENV{SHERPA_ONNXRUNTIME_INCLUDE_DIR} "${ORT_ROOT}/headers")
set(ENV{SHERPA_ONNXRUNTIME_LIB_DIR} "${ORT_ROOT}/jni/arm64-v8a")

# ---------------------------------------------------------------- whisper.cpp
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2 OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/whisper.cpp EXCLUDE_FROM_ALL)

# --------------------------------------------------------------- sherpa-onnx
set(SHERPA_ONNX_ENABLE_TTS ON CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_WEBSOCKET OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_PORTAUDIO OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_TESTS OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_CHECK OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_PYTHON OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_JNI OFF CACHE BOOL "" FORCE)
# Con C_API=OFF, sherpa-onnx fuerza JNI=ON en Android y genera libsherpa-onnx-jni.so
# (innecesario: usamos nuestro propio puente tts_jni.cpp). C_API=ON evita ese .so extra.
set(SHERPA_ONNX_ENABLE_C_API ON CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_BINARY OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_GPU OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_RKNN OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_AXERA OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_AXCL OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_ASCEND_NPU OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_QNN OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_WASM OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_SANITIZER OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_USE_PRE_INSTALLED_ONNXRUNTIME_IF_AVAILABLE ON CACHE BOOL "" FORCE)
set(SHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_EPSEAK_NG_EXE OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/sherpa-onnx EXCLUDE_FROM_ALL)

# ------------------------------------------------------------- libreria JNI
add_library(copiloto_native SHARED
    dsp_utils.cpp
    dsp_jni.cpp
    whisper_jni.cpp
    tts_jni.cpp
    jni_registration.cpp
)

target_include_directories(copiloto_native PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/whisper.cpp/include
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/whisper.cpp/ggml/include
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/sherpa-onnx
    ${ORT_ROOT}/headers
)

# AGP compila incluso :app:assembleDebug con CMAKE_BUILD_TYPE=Release; whisper/ggml ya usan -O3.
# Forzamos -O3 también en el puente JNI y mantenemos ARMv8.0 genérico (sin +dotprod) para evitar SIGILL.
target_compile_options(copiloto_native PRIVATE -O3 -fexceptions -frtti -Wall -Wextra -Wno-unused-parameter)

target_link_libraries(copiloto_native PRIVATE
    whisper
    sherpa-onnx-core
    android
    log
)
