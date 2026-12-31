# Kitt Copiloto

**Asistente de voz 100 % offline para el coche.** Kitt Copiloto escucha, entiende y ejecuta órdenes en tu móvil sin enviar nada a Internet: la aplicación **no declara permiso de Internet**, no tiene cuentas, no usa rastreadores y todo el reconocimiento de voz, la síntesis de voz y el disparador se procesan localmente.

> ¿Quieres compilar desde el código, auditar la seguridad o ajustar parámetros técnicos? Consulta [`README_AVANZADO.md`](README_AVANZADO.md).

## Qué puedes hacer con la app

- **Hablar sin manos** con una palabra o frase disparadora propia, o pulsar el **botón circular grande de micrófono** de la pantalla de inicio fija (sin scroll).
- **Poner música y vídeos** en YouTube, PipePipe, NewPipe, ReVanced o Spotify, y controlar pausa, siguiente, repetición y volumen.
- **Navegar** con Waze, Google Maps, Radarbot o el GPS predeterminado.
- **Buscar en Internet** con Brave, DuckDuckGo, Startpage o SearXNG a través del navegador del móvil.
- **Leer WhatsApp y notificaciones** solo desde la memoria temporal, con lista negra de banca, 2FA y correo corporativo.
- **Llamar y usar alias personales** como «mamá» o «taller», con autocompletado desde la agenda local y confirmación de seguridad.
- **Sonido suave al activar el micrófono** por voz o botón Mic, antes de grabar la orden, para saber que Kitt te escucha.
- **6 paletas de color**: OLED actual, Ámbar nocturno, Cian hielo, Verde radar, Violeta noche y Día de alto contraste.
- **Modos para ruido de coche** (Estándar, Coche y Altavoz/Música) y filtro de graves para que Whisper entienda mejor.
- **Privacidad de notificaciones**: las apps sensibles quedan bloqueadas por defecto y la lista se puede ampliar en Ajustes.
- **Selector de Bluetooth vinculado**: elige tu coche de la lista de dispositivos ya emparejados, sin escanear ni pedir ubicación.

## Qué necesitas

- Un móvil **Android 10 o superior** (la app está pensada y compilada para Android 16, API 36).
- Procesador **arm64-v8a** (la aplicación incluye las librerías nativas solo para esa arquitectura).
- **Espacio libre** para los modelos de voz: como mínimo el catálogo exige unos **40 MB** para `whisper_fast` o **100 MB** para `whisper_accurate`, más alrededor de **2 MB** de VAD/openWakeWord y el paquete de Piper. Si vas a usar el modelo preciso real, reserva varios cientos de MB.
- Un **APK de Kitt Copiloto** (el repositorio no incluye binarios APK; se genera al compilar).
- Los **archivos de modelos de voz** copiados manualmente al móvil o a una carpeta local; la app **nunca los descarga** por Internet.

## Actualizar sin perder datos

Instala o actualiza con el mismo `applicationId` (`com.copiloto`) y la misma firma:

```bash
adb install -r kitt-copiloto.apk
```

También puedes abrir el APK desde el explorador de archivos del móvil. Si ya tenías una versión instalada con la misma firma, la actualización conserva tus coches, alias, ajustes y base de datos.

## Guía rápida paso a paso

### 1. Instalar la app

1. Copia el APK a tu móvil (o conéctalo por USB y usa `adb install -r kitt-copiloto.apk`).
2. Acepta la instalación desde el explorador de archivos si Android lo solicita.
3. Abre **Kitt Copiloto**. Verás la pantalla de inicio tipo cockpit, sin scroll, con cinco botones redondos arriba y el micrófono grande abajo.

### 2. Importar los modelos de voz offline

Los modelos no vienen dentro del APK. Consíguelos por tu cuenta desde los proyectos oficiales correspondientes (en un ordenador o en una carpeta local) y cópialos al almacenamiento del móvil. Después, dentro de la app, entra en **Ajustes → Modelos** y usa **IMPORTAR** o **CARPETA**.

| Ranura en Ajustes | Archivo o carpeta que debes preparar | Para qué sirve |
|---|---|---|
| **openWakeWord Melspectrogram** (`openwakeword_mel`) | `melspectrogram.onnx` | Primera etapa del disparador de voz local. |
| **openWakeWord Embedding** (`openwakeword_embedding`) | `embedding_model.onnx` | Segunda etapa: convierte el audio en una huella de 96 dimensiones. |
| **Silero VAD (ONNX)** (`silero_vad`) | `silero_vad.onnx` | Detecta cuándo empiezas y terminas de hablar. |
| **Whisper base Q5_1 (rápido)** (`whisper_fast`) | `ggml-base-q5_1.bin` | Transcripción rápida y ligera para el día a día. |
| **Whisper small Q8_0 (preciso)** (`whisper_accurate`) | `ggml-small-q8_0.bin` | Transcripción más precisa; recomendado si «Pon» se entiende mal. |
| **Piper español (VITS)** (`piper_es`) | Carpeta `piper_es` con `es_ES.onnx`, `tokens.txt` y `espeak-ng-data/` | Voz sintética local para respuestas y avisos. |

Consejos:

- Si no estás seguro, empieza con `whisper_fast`. Si tu coche tiene ruido o confunde palabras cortas como **«Pon»**, importa también `whisper_accurate` y selecciónalo como preferido en **Ajustes → Modelo Whisper (STT) preferido**.
- `melspectrogram.onnx` y `embedding_model.onnx` van en ranuras distintas: si los intercambias, la app los rechaza y te avisa.
- Para Piper, descarga un paquete de voz español para sherpa-onnx, descomprímelo y renombra el archivo `.onnx` a `es_ES.onnx` si hace falta. Selecciona la **carpeta completa** con la opción **CARPETA**.
- La app valida tamaño, formato, nombres/cabeceras y, si lo indicas, un SHA-256 opcional. Si algo falla, conserva el modelo anterior.

### 3. Grabar tu palabra disparador

1. En la pantalla de inicio pulsa el círculo **VOZ** (o ve a **Disparador**).
2. Comprueba que el pipeline openWakeWord aparece como listo.
3. Graba **3 a 5 tomas** de una palabra o frase corta, siempre con el mismo tono y distancia al micrófono: por ejemplo «copiloto» o «hola coche».
4. Opcional pero muy recomendable: graba **10 segundos de música del coche** para calibrar el umbral frente al ruido real.
5. Pulsa **GUARDAR DISPARADOR**. La app te avisará si las tomas son demasiado cortas, largas o poco separadas.

### 4. Activar solo los permisos que necesites

Todos los permisos son locales y opcionales salvo el micrófono. Puedes activarlos poco a poco en **Ajustes → Permisos y arranque en segundo plano**:

- **Micrófono**: imprescindible para escuchar y para el disparador.
- **Contactos**: solo para autocompletar nombres y resolver llamadas. Sin este permiso puedes escribir los alias a mano.
- **Teléfono**: necesario únicamente para llamar desde la app.
- **Notificaciones**: para avisos del servicio y para poder leer notificaciones/WhatsApp.
- **Acceso a notificaciones**: opcional; permite leer el último WhatsApp o aviso desde la memoria temporal. Nunca se guardan en disco.
- **Bluetooth**: para reconocer tu coche y seleccionar el micrófono Bluetooth ya emparejado. No se usa para escanear dispositivos cercanos ni para ubicación.
- **Aparecer sobre otras apps**: opcional en Android 10+, necesario para que el servicio en segundo plano pueda abrir Maps, Waze o YouTube mientras conduces.
- **Accesibilidad**: totalmente opcional y desactivada por defecto; solo sirve para pulsar el primer resultado en PipePipe/NewPipe/YouTube cuando el autoplay no arranca solo.
- **Batería sin restricciones**: recomendable para que Android no corte el servicio en segundo plano.
- **NFC**: opcional, si quieres arrancar el asistente con una etiqueta NFC.

## Ejemplos de comandos de voz

Puedes consultar el catálogo completo, con categorías y requisitos, dentro de la app en **Comandos**.

| Di algo como… | Qué hace |
|---|---|
| «Pon en YouTube Wonderwall» | Busca y abre Wonderwall en YouTube o en la app de vídeo prioritaria. |
| «Abre PipePipe y pon documentales» | Abre PipePipe y lanza la búsqueda. |
| «Navega con Waze a Valencia» | Abre Waze con la ruta a Valencia. |
| «Busca en Google Maps el acuario» | Abre Google Maps con la búsqueda indicada. |
| «Llévame a casa» | Usa el GPS por defecto y expande el atajo «casa». |
| «Busca en Brave recetas de paella» | Busca en Brave o en el navegador configurado. |
| «Lee el último WhatsApp» | Lee el último mensaje desde la memoria temporal. |
| «Llama a mamá» | Resuelve el alias o contacto local y llama con confirmación. |
| «¿Qué hora es?» | Responde con la hora local. |
| «¿Cuánta batería tengo?» | Responde con el nivel de batería. |
| «Silencia 15 minutos» | Pausa la escucha durante ese tiempo. |
| «Cancela» / «Para» / «Olvídalo» | Cancela la orden en curso. |

**Tolerancia a errores de Whisper:** el parser entiende variantes habituales como «Pone YouTube, wonderwall» o «Bon en YouTube, wonderwall», además de «Pon en YouTube…», «Reproduce… en you tube», etc. Si aun así falla a menudo, prueba con `whisper_accurate` o revisa el modo de audio.

## Uso diario en el coche

- **Pantalla de inicio:** los cinco círculos superiores son **VOZ** (disparador), **AJUSTES**, **DIAG.**, **COMANDOS** y **DETENER/INICIAR**. Abajo tienes el **micrófono grande** y el botón **SILENCIO**.
- **Arranque sin manos:** conecta el Bluetooth de tu coche, usa el **tile de Kitt Copiloto** en Ajustes rápidos, una etiqueta **NFC** o toca la notificación de respaldo. En Android 14–16 el sistema puede limitar el arranque en segundo plano; el tile, NFC o la notificación ayudan a iniciar el servicio.
- **Al hablar:** di tu palabra disparador o pulsa **HABLAR**. Durante la escucha el botón cambia a **ESCUCHANDO**; después pasa por **TRANSCR.** y **ACTUANDO**.
- **Privacidad:** las notificaciones viven solo en RAM, los logs redactan datos personales y la transcripción literal solo se guarda en RAM si activas el interruptor correspondiente.

## Solución rápida de problemas (FAQ)

### Hay mucho ruido de coche y no me entiende

Ve a **Ajustes → Audio y ruido de coche → Modo de audio**:

- **Estándar**: `VOICE_RECOGNITION` + filtro HPF de 110 Hz. Ideal en coche silencioso.
- **Coche**: añade supresión de ruido (`NoiseSuppressor`) para motor y rodadura.
- **Altavoz/Música**: usa `VOICE_COMMUNICATION` y cancelación de eco (`AcousticEchoCanceler`) si escuchas música alta.

El filtro y el modo afectan solo a la captura de la orden; el disparador openWakeWord sigue recibiendo el audio crudo. Si el problema es el disparador, vuelve a grabar las tomas con el ruido habitual y calibra con música del coche.

### La transcripción es lenta o inexacta

- Prueba **Rápido** (`whisper_fast`) si el móvil se calienta o va lento; el modo **Automático** cambia de modelo según la temperatura.
- Si confunde palabras cortas, importa `whisper_accurate` y selecciónalo en **Modelo Whisper (STT) preferido**.
- Comprueba que has importado los modelos **multilingües** correctos (`ggml-base-q5_1.bin` o `ggml-small-q8_0.bin`), no versiones `.en`.
- La primera carga tras arrancar el servicio tarda un poco más; es normal.
- En **Diagnóstico** puedes ver la latencia (`TRANSCRIBE_DONE`) y el modelo usado.

### PipePipe no reproduce solo el primer resultado

PipePipe/NewPipe se abren con `ACTION_SEND` hacia su `RouterActivity`. Para que se pulse automáticamente el primer resultado hay que activar el **servicio de accesibilidad opcional** de Kitt Copiloto en los ajustes de Android. Está desactivado por defecto y solo actúa durante 20 segundos después de una orden de YouTube; si no lo activas, la búsqueda se abre igualmente y puedes tocar el resultado a mano.

### El pitido no suena por el altavoz del coche

- Comprueba **Ajustes → Audio y ruido de coche → Sonido al activar el micrófono** y pulsa **PROBAR**.
- El chime es local, dura 460 ms (con pre-roll y cola de silencio) y suena al activar por voz o con el botón Mic, antes de abrir el micrófono y grabar la orden; si estás en una llamada o la orden se cancela, no suena.
- Revisa el volumen multimedia y que el audio del móvil esté saliendo por el Bluetooth del coche.
- La app no usa el motor TTS del sistema para este pitido.

### Quiero usar un alias con emoticono

El emoticono está en el **nombre del contacto** de la agenda, no en el alias hablado.

1. En **Ajustes → Alias personales de contactos**, escribe en el campo **Alias hablado** la palabra que vas a decir (por ejemplo, `taller`).
2. En **Nombre de contacto**, escribe `taller` y selecciona de la lista de sugerencias el contacto llamado `taller 🚗` (con el emoticono), no el que se llama `taller` sin icono. Si no aparece la lista, puedes escribir el nombre manualmente: el permiso de Contactos y el autocompletado son opcionales.
3. Pulsa **AÑADIR ALIAS**. Al decir «llama a taller», Kitt resolverá el alias hablado contra el contacto `taller 🚗`.

El alias hablado (`taller`) y el nombre del contacto (`taller 🚗` o `taller` sin icono) son campos distintos: no pongas el emoticono en el alias hablado. Si ya tenías un alias guardado en una versión anterior sin `contactLookupKey`/`contactPhone`, conviene volver a elegir el contacto desde la lista una vez para guardar esos datos y resolverlo con mayor precisión. Los alias se guardan en la base de datos local cifrada (SQLCipher) y no se envían a ningún sitio.

### ¿Cómo pido ayuda o exporto los logs?

Ve a **Diagnóstico → Exportar logs JSONL**. Se genera un archivo con los eventos técnicos (`SCORE_EVAL`, `CAPTURE_STARTED`, `SPEECH_CAPTURED`, `TRANSCRIBE_DONE`, `AUDIO/STT_START_CHIME`, `ACCESS/AUTOPLAY_*`, `FOCUS_REQUEST`, `ENROLL/*`, etc.). Los contactos, teléfonos, notificaciones, consultas y transcripciones se redactan o no se registran; el texto literal solo aparece en RAM si activas guardar la transcripción de sesión. Aun así, revisa el archivo antes de compartirlo.

### La app se para en segundo plano

Android 14–16 es restrictivo con los servicios que usan micrófono. Concede **Batería sin restricciones**, concede **Aparecer sobre otras apps** si lanzas apps desde el servicio y arranca con el **tile de Ajustes rápidos**, una etiqueta **NFC**, el botón de la app o la notificación de respaldo.

## Más información

- Para compilar, entender la arquitectura, auditar permisos o ajustar parámetros JSON: [`README_AVANZADO.md`](README_AVANZADO.md).
- La app es 100 % offline: no declara `INTERNET`, `ACCESS_NETWORK_STATE`, `WRITE_CONTACTS`, `BLUETOOTH_SCAN`, ubicación ni `QUERY_ALL_PACKAGES`.
- Este repositorio no incluye APKs, modelos de voz, logs, claves, capturas ni tests locales; se excluyen deliberadamente por privacidad y limpieza.
