package com.copiloto.core.domain

enum class VoiceCommandCategory(
    val id: String,
    val title: String,
    val description: String,
) {
    MUSIC("music", "Música y vídeo", "YouTube, PipePipe, NewPipe, ReVanced, Spotify y controles multimedia."),
    NAVIGATION("navigation", "Navegación", "Rutas y búsquedas en Waze, Google Maps, Radarbot o GPS predeterminado."),
    WEB("web", "Búsqueda web", "Buscadores configurados o navegador por defecto."),
    MESSAGES("messages", "Mensajes y llamadas", "WhatsApp, notificaciones y llamadas con alias personales."),
    UTILITIES("utilities", "Utilidades", "Hora, batería y silencio temporal."),
    CONTROL("control", "Control de Kitt Copiloto", "Confirmar, negar o cancelar la orden en curso."),
}

data class VoiceCommandExample(
    val phrase: String,
    val expectedCommand: Command,
    val expectedRuleId: String,
    /** True si la frase se muestra en la UI como variante tolerante de Whisper. */
    val tolerantExample: Boolean = false,
    /** True si el parser debe marcar `fuzzy=true` para esta frase. */
    val expectFuzzy: Boolean = tolerantExample,
)

data class VoiceCommandEntry(
    val id: String,
    val category: VoiceCommandCategory,
    val title: String,
    val description: String,
    val examples: List<VoiceCommandExample>,
    val requirement: String? = null,
)

/**
 * Fuente única del catálogo visible en la pestaña «Comandos de voz». Cada ejemplo se valida
 * en `VoiceCommandCatalogTest` contra el `IntentParser` real para evitar divergencias UI/parser.
 */
object VoiceCommandCatalog {

    val entries: List<VoiceCommandEntry> = listOf(
        VoiceCommandEntry(
            id = "play_media",
            category = VoiceCommandCategory.MUSIC,
            title = "Reproducir o buscar música y vídeos",
            description = "Abre la búsqueda en YouTube, PipePipe, NewPipe, ReVanced o Spotify. Si no indicas app se usa la primera app de vídeo instalada según la prioridad de Ajustes. También entiende errores típicos de Whisper como «Pone YouTube…» o «Bon en YouTube…».",
            examples = listOf(
                VoiceCommandExample("Pon en YouTube Wonderwall", Command.PlayYouTube("wonderwall", "youtube"), "PLAY_YOUTUBE"),
                VoiceCommandExample("Reproduce wonderwall en you tube", Command.PlayYouTube("wonderwall", "youtube"), "PLAY_YOUTUBE"),
                VoiceCommandExample("Pone YouTube, wonderwall", Command.PlayYouTube("wonderwall", "youtube"), "PLAY_YOUTUBE", tolerantExample = true, expectFuzzy = false),
                VoiceCommandExample("Bon en YouTube, wonderwall", Command.PlayYouTube("wonderwall", "youtube"), "PLAY_YOUTUBE", tolerantExample = true),
            ),
            requirement = "PipePipe/NewPipe/YouTube/ReVanced/Spotify deben estar instalados. El autoplay del primer resultado requiere activar el servicio de accesibilidad opcional.",
        ),
        VoiceCommandEntry(
            id = "open_video_and_search",
            category = VoiceCommandCategory.MUSIC,
            title = "Abrir una app de vídeo y buscar",
            description = "Abre primero la app indicada y lanza la búsqueda en la misma orden.",
            examples = listOf(
                VoiceCommandExample("Abre YouTube y busca wonderwall", Command.PlayYouTube("wonderwall", "youtube"), "PLAY_YOUTUBE"),
                VoiceCommandExample("Abre PipePipe y pon documentales", Command.PlayYouTube("documentales", "pipepipe"), "PLAY_YOUTUBE"),
            ),
            requirement = "La app de vídeo debe estar instalada; PipePipe/NewPipe usan ACTION_SEND con su RouterActivity.",
        ),
        VoiceCommandEntry(
            id = "media_controls",
            category = VoiceCommandCategory.MUSIC,
            title = "Controlar la reproducción actual",
            description = "Envía teclas multimedia al reproductor activo: pausa, reanuda, salta o repite la canción.",
            examples = listOf(
                VoiceCommandExample("Pausa la música", Command.MediaControl(MediaAction.PAUSE), "MEDIA_PAUSE"),
                VoiceCommandExample("Reanuda la música", Command.MediaControl(MediaAction.PLAY), "MEDIA_PLAY"),
                VoiceCommandExample("Siguiente canción", Command.MediaControl(MediaAction.NEXT), "MEDIA_NEXT"),
                VoiceCommandExample("Repite la canción", Command.MediaControl(MediaAction.REPEAT), "MEDIA_REPEAT"),
            ),
            requirement = "Usa los controles multimedia del sistema; no requiere apps concretas.",
        ),
        VoiceCommandEntry(
            id = "media_volume",
            category = VoiceCommandCategory.MUSIC,
            title = "Ajustar el volumen",
            description = "Sube o baja el volumen multimedia del dispositivo.",
            examples = listOf(
                VoiceCommandExample("Sube el volumen", Command.MediaControl(MediaAction.VOLUME_UP), "MEDIA_VOLUME_UP"),
                VoiceCommandExample("Baja el volumen", Command.MediaControl(MediaAction.VOLUME_DOWN), "MEDIA_VOLUME_DOWN"),
            ),
            requirement = "Usa los controles multimedia del sistema; no requiere apps concretas.",
        ),
        VoiceCommandEntry(
            id = "navigate_default",
            category = VoiceCommandCategory.NAVIGATION,
            title = "Navegar con el GPS predeterminado",
            description = "Abre una ruta o búsqueda de destino con el GPS configurado por defecto. Los atajos como «casa», «trabajo» o «gasolinera» se expanden automáticamente.",
            examples = listOf(
                VoiceCommandExample("Llévame a casa", Command.Navigate("Casa", NavApp.DEFAULT), "NAVIGATE_DEFAULT"),
                VoiceCommandExample("Ruta a Barcelona", Command.Navigate("barcelona", NavApp.DEFAULT), "NAVIGATE_DEFAULT"),
            ),
            requirement = "Usa el GPS por defecto configurado en app_priorities.json o el que acepte el enlace geo:.",
        ),
        VoiceCommandEntry(
            id = "navigate_app",
            category = VoiceCommandCategory.NAVIGATION,
            title = "Navegar con Waze, Maps o Radarbot",
            description = "Fuerza la app de navegación indicada y busca destino o ruta.",
            examples = listOf(
                VoiceCommandExample("Navega con Waze a Valencia", Command.Navigate("valencia", NavApp.WAZE), "NAVIGATE_APP"),
                VoiceCommandExample("Busca en Google Maps el acuario", Command.Navigate("el acuario", NavApp.MAPS), "NAVIGATE_APP"),
                VoiceCommandExample("Ruta con Radarbot hasta Sevilla", Command.Navigate("sevilla", NavApp.RADARBOT), "NAVIGATE_APP"),
                VoiceCommandExample("Busca la gasolinera en Waze", Command.Navigate("la gasolinera", NavApp.WAZE), "NAVIGATE_APP"),
            ),
            requirement = "La app indicada debe estar instalada y declarada en <queries> del manifiesto.",
        ),
        VoiceCommandEntry(
            id = "web_search_brave",
            category = VoiceCommandCategory.WEB,
            title = "Buscar en Brave o abrir búsqueda web",
            description = "Busca en Brave (instalado) o en el navegador por defecto con el motor configurado.",
            examples = listOf(
                VoiceCommandExample("Busca en Brave recetas de paella", Command.SearchBrave("recetas de paella", SearchEngine.BRAVE), "SEARCH_BRAVE"),
                VoiceCommandExample("Abre Brave y busca recetas de paella", Command.SearchBrave("recetas de paella", null), "SEARCH_BRAVE"),
                VoiceCommandExample("Busca en internet cómo cambiar una rueda", Command.SearchBrave("como cambiar una rueda", null), "SEARCH_BRAVE"),
            ),
        ),
        VoiceCommandEntry(
            id = "web_search_engines",
            category = VoiceCommandCategory.WEB,
            title = "Elegir otro buscador",
            description = "Usa los motores configurados en app_priorities.json: DuckDuckGo, Startpage o SearXNG.",
            examples = listOf(
                VoiceCommandExample("Busca en DuckDuckGo vuelos baratos", Command.SearchBrave("vuelos baratos", SearchEngine.DUCKDUCKGO), "SEARCH_BRAVE"),
                VoiceCommandExample("Busca en Startpage noticias de hoy", Command.SearchBrave("noticias de hoy", SearchEngine.STARTPAGE), "SEARCH_BRAVE"),
                VoiceCommandExample("Busca en SearXNG recetas veganas", Command.SearchBrave("recetas veganas", SearchEngine.SEARXNG), "SEARCH_BRAVE"),
            ),
        ),
        VoiceCommandEntry(
            id = "read_whatsapp",
            category = VoiceCommandCategory.MESSAGES,
            title = "Leer mensajes de WhatsApp",
            description = "Lee el último mensaje o los mensajes recientes de WhatsApp desde el búfer volátil en RAM. Si el modo pasajero está activo, pregunta antes de leer.",
            examples = listOf(
                VoiceCommandExample("Lee el último WhatsApp", Command.ReadWhatsApp, "READ_WHATSAPP"),
                VoiceCommandExample("Lee whatsapp", Command.ReadWhatsApp, "READ_WHATSAPP"),
                VoiceCommandExample("¿Qué me ha dicho en WhatsApp?", Command.ReadWhatsApp, "READ_WHATSAPP"),
            ),
            requirement = "Requiere acceso a notificaciones; el contenido solo vive en RAM y nunca se escribe en disco.",
        ),
        VoiceCommandEntry(
            id = "read_notification",
            category = VoiceCommandCategory.MESSAGES,
            title = "Leer la última notificación",
            description = "Lee la última notificación relevante permitida por la política de privacidad (banca, 2FA y correo corporativo quedan excluidos).",
            examples = listOf(
                VoiceCommandExample("Lee la última notificación", Command.ReadLastNotification, "READ_LAST_NOTIFICATION"),
                VoiceCommandExample("¿Qué notificaciones tengo?", Command.ReadLastNotification, "READ_LAST_NOTIFICATION"),
                VoiceCommandExample("Lee el último aviso", Command.ReadLastNotification, "READ_LAST_NOTIFICATION"),
            ),
            requirement = "Requiere acceso a notificaciones.",
        ),
        VoiceCommandEntry(
            id = "call_contact",
            category = VoiceCommandCategory.MESSAGES,
            title = "Llamar a un contacto",
            description = "Resuelve el nombre contra la agenda local usando coincidencia fonética española y alias personales. Antes de llamar anuncia una cuenta atrás o pide confirmación explícita.",
            examples = listOf(
                VoiceCommandExample("Llama a mamá", Command.CallContact("mama"), "CALL_CONTACT"),
                VoiceCommandExample("Marca al taller", Command.CallContact("taller"), "CALL_CONTACT"),
                VoiceCommandExample("Haz una llamada a Juan Pérez", Command.CallContact("juan perez"), "CALL_CONTACT"),
                VoiceCommandExample("Llama a papá", Command.CallContact("papa"), "CALL_CONTACT"),
            ),
            requirement = "Requiere READ_CONTACTS y CALL_PHONE; los alias se configuran en Ajustes > Alias personales de contactos. Los datos de contactos no se registran en logs.",
        ),
        VoiceCommandEntry(
            id = "status_time",
            category = VoiceCommandCategory.UTILITIES,
            title = "Consultar la hora",
            description = "Responde con la hora local del dispositivo.",
            examples = listOf(
                VoiceCommandExample("¿Qué hora es?", Command.Status(StatusKind.TIME), "STATUS_TIME"),
                VoiceCommandExample("Dime la hora", Command.Status(StatusKind.TIME), "STATUS_TIME"),
            ),
        ),
        VoiceCommandEntry(
            id = "status_battery",
            category = VoiceCommandCategory.UTILITIES,
            title = "Consultar la batería",
            description = "Responde con el estado y porcentaje de batería.",
            examples = listOf(
                VoiceCommandExample("¿Cuánta batería tengo?", Command.Status(StatusKind.BATTERY), "STATUS_BATTERY"),
                VoiceCommandExample("Nivel de batería", Command.Status(StatusKind.BATTERY), "STATUS_BATTERY"),
            ),
        ),
        VoiceCommandEntry(
            id = "silence",
            category = VoiceCommandCategory.UTILITIES,
            title = "Silenciar temporalmente",
            description = "Pausa la escucha durante los minutos indicados o de forma indefinida.",
            examples = listOf(
                VoiceCommandExample("Silencia 15 minutos", Command.Silence(15), "SILENCE_MINUTES"),
                VoiceCommandExample("Silencia diez minutos", Command.Silence(10), "SILENCE_MINUTES"),
                VoiceCommandExample("Modo silencio", Command.Silence(null), "SILENCE_MINUTES"),
                VoiceCommandExample("Silencia todo", Command.Silence(null), "SILENCE_MINUTES"),
            ),
        ),
        VoiceCommandEntry(
            id = "confirm_deny",
            category = VoiceCommandCategory.CONTROL,
            title = "Confirmar o negar",
            description = "Responde a una confirmación de llamada o de lectura en modo pasajero.",
            examples = listOf(
                VoiceCommandExample("Sí", Command.Confirm, "CONTROL_CONFIRM"),
                VoiceCommandExample("Vale", Command.Confirm, "CONTROL_CONFIRM"),
                VoiceCommandExample("No", Command.Deny, "CONTROL_DENY"),
                VoiceCommandExample("No gracias", Command.Deny, "CONTROL_DENY"),
            ),
        ),
        VoiceCommandEntry(
            id = "cancel",
            category = VoiceCommandCategory.CONTROL,
            title = "Cancelar la orden en curso",
            description = "Detiene la escucha, la transcripción o una acción pendiente. También puedes pulsar el botón grande CANCELAR durante la escucha.",
            examples = listOf(
                VoiceCommandExample("Cancela", Command.Cancel, "CONTROL_CANCEL"),
                VoiceCommandExample("Para", Command.Cancel, "CONTROL_CANCEL"),
                VoiceCommandExample("Olvídalo", Command.Cancel, "CONTROL_CANCEL"),
            ),
        ),
    )

    fun filtered(category: VoiceCommandCategory?, query: String): List<VoiceCommandEntry> {
        val normalizedQuery = SpanishPhoneticNormalizer.normalizeText(query)
        return entries.filter { entry ->
            val categoryOk = category == null || entry.category == category
            val queryOk = normalizedQuery.isEmpty() ||
                SpanishPhoneticNormalizer.normalizeText(
                    (listOf(entry.title, entry.description, entry.requirement.orEmpty()) +
                        entry.examples.map { it.phrase }).joinToString(" "),
                ).contains(normalizedQuery)
            categoryOk && queryOk
        }
    }
}
