package com.copiloto.core.domain

enum class NavApp {
    MAPS,
    WAZE,
    RADARBOT,
    DEFAULT,
}

enum class MediaAction {
    PAUSE,
    PLAY,
    NEXT,
    REPEAT,
    VOLUME_UP,
    VOLUME_DOWN,
}

enum class StatusKind {
    TIME,
    BATTERY,
}

enum class SearchEngine {
    BRAVE,
    DUCKDUCKGO,
    STARTPAGE,
    SEARXNG,
}

/**
 * AST determinista de órdenes reconocidas. Toda orden ejecutable pasa por aquí.
 */
sealed interface Command {
    data class Navigate(val destination: String, val app: NavApp = NavApp.DEFAULT) : Command
    data class PlayYouTube(val query: String, val app: String? = null) : Command
    data class SearchBrave(val query: String, val engine: SearchEngine? = null) : Command
    data object ReadWhatsApp : Command
    data object ReadLastNotification : Command
    data class CallContact(val contactQuery: String) : Command
    data class MediaControl(val action: MediaAction) : Command
    data class Status(val kind: StatusKind) : Command
    data class Silence(val minutes: Int?) : Command
    data object Cancel : Command
    data object Confirm : Command
    data object Deny : Command
}

enum class ControlIntent {
    CANCEL,
    CONFIRM,
    DENY,
}

sealed interface ParseOutcome {
    data class Matched(
        val command: Command,
        val ruleId: String,
        val normalizedText: String,
        val slots: Map<String, String> = emptyMap(),
        /** True si la coincidencia requirió tolerancia fonética/difusa (no regla exacta). */
        val fuzzy: Boolean = false,
    ) : ParseOutcome

    data class NoMatch(val normalizedText: String) : ParseOutcome
}

/** Resultado de un comando con su correlación y latencia medida por el orquestador. */
data class CommandExecutionSummary(
    val cid: String,
    val commandId: String,
    val success: Boolean,
    val latencyMs: Long,
    val spokenResponse: String? = null,
)
