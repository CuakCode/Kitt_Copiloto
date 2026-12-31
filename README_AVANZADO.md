# Kitt Copiloto — Guía técnica y avanzada

Kitt Copiloto es una app Android **100 % offline** de asistente de conducción por voz. Este documento describe la arquitectura real del repositorio, el pipeline de audio/ML, la configuración, la compilación, la auditoría de privacidad y los eventos de diagnóstico.

Si solo quieres instalar y usar la app, empieza por [`README.md`](README.md).

## 1. Datos base del proyecto

- **Paquete/aplicación:** `com.copiloto` (`applicationId = "com.copiloto"`, `namespace = "com.copiloto"`).
- **Versión:** `versionCode = 2`, `versionName = "1.0.1"`.
- **Android:** `minSdk = 29` (Android 10), `compileSdk = 36`, `targetSdk = 36` (Android 16).
- **ABI:** solo `arm64-v8a` (`abiFilters += "arm64-v8a"`).
- **UI:** Kotlin + Jetpack Compose + Material 3, Navigation 3, Koin 4.2.2, coroutines 1.11.0, serialización Kotlin 1.13.0.
- **Persistencia:** Room 2.8.0 con SQLCipher 4.21.0 y DataStore Preferences 1.3.0.
- **Nativo:** `whisper.cpp`, `sherpa-onnx` 1.13.8 (Piper TTS + espeak-ng), ONNX Runtime 1.31.0 y JNI propio (`libcopiloto_native.so`).
- **Build:** Gradle 9.4.1 (wrapper), AGP 9.2.1, Kotlin 2.5.0, KSP 2.3.16, JDK 21, NDK 30.0.16248370, CMake 3.31.6, build-tools 36.1.0.

## 2. Arquitectura multi-módulo

```text
settings.gradle.kts
├─ :app                         aplicación Android, manifiesto, MainActivity, servicio FGS,
│                               TileService, NFC, CompanionDeviceService, AccessibilityService
├─ :core:common                 AppResult/AppError, AppLogger JSONL, PiiRedactor,
│                               SessionTranscriptStore, SessionSttAudioStore
├─ :core:config                 modelos @Serializable, ConfigValidator y ConfigRepository con hot reload
├─ :core:domain                 Command AST, IntentParser, voz/catálogo, normalización fonética,
│                               ContactMatcher, DrivingStateMachine, ExecuteCommandUseCase
├─ :core:audio                  AudioRecordController, ring buffer, SnrGate, WAV, chime,
│                               VoiceAudioOutput, ActivationListenSequencer, AudioFocusManager, DSP
├─ :core:ml                     pipeline openWakeWord, validador ONNX, Silero VAD, importador SAF,
│                               ThermalGovernor, Whisper STT, Piper TTS, SttModelResolver
├─ :core:ml-native              CMake + JNI: whisper.cpp, sherpa-onnx, DSP C++ y
│                               libcopiloto_native.so
├─ :core:database               Room v3 + SQLCipher + Android Keystore + repositorios
├─ :core:platform               Bluetooth, CDM, NotificationBufferService, contactos,
│                               IntentLauncher, DeepLinkBuilder helpers, SettingsStore, AudioMode
├─ :core:designsystem           AppPalette/KittTheme/LocalAppPalette, ResponsiveScreenHeader,
│                               ResponsiveGrid/ResponsiveOptionGrid/ResponsiveOptionFlow
└─ :feature:*
    ├─ :feature:driving          Home/cockpit circular sin scroll + Comandos de voz
    ├─ :feature:enrollment       grabación de 3–5 tomas y calibración del disparador
    ├─ :feature:settings         paletas, permisos, audio, modelos, coches, alias, privacidad, JSON
    └─ :feature:diagnostics      logs, test WAV offline, permisos/batería, exportación
```

`build-logic` es un build incluido con las convenciones `copiloto.android.application`, `copiloto.android.library` y `copiloto.android.feature`. Las features no conocen `:app`: reciben callbacks y consumen estado de `core:*`.

### Estado y navegación

- `DrivingStateMachine` (en `core:domain`) serializa todas las transiciones con `Mutex` y publica `StateFlow<DrivingState>`.
- Estados: `Idle`, `Armed`, `Beep`, `Listening`, `Transcribing`, `Confirming`, `Acting`, `Cooldown`, `PausedThermal`, `PausedCall`, `Error`.
- `DrivingStatusHolder` expone `StateFlow<DrivingStatus>` a la UI.
- `MainActivity` aloja `NavDisplay` de Navigation 3 con rutas `DrivingRoute`, `CommandsRoute`, `SettingsRoute`, `EnrollmentRoute` y `DiagnosticsRoute`; aplica `WindowInsets.safeDrawing` en el contenedor de navegación.
- La pantalla de inicio (`feature/driving/.../DrivingScreen.kt`) no usa scroll ni `LazyColumn`: es un cockpit de tres bloques con `BoxWithConstraints` raíz y métricas puras `HomeLayoutMetrics.compute(maxWidthDp, maxHeightDp, fontScale)`. La etiqueta visible del estado `Armed` es **«Running»** (antes «Armado»).
- `MainActivity` inicia el servicio con `ServiceStartGate` mediante acciones de `ServiceContract` (`ACTION_ARM`, `ACTION_DISARM`, `ACTION_TRIGGER`, `ACTION_CANCEL`, `ACTION_TOGGLE_MUTE`, `ACTION_TILE_TOGGLE`, `ACTION_NFC_TRIGGER`, `ACTION_COMPANION_ARM`).

### Base de datos Room v3

`CopilotoDatabase` (base `copiloto.db`) contiene:

- `CarProfileEntity` (coches Bluetooth autorizados y sensibilidad).
- `TriggerProfileEntity` y `TriggerSampleEntity` (plantillas del disparador, pipeline y embeddings).
- `PhoneticAliasEntity` (alias de contactos; en v3 añade `contactLookupKey`, `contactPhone` y `contactLabel`).
- `CommandStatEntity` (estadísticas de uso).

Características clave:

- `version = 3` con migraciones explícitas `MIGRATION_1_2` y `MIGRATION_2_3` (`CopilotoMigrations.ALL`), sin borrado destructivo.
- Cifrado SQLCipher; la contraseña aleatoria de 32 bytes se guarda envuelta con AES-256-GCM en Android Keystore (alias `copiloto_db_kek_v1`, preferencias `copiloto_secure`).
- `@Database(exportSchema = true)` y entidades/DAOs en `core:database`.

### DataStore y diseño

- `SettingsStore` usa `PreferenceDataStoreFactory` con archivo `copiloto_settings` y claves: `passenger_mode`, `explicit_call_confirmation`, `save_transcript_ram`, `log_level`, `preferred_stt_mode`, `audio_mode`, `transcribe_chime` (por defecto `true`), `palette_id` y `extra_blocked_packages`.
- `AppPalette` (enum persistido en `palette_id`) ofrece 6 paletas: `OLED_CLASSIC` (por defecto), `AMBER_NIGHT`, `ICE_CYAN`, `RADAR_GREEN`, `NIGHT_VIOLET` y `DAY_HIGH_CONTRAST`. Cada una define tokens semánticos y los 5 colores de los círculos superiores de Home (`panelVoice`, `panelSettings`, `panelDiagnostics`, `panelCommands`, `panelStop`, además de `panelStart`), con contraste ≥ 3:1 frente a fondo/superficie.
- `KittTheme` provee `MaterialTheme` y `LocalAppPalette`; `MainActivity` ajusta las barras del sistema según `palette.isLight`.
- `ResponsiveScreenHeader` mantiene el botón volver `wrapContentWidth`, título `weight(1f)`, una línea y elipsis; `ResponsiveGrid` calcula columnas 2×2/3×2 y `ResponsiveOptionGrid`/`ResponsiveOptionFlow` centran sus celdas.
- La pantalla de inicio incluye iconos vectoriales propios en `feature/driving/src/main/res/drawable/ic_home_*.xml` y los mipmaps adaptativos/clásicos en `app/src/main/res/mipmap-*`.

## 3. Pipeline de audio, ML e inferencia

### 3.1 Captura y ring buffer

- `AudioSessionCoordinator` es el único dueño de `AudioRecord` en producción.
- Formato por defecto (`audio_defaults.json`): 16 kHz, `frameMs = 30`, `hopMs = 10`, ring buffer de 2.0 s, `cooldownMs = 3500`, `noMatchCooldownMs = 550` (mínimo anti-eco `450 ms` tras «No entendí la orden»), `postChimeGuardMs = 80`, `disconnectGraceMs = 30000`, `maxListenMs = 8000`.
- El hilo de audio (`copiloto-audio`) evita asignaciones heap: reutiliza arrays, escribe el ring buffer y actualiza `SnrGate.updateInPlace`.
- La señal del ring buffer se guarda sin filtrar; openWakeWord la lee en bloques de 1280 muestras y la devuelve exactamente a **int16 float32** (`−32768..32767`) sin filtro paso banda.

### 3.2 openWakeWord (dos etapas ONNX)

- Modelos: `melspectrogram.onnx` (`openwakeword_mel`) y `embedding_model.onnx` (`openwakeword_embedding`), pipeline `openwakeword_v1`; no se empaquetan en el APK.
- **Etapa 1 (Mel):** se ejecuta siempre cada 1280 muestras nuevas (80 ms) con 480 muestras de contexto; entrada `[batch, 1760]` FLOAT32 en escala int16; salida `[1,1,8,32]`; transformación `x * 0.1 + 2.0`; buffer circular de 128 tramas inicializado a 1.0 y ventana de últimas 76 tramas.
- **Etapa 2 (Embedding):** entrada `[1,76,32,1]` NHWC; salida `[1,1,1,96]` normalizada L2. Solo se ejecuta si `SnrGate` estuvo abierta en los últimos 100 ms y según el perfil térmico (`triggerHopMs / 80 ms`).
- **SnrGate:** umbral 8 dB por defecto (`snrThresholdDb`), suelo móvil con `snrNoiseFloorAlpha = 0.02`, warmup de 8 tramas (~240 ms) con alfa 0.35, `rmsDb` limitado a `[-70, 0]`, `snrDb` limitado a `[0, 60]`, hangover de 2 tramas y adaptación lenta tras 40 tramas abiertas. Es una compuerta paralela: **no modifica las muestras**.
- **Puntuación:** plantillas secuenciales L×96 y plantilla de centroide alineada por el final; media coseno alineada con tolerancia ±2 pasos; `TriggerVoter` exige `minConsecutiveWindows = 2` (histéresis al 80 %). Umbral por defecto `0.87`; el perfil de coche puede ajustar la sensibilidad.
- **Latencias:** `melMs` y `embMs` se miden y exponen en `DrivingStatus`/`Diagnóstico`, junto a `cosSim`, `templateSim`, `centroidSim`, `snrDb` y `pipelineId`.
- **Enrollment:** 3–5 tomas (recomendado 5), sin normalizar amplitud; voz entre 300 ms y 2 s, clipping rechazado, márgenes de 600 ms antes / 400 ms después; la plantilla se construye con pasos que solapan la palabra y terminan al menos 160 ms después de su inicio. La calibración negativa de 10 s de música es opcional; sin ella se usa `defaultThreshold`. El umbral automático queda en 0.55–0.95 con avisos si el margen es bajo.

### 3.3 Silero VAD

- `silero_vad.onnx` (v5) con entradas `input [1,576]`, `state [2,1,128]`, `sr` int64 y salidas `output [1,1]`, `stateN [2,1,128]`.
- Ventana de 512 muestras + 64 de contexto; `vadThreshold = 0.5`; `vadSilenceMs = 700`; `vadMinSpeechMs = 200`; pre-roll `vadPreRollMs = 400` y post-roll `vadPostRollMs = 450`. Si no hay voz real no se invoca Whisper.

### 3.4 Modos de captura y preprocesado

`AudioMode` (persistido en `audio_mode`; afecta solo a la captura de la orden, nunca al PCM crudo de openWakeWord):

| Modo | AudioSource | Efectos | Descripción en la app |
|---|---|---|---|
| `STANDARD` | `VOICE_RECOGNITION` | HPF 110 Hz | Estándar (alta fidelidad) |
| `CAR_NOISE` | `VOICE_RECOGNITION` | HPF 110 Hz + `NoiseSuppressor` si disponible | Coche (supresión de ruido) |
| `SPEAKER_MUSIC` | `VOICE_COMMUNICATION` | HPF 110 Hz + `NoiseSuppressor` + `AcousticEchoCanceler` si disponibles | Altavoz/Música (cancelación de eco) |

- `NoiseSuppressor` y `AcousticEchoCanceler` solo se habilitan durante la captura de la orden; el `audioSource` por defecto viene de `captureAudioSource = "VOICE_RECOGNITION"`.
- `WhisperAudioPreprocessor` se aplica únicamente a la copia enviada a Whisper:
  - HPF Butterworth de 2.º orden (`Q = 1/√2`, `110 Hz` por defecto, configurable y desactivable con `0`).
  - Eliminación de componente DC.
  - Ganancia suave hacia pico `0.85`, máximo `6×`; no amplifica silencio puro (`RMS < 0.002`).
  - Gate de ruido: con RMS por debajo de `0.006` limita la ganancia a `2×` (`whisperNoiseGateRms` / `whisperNoiseMaxGain` en `audio_defaults.json`).
  - Devuelve métricas `rmsDb`, `peak`, `gainApplied`, `clippedSamples`, `hpfEnabled` y `hpfCutoffHz` para logs/diagnóstico.

### 3.5 Whisper STT

- Motor `whisper.cpp` envuelto por JNI en `libcopiloto_native.so`; modelos GGML importados por SAF (`whisper_fast`: `ggml-base-q5_1.bin`; `whisper_accurate`: `ggml-small-q8_0.bin`).
- `WhisperDecodePlanner` calcula el plan antes de JNI:
  - `audioCtx = ceil(((duraciónSec + 1.5) * 50) / 64) * 64`, acotado a `256..1500` (múltiplos de 64; 50 frames/s).
  - `beamSize` en `1..5` (catálogo usa `1`); `temperatureIncrement = 0.0f`; `noTimestamps` configurable (`true` por defecto), `singleSegment = true`, `noContext = true`.
- `whisper_jni.cpp` fija `language = "es"` por defecto, `translate = false`, `suppress_blank = true`, `suppress_nst = true`, `temperature_inc = 0.0f`, `no_speech_thold = 0.7f`, `initial_prompt` del catálogo, `audio_ctx` dinámico y modo greedy (beam 1) o beam search (beam > 1). `WhisperTranscriptSanitizer.clean()` elimina repeticiones exactas de frases cortas alucinadas.
- `ThermalGovernor` aplica los perfiles de `audio_defaults.json`:
  - `NORMAL` (thermal ≤ 2): tier `ACCURATE`, 4 hilos, hop 80 ms.
  - `WARM` (≤ 3): tier `FAST`, 2 hilos, hop 160 ms.
  - `HOT` (≤ 4): tier `FAST`, 1 hilo, captura pausada.
  - `CRITICAL` (≤ 6): tier `FAST`, 1 hilo, captura pausada.
- `SttModelResolver` resuelve la preferencia del usuario (`AUTO`, `FAST`, `ACCURATE`) con fallback al modelo alternativo instalado y emite `WARN STT_FALLBACK`. `EffectiveSttModel` calcula el modelo realmente disponible (`whisper_fast`/`whisper_accurate`) para mostrarlo en Home y en el estado en lugar de «Modelo: ninguno».
- CMake compila con C++17, `-O3` en el puente JNI y en whisper/ggml, sin `+dotprod` (ARMv8.0 seguro) y enlaza con `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384` para páginas de 16 KB. Los trabajos nativos se limitan con `CMAKE_JOB_POOLS` (`compile=2`, `link=1`) y `-DANDROID_STL=c++_static`.
- Catálogo fija `whisper_fast.maxThreads = 4`, `whisper_accurate.maxThreads = 4`, `language = "es"`, `temperature = 0.0`, `noTimestamps = true`, `useDynamicAudioCtx = true`, `minAudioCtx = 256`, `maxAudioCtx = 1500`, `beamSize = 1` y el `initialPrompt` común de comandos.

### 3.6 Chime de activación (antes de grabar)

- `ConfirmationToneGenerator`: PCM16 mono a 16 kHz, **460 ms** totales = 80 ms de pre-roll + 90 ms de 880 Hz + 110 ms de 1320 Hz + 180 ms de cola de silencio; amplitud `0.60`, fades de 8 ms y relleno de silencio hasta `minBufferSize`.
- `VoiceAudioOutput` unifica la salida con Piper TTS: `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` + `CONTENT_TYPE_SPEECH`, `MODE_STREAM`, mono PCM16 y buffer `max(minBufferSize, sampleRate / 5 * 2)`. `ConfirmationTonePlayer` usa `setVolume(1f)`, orden `play() → write(..., WRITE_BLOCKING)` por bloques, comprobación de escrituras negativas, espera real de drenaje por `playbackHeadPosition` acotada y `stop()`/`release()` en `finally`.
- `ActivationListenSequencer` ordena la activación inicial (palabra disparadora o botón Mic; NFC usa `triggerSource="nfc_trigger"`): `stopWakeWord` → chime drenado en `Dispatchers.IO` → `postChimeGuardMs` (80 ms por defecto, validado `0..300 ms`) → `resetVadAndPreRoll` (Silero VAD + `AudioRingBuffer`/pre-roll/SNR) → `startCaptureForSpeech()`. El chime ya **no** se reproduce en `SPEECH_CAPTURED` ni al pasar a `TRANSCRIBING`; las ventanas secundarias de confirmación sí/no no suenan.
- `TranscriptionChimePolicy` decide solo por ajuste activo, cancelación y llamada activa (ya no depende de `hadSpeech`). Si `ACTION_CANCEL` o un cambio de estado llega durante el chime o el guard, no se abre la captura ni se transcribe; si no hay voz tras el chime, el timeout de silencio normal sigue igual. El ajuste visible es **Sonido al activar el micrófono** (clave DataStore `transcribe_chime`, activado por defecto) y se puede probar con **PROBAR** en Ajustes, que muestra el diagnóstico de volumen/resultado.
- `AUDIO/STT_START_CHIME` registra `phase="listen_start"`, `triggerSource`, `played`, `durationMs`, `chimeWaitMs`, `postChimeGuardMs`, `pcmPeak`, `pcmRms`, `minBufferBytes`, `bufferBytes`, `bytesWritten`, `headFinal`, `audioMode`, `streamVolume`, `maxVolume`, `usage`, `contentType`, `reason` y `error`, antes de `CAPTURE_STARTED`.

### 3.7 Piper TTS offline

- `sherpa-onnx` 1.13.8 compilado estáticamente en `libcopiloto_native.so`, con `piper-phonemize` y `espeak-ng` vendorizados; no se usa `android.speech.tts`.
- El paquete `piper_es` requiere `es_ES.onnx`, `tokens.txt` y `espeak-ng-data/phontab` (carpeta completa con `espeak-ng-data/`), `sampleRate = 22050`, `speakerId = 0`, `speed = 1.0`.
- La importación por árbol SAF se valida con `TreeScanner`/`PiperTreeImportFlow` y se copia a `filesDir/models/piper_es/`.

### 3.8 Memoria nativa y JNI

- Existen **16 declaraciones `external fun`** propias (`NativeDsp`, `WhisperNative`, `SherpaTtsNative` y sus companions) registradas explícitamente en `JNI_OnLoad` mediante `RegisterNatives` (`jni_registration.cpp`); `verify_jni_symbols.py` comprueba los 16 símbolos en `libcopiloto_native.so`.
- `libonnxruntime.so` 1.31.0 se comparte con la dependencia Gradle `onnxruntime-android` y se toma de `core/ml-native/src/main/cpp/third_party/onnxruntime/`.
- Todos los recursos nativos son `AutoCloseable`; `ModelRuntime.releaseAll()` libera Whisper/Piper/ONNX al desarmar, tras el periodo de gracia de desconexión, en pausa por llamada o calor y al destruir el servicio.

## 4. Catálogo de modelos offline (`app/src/main/assets/config/models_catalog.json`)

`schemaVersion = 2`. Los modelos **no** se descargan ni se empaquetan en el APK: se importan por SAF y se validan antes de sustituir los anteriores.

| ID | Archivo/carpeta esperada | Uso | Tamaño mínimo del catálogo y notas |
|---|---|---|---|
| `openwakeword_mel` | `melspectrogram.onnx` | Etapa Mel del disparador | `minBytes = 800 000`; 16 kHz, `chunkSamples = 1280`, `contextSamples = 480`, `numMels = 32`, `inputScale = INT16_FLOAT`, transformación `scale = 0.1`, `offset = 2.0`, FLOAT32, nombres `auto`, pipeline `openwakeword_v1`. |
| `openwakeword_embedding` | `embedding_model.onnx` | Embedding del disparador | `minBytes = 1 000 000`; `frames = 76`, `numMels = 32`, `embeddingDim = 96`, layout `NHWC`, FLOAT32, nombres `auto`, `defaultThreshold = 0.87`, `minConsecutiveWindows = 2`. |
| `silero_vad` | `silero_vad.onnx` | Detección de voz | `minBytes = 50 000`; entradas `input`, `state`, `sr`; salidas `output`, `stateN`; 16 kHz, `windowSamples = 512`, `contextSamples = 64`, `threshold = 0.5`. |
| `whisper_fast` | `ggml-base-q5_1.bin` | STT rápido | `minBytes = 40 000 000`; GGML, español, `temperature = 0.0`, `noTimestamps = true`, `maxThreads = 4`, `beamSize = 1`, `audioCtx` dinámico `256..1500`, `initialPrompt` de comandos. |
| `whisper_accurate` | `ggml-small-q8_0.bin` | STT preciso | `minBytes = 100 000 000`; mismos parámetros que `whisper_fast` con `displayName = "Whisper small Q8_0 (preciso)"`. |
| `piper_es` | carpeta `piper_es` con `es_ES.onnx`, `tokens.txt` y `espeak-ng-data/phontab` | TTS offline | `minBytes = 1 000 000`; `sampleRate = 22050`, `speakerId = 0`, `speed = 1.0`. |

`activeProfile` asigna: `melExtractor = openwakeword_mel`, `embeddingExtractor = openwakeword_embedding`, `vad = silero_vad`, `sttFast = whisper_fast`, `sttAccurate = whisper_accurate`, `tts = piper_es`.

La importación (`ModelImporter`/`SafModelImporter`) valida tamaño mínimo, cabecera ONNX/GGML, sesión ONNX de prueba, dtype/formas/nombres y SHA-256 opcional; para Piper valida los archivos requeridos y copia `espeak-ng-data/`. Un fallo deja intacto el modelo anterior.

## 5. Archivos de configuración JSON y recarga en caliente

Los assets de fábrica están en `app/src/main/assets/config/` y se cargan mediante `ConfigRepository`:

| Archivo | `schemaVersion` | Contenido principal |
|---|---:|---|
| `app_priorities.json` | 1 | Orden de apps de vídeo (`PipePipe`, `NewPipe`, `ReVanced`, `ReVanced Extended`, `YouTube`), navegadores, destinos de navegación (Maps, Waze, Radarbot, GPS), buscadores y motor por defecto (`brave`). |
| `audio_defaults.json` | 1 | Parámetros de captura, VAD, SnrGate, disparador, HPF, gate, atenuación, cooldowns (`cooldownMs`, `noMatchCooldownMs`), `postChimeGuardMs` y perfiles térmicos (`NORMAL`, `WARM`, `HOT`, `CRITICAL`). |
| `intent_grammar.json` | 1 | Lenguaje `es`, muletillas, palabras de cancelar/confirmar/negar, números y patrones de comandos (`NAVIGATE_APP`, `NAVIGATE_DEFAULT`, `PLAY_YOUTUBE`, `SEARCH_BRAVE`, `READ_WHATSAPP`, `READ_LAST_NOTIFICATION`, `CALL_CONTACT`, multimedia, estado y silencio) + atajos (`casa`, `trabajo`, `gasolinera`, etc.). |
| `phonetic_aliases.json` | 1 | Alias fonéticos (`yutub`, `paip paip`, `guasap`, etc.) y mapa de nombres de app a identificadores. |
| `notification_policy.json` | 1 | Paquetes de WhatsApp/mensajes, lista negra de banca/2FA/correo, regex y categorías ignoradas, flags ongoing, ventana de agrupación (`120000 ms`), `maxBuffered = 60`, `maxMessagesPerRead = 5`. |
| `models_catalog.json` | 2 | Catálogo de modelos, tamaños mínimos, contratos ONNX/GGML, parámetros de decodificación y `activeProfile`. |

Funcionamiento:

1. Prioridad de carga: sobrescritura del usuario en `filesDir/config/<archivo>` (si existe y valida) y, si no, asset de fábrica.
2. La validación comprueba `schemaVersion` y reglas específicas (`ConfigValidator`). Un JSON inválido se rechaza sin romper la app: se registra `CONFIG_FALLBACK`/`CONFIG_IMPORT_REJECTED` y se conserva el asset.
3. En **Ajustes → Configuración JSON avanzada** se puede **EXPORTAR** el archivo activo y **IMPORTAR** una versión por SAF; una importación válida se guarda en `filesDir/config` y se aplica en caliente (`CONFIG_IMPORT`).
4. `ConfigRepository.resetToDefault(file)` elimina la sobrescritura y recarga el asset (`CONFIG_RESET`). En la UI actual de Ajustes no hay un botón dedicado de reset; la API está disponible en el repositorio.
5. Errores de asset de fábrica se registran como `CONFIG_ASSET_INVALID` y lanzan excepción porque el APK estaría corrupto.

## 6. Integración con PipePipe / NewPipe y autoplay

- `DeepLinkBuilder` considera forks de NewPipe a `InfinityLoop1309.NewPipeEnhanced`, `org.schabi.newpipe` o cualquier paquete/`displayName` que contenga `newpipe`/`pipepipe`. `<queries>` declara el intent `ACTION_SEND` con MIME `text/plain` (además de `scheme="google.navigation"` para Maps).
- Ruta principal: `Intent(ACTION_SEND)` con MIME `text/plain`, `EXTRA_TEXT = query` y componente explícito `org.schabi.newpipe.RouterActivity`, tras comprobar que la actividad existe con `PackageManager`. En arranque en frío se abre `getLaunchIntentForPackage` y se espera a que la ventana objetivo aparezca en `OptionalAccessibilityAutomator` (máximo `1400 ms`) en lugar de un retardo ciego de 350 ms; después se envía `ACTION_SEND` y se arma el autoplay con timeout de 20 s.
- Si el fork no expone `RouterActivity`, se abre la app y se usa el fallback del `AccessibilityService` (lupa + texto + envío). YouTube oficial y ReVanced usan `ACTION_SEARCH` con `SearchManager.QUERY`/`query` y URI de búsqueda.
- `AutoplaySelector` (JVM pura) analiza el árbol de accesibilidad: ignora barra superior, campo de búsqueda, pestañas, chips, cabeceras, anuncios y ventanas de `com.android.systemui`; prioriza coincidencia de tokens de la consulta y evita pulsar vídeos del feed cuando detecta pantalla de inicio/campo vacío.
- El `CopilotoAccessibilityService` está desactivado por defecto, solo se arma durante 20 s tras una orden de YouTube, re-escanea activamente cada `450 ms` mientras `AUTOPLAY_ARMED` sigue vigente, ignora eventos con pantalla apagada/bloqueada y pausa/extiende el timeout mientras la pantalla no esté disponible. Emite `ACCESS/AUTOPLAY_TARGET`, `AUTOPLAY_ARMED`, `AUTOPLAY_EVENT`, `AUTOPLAY_NODE_SCAN`, `AUTOPLAY_CLICKED`, `AUTOPLAY_DIALOG`, `AUTOPLAY_SEARCH_FALLBACK`, `AUTOPLAY_DISARMED` y `AUTOPLAY_TIMEOUT` (sin consultas ni PII).
- **Mapas con pantalla apagada/bloqueada:** Maps y GPS por defecto usan primero `google.navigation:q=<destino>&mode=d` (con paquete `com.google.android.apps.maps` para Maps), seguido de `https://www.google.com/maps/dir/?api=1&destination=<destino>` y `geo:0,0?q=<destino>`. `IntentLauncher` usa `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP`.
- **Despertar y desbloqueo seguro:** `ScreenAwareLaunchPolicy` y `ScreenStateProvider` (`isInteractive`, `isKeyguardLocked`, `isDeviceLocked`) deciden lanzar ya, despertar y esperar, o encolar. `WakeLaunchActivity` (transparente, `showWhenLocked`, `turnScreenOn`, `SCREEN_BRIGHT_WAKE_LOCK` 3 s) despierta la pantalla y el servicio mantiene un `PARTIAL_WAKE_LOCK` de 20 s durante la activación (`WAKE_LOCK`, permiso normal sin red). Con bloqueo seguro no se intenta saltar PIN/patrón/huella: `PendingUnlockQueue` guarda una única acción en RAM con TTL de 60 s, avisa por Piper TTS y se ejecuta una sola vez tras `ACTION_USER_PRESENT` y pantalla desbloqueada; se limpia al cancelar, expirar o destruir. Los logs de pantalla solo incluyen los booleanos `isInteractive`, `isKeyguardLocked` e `isDeviceLocked`, nunca destinos ni consultas.

## 7. Compilación desde código fuente

### Requisitos

- JDK 21.
- Android SDK con `platforms/android-36`, `build-tools/36.1.0`, `ndk/30.0.16248370` y CMake `3.31.6`.
- Gradle 9.4.1 se descarga con el wrapper (`./gradlew`); no hace falta instalarlo aparte.
- `git`, `cmake` y `ninja` para el módulo nativo.
- El contenedor de 4 GB de RAM usa `--max-workers=1` y `kotlin.compiler.execution.strategy=in-process` (ya fijado en `gradle.properties`).

### Comandos habituales

```bash
# Auditoría anti-trackers / cero INTERNET
./gradlew --max-workers=1 verifyNoInternetPermission

# Compilación debug
./gradlew --max-workers=1 :app:assembleDebug

# Lint
./gradlew --max-workers=1 :app:lintDebug

# Release con R8/shrink (firmada si existe keystore.properties local; si no, unsigned)
./gradlew --max-workers=1 :app:assembleRelease

# Auditoría del APK: permisos, zipalign 16 KB, ELF 16 KB y JNI 16/16
./tools/verify_apk.sh app/build/outputs/apk/debug/app-debug.apk
./tools/verify_apk.sh app/build/outputs/apk/release/app-release.apk
```

`gradle.properties` fija `org.gradle.jvmargs=-Xmx1536m`, `kotlin.daemon.jvmargs=-Xmx768m`, `org.gradle.workers.max=2`, `org.gradle.parallel=false` y `kotlin.compiler.execution.strategy=in-process`; `--max-workers=1` limita la compilación completa en entornos con poca RAM.

Las dependencias nativas necesarias están vendorizadas en `core/ml-native/src/main/cpp/third_party/`:

- `whisper.cpp` (fuentes C/C++)
- `sherpa-onnx` 1.13.8 y `sherpa-deps` (kaldi-* , openfst, utf8proc, json, simple-sentencepiece, espeak-ng, piper-phonemize)
- `onnxruntime/headers` y `onnxruntime/jni/arm64-v8a/libonnxruntime.so` 1.31.0

Las fuentes necesarias ya están vendorizadas en el repositorio; no hace falta descargar nada para compilar este clon. Solo se incluyen `tools/verify_apk.sh` y `tools/verify_jni_symbols.py` como utilidades de auditoría.

### Firma local y `keystore.properties`

`app/build.gradle.kts` crea `signingConfigs.release` de forma condicional solo si existe un `keystore.properties` local válido en la raíz con la ruta del almacén, la contraseña del almacén, el alias y la contraseña de la clave; en ese caso `buildTypes.release` firma con él y genera `app-release.apk`. Si no existe o está incompleto, el release queda sin firmar (`app-release-unsigned.apk`). Para preparar tu propia firma local:

1. Crea un keystore fuera del repositorio (o en una ruta local ignorada):

   ```bash
   keytool -genkeypair -v -keystore ~/kitt-release.jks -alias kitt -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Crea un archivo `keystore.properties` **local** en la raíz (nunca lo subas a Git; `.gitignore` lo excluye) con la ruta del almacén, la contraseña del almacén, el alias y la contraseña de la clave. No guardes credenciales reales en el repositorio ni en ejemplos versionados.

3. Compila `:app:assembleRelease` para que Gradle firme automáticamente con esa configuración; también puedes firmar el APK fuera de Gradle con `apksigner` usando el mismo keystore.

**Compatibilidad con `adb install -r`:** no cambies `applicationId`, las rutas de paquetes Kotlin, el esquema Room v3 (`MIGRATION_2_3` incluida), los nombres de DataStore (`copiloto_settings`, `copiloto_secure`, `copiloto.db`), los archivos de `filesDir` ni las firmas JNI/`libcopiloto_native.so`. Para actualizar una instalación existente necesitas el **mismo keystore** y `versionCode` mayor o igual; un keystore distinto obliga a desinstalar y pierde los datos locales.

## 8. Seguridad, permisos y privacidad

### Permisos declarados

| Permiso | Uso | Opcional |
|---|---|---|
| `RECORD_AUDIO` | Captura de voz y disparador | No (núcleo) |
| `BLUETOOTH_CONNECT` (y `BLUETOOTH`/`BLUETOOTH_ADMIN` solo hasta API 30) | Coches autorizados y selector de dispositivos ya emparejados | Sí |
| `READ_CONTACTS` | Autocompletado de contactos/alias y resolución de llamadas | Sí |
| `CALL_PHONE` | Realizar llamadas | Sí |
| `POST_NOTIFICATIONS` | Notificaciones del servicio/avisos | Sí |
| `NFC` | Etiqueta NFC de arranque | Sí |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Servicio en primer plano de micrófono/asistente | No |
| `REQUEST_COMPANION_RUN_IN_BACKGROUND`, `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND` | CompanionDeviceManager para presencia del coche | Sí |
| `MODIFY_AUDIO_SETTINGS` | Enrutado/efectos de audio | No |
| `WAKE_LOCK` | Wake locks parciales de activación (20 s) y despertar breve de pantalla; permiso normal sin red | No |
| `SYSTEM_ALERT_WINDOW` | Exención de Android 10+ para abrir apps desde el FGS; se concede manualmente en Ajustes | Sí |

### Permisos y componentes prohibidos

- El manifiesto elimina explícitamente `INTERNET` y `ACCESS_NETWORK_STATE` con `tools:node="remove"` y elimina el proveedor `ai.onnxruntime.TelemetryInitializer` de ONNX Runtime con `tools:node="remove"`.
- `verifyNoInternetPermission` falla el build si en el manifiesto fusionado o classpath aparecen `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_NETWORK_STATE`, `CHANGE_WIFI_STATE`, `ACCESS_BACKGROUND_LOCATION`, `QUERY_ALL_PACKAGES`, `usesCleartextTraffic="true"`, GMS/Firebase/Crashlytics/Sentry/AppsFlyer/Facebook Ads/OkHttp/Retrofit/WebKit o tokens similares.
- No se declaran `WRITE_CONTACTS`, `BLUETOOTH_SCAN`, ubicación fina/coarse ni `QUERY_ALL_PACKAGES`.
- `<queries>` declara explícitamente los paquetes de Maps, Waze, Radarbot, PipePipe/NewPipe, ReVanced, YouTube, Brave, Spotify, WhatsApp, Signal, Telegram, SMS, autenticadores y correo, además de intents `geo:`, `google.navigation`, `https://`/`http://`, `ACTION_SEND` con `text/plain`, búsqueda y `MAIN`/`LAUNCHER` para el selector local de apps lanzables de privacidad de notificaciones.
- `tools/verify_apk.sh` comprueba con `aapt2` la ausencia de permisos prohibidos (incluidos `WRITE_CONTACTS`, `BLUETOOTH_SCAN` y ubicación), ejecuta `zipalign -c -P 16 -v 4`, verifica que todos los `.so` arm64-v8a tengan segmentos `LOAD` con alineación ≥ `0x4000` (16 KB) y llama a `tools/verify_jni_symbols.py` con `javap`/`nm` para validar los 16 símbolos JNI de `libcopiloto_native.so`.

### Privacidad de datos

- **`PiiRedactor`:** sustituye contactos por `[contacto#hash]`, teléfonos por `[tel#hash]`, notificaciones por `[notificacion:Nchars#hash]` y consultas/transcripciones por `[consulta:Nchars#hash]`, con hash SHA-256 truncado (8 hex por defecto). Redacta también correos y teléfonos embebidos en texto libre con contexto, prefijo internacional o móvil/fijo español, sin confundir tamaños técnicos (`bytes`, `ms`, `Hz`, `dB`, etc.).
- **`SessionTranscriptStore`:** el texto literal de la transcripción solo se guarda en RAM si el usuario activa «Guardar texto transcrito en RAM (solo sesión actual)»; se borra al desarmar y **nunca** se escribe a disco o logs.
- **`SessionSttAudioStore`:** guarda en RAM el último clip preparado para Whisper para reproducción/limpieza desde Diagnóstico; se borra al destruir el servicio.
- **Notificaciones:** `NotificationBufferService` mantiene un búfer volátil en RAM, filtra banca/2FA/correo y notificaciones persistentes, y se vacía al desarmar/desconectar. No se escribe en disco.
- **Logs:** `AppLogger` escribe JSON Lines en `filesDir/logs/` con búfer circular de 1000 eventos y rotación de 3 archivos de 2 MB (`copiloto-current.jsonl`, `copiloto-1.jsonl`, `copiloto-2.jsonl`). Incluye `ts`, `monoMs`, `lvl`, `mod`, `state`, `cid`, `evt`, `metrics`, `msg`, `pii` y `labels` opcional. La exportación está en **Diagnóstico** por SAF.
- La base de datos y los alias están cifrados localmente; `allowBackup="false"` y `fullBackupContent="false"`. El icono de notificación persistente (`ic_stat.xml`) y el tile (`ic_tile.xml`) se mantienen independientes del icono de la app.

### Contenido excluido deliberadamente del repositorio

Este repositorio **no incluye** por limpieza y privacidad:

- tests unitarios/instrumentados locales (`**/src/test/`, `**/src/androidTest/`, reportes y resultados),
- APKs/AABs/DEX, compilaciones, `.gradle/`, `.kotlin/`, `.cxx/`, `.externalNativeBuild/`,
- logs, audios, volcados, capturas, la imagen fuente del icono y cualquier `.png` fuera de `src/main/res/`,
- claves, keystores, `keystore.properties`, `.env` y secretos,
- pesos ML (`*.onnx`, `*.bin`, `*.gguf`, etc.), archivos de modelos y paquetes comprimidos,
- notas internas en `docs/`.

Un clon limpio sigue siendo **compilable** porque incluye todo el código Gradle/Kotlin/C++/CMake, los assets JSON de configuración, los recursos `src/main/res` y el código fuente de terceros vendorizado en `third_party/` (incluido `onnxruntime` con su cabecera y `libonnxruntime.so`). Los tests no están publicados; si se quieren ejecutar, deben aportarse localmente fuera de Git. En un clon limpio funcionan `verifyNoInternetPermission`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease` y `tools/verify_apk.sh` (este último requiere `tools/verify_jni_symbols.py`, también incluido).

## 9. Diagnóstico y eventos JSONL

Los logs se pueden ver/exportar en **Diagnóstico** y se escriben en `filesDir/logs/`. Ejemplos representativos de eventos (módulo/evento):

| Módulo / evento | Cuándo se emite | Datos útiles (sin PII) |
|---|---|---|
| `TRIGGER/SCORE_EVAL` | Evaluación openWakeWord en `ARMED` | `cosSim`, `templateSim`, `centroidSim`, `snrDb`, `melMs`, `embMs`, `eval`; limitado a 1 cada 500 ms o cerca del umbral. |
| `AUDIO/CAPTURE_STARTED` | Se inicia `AudioRecord` para la orden | `frameMs`, `hpfCutoffHz`, `hpfEnabled`, `nsActive`, `aecActive`; etiquetas `audioSource`, `requestedAudioSource`, `audioMode`. |
| `AUDIO/CAPTURE_STOPPED` | Se libera la captura | — |
| `VAD/SPEECH_CAPTURED` | Silero VAD más endpointing cierran la voz | `speechMs`, `capturedMs`, métricas de `WhisperAudioPreprocessor` (`rmsDb`, `peak`, `gainApplied`, `clippedSamples`, HPF) y etiquetas de audio. |
| `STT/TRANSCRIBE_DONE` | Whisper termina (éxito o fallo) | `ok`, `chars`, `sttMs`, `audioMs`, `audioCtx`, `threads`, `beamSize`, `rtf`, `modelId`, `requested`, `fallback`, `pipelineId`; nunca el texto salvo `pii` redactado. |
| `AUDIO/STT_START_CHIME` | Se decide o reproduce el chime al activar (antes de `CAPTURE_STARTED`) | `phase="listen_start"`, `triggerSource`, `played`, `durationMs`, `chimeWaitMs`, `postChimeGuardMs`, `pcmPeak`, `pcmRms`, `minBufferBytes`, `bufferBytes`, `bytesWritten`, `headFinal`, `audioMode`, `streamVolume`, `maxVolume`, `usage`, `contentType`, `reason`, `error`. |
| `AUDIO/FOCUS_REQUEST` | Solicitud de ducking de audio | `granted`, `alreadyHeld`; `AUDIO/FOCUS_CHANGE` registra cambios del listener. |
| `PARSER/MATCH`, `PARSER/NO_MATCH` | Resultado del parser y regla aplicada | Etiquetas no sensibles, longitudes y reglas; `pii` redactado cuando aplica. |
| `ACCESS/AUTOPLAY_*` | Automatización opcional de PipePipe/NewPipe/YouTube | `AUTOPLAY_TARGET`, `AUTOPLAY_ARMED`, `AUTOPLAY_EVENT`, `AUTOPLAY_NODE_SCAN`, `AUTOPLAY_CLICKED`, `AUTOPLAY_DIALOG`, `AUTOPLAY_SEARCH_FALLBACK`, `AUTOPLAY_DISARMED`, `AUTOPLAY_TIMEOUT`; sin contenido de la consulta. |
| `ENROLL/TAKE_RECORDED`, `NEGATIVE_RECORDED` | Se graba una toma o la música de calibración | Duración, amplitud/energía y motivo de rechazo si aplica. |
| `ENROLL/SAVE_START`, `SAVE_OK`, `SAVE_REJECTED`, `SAVE_FAILED` | Guardado del disparador | Estado de validación y traza resumida. |
| `TRIGGER/TRIGGER_LOADED`, `TRIGGER_NONE`, `TRIGGER_INCOMPATIBLE` | Carga de la plantilla activa | `pipelineId`, compatibilidad y perfil. |
| `SERVICE/ACTIVATION_*`, `SERVICE/ACTION` | Ciclo del servicio y acciones | Código de acción, estado, cancelación o error. |
| `STT/STT_LOADED`, `STT/STT_FALLBACK`, `STT/STT_ENGINE_READY`, `TTS/TTS_ENGINE_READY` | Carga de motores y cambios de modelo | Modelo efectivo/solicitado y motivo de fallback. |

Los eventos `SPEECH_CAPTURED` y `TRANSCRIBE_DONE` incluyen métricas de audio para diagnosticar ruido; `DiagnosticScreen` también permite probar un archivo WAV PCM16 de 16 kHz sin abrir micrófono y exportar los JSONL.

## 10. Licencia y contribución

El repositorio incluye el archivo `LICENSE` en la raíz. Antes de publicar cambios, mantén las reglas de privacidad: no subas tests locales, binarios, modelos, capturas, logs, claves ni `keystore.properties`.
