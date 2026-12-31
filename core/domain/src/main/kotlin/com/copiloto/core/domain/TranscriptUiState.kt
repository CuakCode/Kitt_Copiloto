package com.copiloto.core.domain

/**
 * Actualizaciones puras de [DrivingStatus] para mostrar en la UI (RAM local del dispositivo)
 * qué entendió Whisper y qué decidió el parser. El texto literal nunca se escribe en los
 * logs JSONL exportables: allí solo va `pii.transcript` redactado.
 */
object TranscriptUiState {

    fun afterTranscribe(
        status: DrivingStatus,
        transcript: String,
        modelId: String,
        sttMs: Long,
        outcome: ParseOutcome,
    ): DrivingStatus {
        val base = status.copy(
            lastTranscript = transcript,
            lastTranscriptModelId = modelId,
            lastTranscriptMs = sttMs,
        )
        return when (outcome) {
            is ParseOutcome.Matched -> base.copy(
                lastParseStatus = if (outcome.fuzzy) "MATCH (tolerante): ${outcome.ruleId}" else "MATCH: ${outcome.ruleId}",
                lastParseDetail = describeCommand(outcome.command),
            )
            is ParseOutcome.NoMatch -> base.copy(
                lastParseStatus = "NO_MATCH",
                lastParseDetail = "Sin comando reconocible",
            )
        }
    }

    fun afterConfirmationTranscript(
        status: DrivingStatus,
        transcript: String,
        modelId: String,
        sttMs: Long,
        detail: String,
    ): DrivingStatus = status.copy(
        lastTranscript = transcript,
        lastTranscriptModelId = modelId,
        lastTranscriptMs = sttMs,
        lastParseStatus = "CONFIRMACION",
        lastParseDetail = detail,
    )

    fun afterExecutionSuccess(status: DrivingStatus, baseDetail: String, message: String): DrivingStatus =
        status.copy(
            lastParseDetail = if (message.isBlank()) baseDetail else "$baseDetail → $message",
        )

    fun afterExecutionFailure(status: DrivingStatus, ruleId: String, errorMessage: String): DrivingStatus =
        status.copy(
            lastParseStatus = "ERROR: $ruleId",
            lastParseDetail = "Fallo al ejecutar: $errorMessage",
        )

    fun describeCommand(command: Command): String = when (command) {
        is Command.PlayYouTube -> "${command.app ?: "youtube"} / ${command.query}"
        is Command.Navigate -> "${command.app.name.lowercase()} / ${command.destination}"
        is Command.SearchBrave -> "${command.engine?.name?.lowercase() ?: "brave"} / ${command.query}"
        is Command.CallContact -> command.contactQuery
        is Command.MediaControl -> command.action.name.lowercase()
        is Command.Status -> command.kind.name.lowercase()
        is Command.Silence -> command.minutes?.let { "$it minutos" } ?: "silencio indefinido"
        Command.ReadWhatsApp -> "leer whatsapp"
        Command.ReadLastNotification -> "leer última notificación"
        Command.Cancel -> "cancelar"
        Command.Confirm -> "confirmar"
        Command.Deny -> "denegar"
    }
}
