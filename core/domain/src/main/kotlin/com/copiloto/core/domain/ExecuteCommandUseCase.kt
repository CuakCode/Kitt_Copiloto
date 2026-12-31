package com.copiloto.core.domain

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.map

data class ReadAloudContent(
    val sender: String?,
    val body: String,
    val appLabel: String,
    val messageCount: Int = 1,
)

data class ResolvedContactInfo(
    val displayName: String,
    val phoneNumber: String,
)

data class ActionResponse(
    val text: String,
    val autoPlayArmedPackage: String? = null,
)

/** Acciones de plataforma necesarias para ejecutar órdenes. La implementa la capa app/platform. */
interface CommandActionPort {
    suspend fun navigate(destination: String, app: NavApp): AppResult<String>
    suspend fun playYouTube(query: String, app: String? = null): AppResult<ActionResponse>
    suspend fun searchBrave(query: String, engine: SearchEngine?): AppResult<String>
    suspend fun readWhatsApp(): AppResult<ReadAloudContent>
    suspend fun readLastNotification(): AppResult<ReadAloudContent>
    suspend fun resolveContact(query: String): AppResult<ResolvedContactInfo>
    suspend fun placeCall(phoneNumber: String): AppResult<String>
    suspend fun controlMedia(action: MediaAction): AppResult<String>
    suspend fun reportStatus(kind: StatusKind): AppResult<String>
    fun silenceFor(minutes: Int?): AppResult<String>
}

sealed interface DeferredAction {
    data class Call(val contactName: String, val phoneNumber: String) : DeferredAction
    data class ReadAloud(val content: ReadAloudContent) : DeferredAction
}

data class ConfirmationRequest(
    val kind: Kind,
    val announcement: String,
    val action: DeferredAction,
    val requireExplicitYes: Boolean,
) {
    enum class Kind { CALL, PASSENGER_READ }
}

sealed interface CommandExecution {
    /** Solo hay que locutar el texto; la acción ya se completó. */
    data class Spoken(val text: String, val autoPlayArmedPackage: String? = null) : CommandExecution

    /** La orden requiere confirmación (llamada o modo pasajero); se ejecuta con [ExecuteCommandUseCase.confirm]. */
    data class NeedsConfirmation(val request: ConfirmationRequest) : CommandExecution

    data class Cancelled(val text: String = "Cancelado") : CommandExecution
}

object ReadAloudFormatter {
    fun format(content: ReadAloudContent): String {
        val sender = content.sender?.takeIf { it.isNotBlank() }
        val prefix = when {
            content.messageCount > 1 && sender != null -> "Tienes ${content.messageCount} mensajes de $sender. "
            content.messageCount > 1 -> "Tienes ${content.messageCount} mensajes. "
            sender != null -> "Mensaje de $sender. "
            else -> "Última notificación de ${content.appLabel}. "
        }
        return prefix + content.body.trim()
    }

    fun stripTrailingPunctuation(text: String): String = text.trim().trimEnd('.', '…', ' ')
}

/**
 * Caso de uso de ejecución de órdenes. No conoce Android: depende del puerto [CommandActionPort].
 * Decide cuándo responder directamente y cuándo pedir confirmación (llamadas y modo pasajero).
 */
class ExecuteCommandUseCase(
    private val port: CommandActionPort,
    private val passengerMode: () -> Boolean = { false },
    private val explicitCallConfirmation: () -> Boolean = { false },
) {
    suspend fun execute(command: Command, cid: String): AppResult<CommandExecution> = when (command) {
        Command.Cancel -> AppResult.Success(CommandExecution.Cancelled())
        Command.Confirm, Command.Deny -> AppResult.Failure(AppError.InvalidInput("Confirmación/denegación fuera de contexto"))
        is Command.Navigate -> port.navigate(command.destination, command.app).map { CommandExecution.Spoken(it) }
        is Command.PlayYouTube -> port.playYouTube(command.query, command.app).map { CommandExecution.Spoken(it.text, it.autoPlayArmedPackage) }
        is Command.SearchBrave -> port.searchBrave(command.query, command.engine).map { CommandExecution.Spoken(it) }
        Command.ReadWhatsApp -> handleRead(port.readWhatsApp(), cid)
        Command.ReadLastNotification -> handleRead(port.readLastNotification(), cid)
        is Command.CallContact -> {
            when (val resolved = port.resolveContact(command.contactQuery)) {
                is AppResult.Failure -> resolved
                is AppResult.Success -> {
                    val contact = resolved.value
                    val requireYes = explicitCallConfirmation()
                    val announcement = if (requireYes) {
                        "¿Llamo a ${contact.displayName}? Di sí para confirmar"
                    } else {
                        "Llamando a ${contact.displayName} en 3 segundos, di cancelar"
                    }
                    AppResult.Success(
                        CommandExecution.NeedsConfirmation(
                            ConfirmationRequest(
                                kind = ConfirmationRequest.Kind.CALL,
                                announcement = announcement,
                                action = DeferredAction.Call(contact.displayName, contact.phoneNumber),
                                requireExplicitYes = requireYes,
                            ),
                        ),
                    )
                }
            }
        }
        is Command.MediaControl -> port.controlMedia(command.action).map { CommandExecution.Spoken(it) }
        is Command.Status -> port.reportStatus(command.kind).map { CommandExecution.Spoken(it) }
        is Command.Silence -> port.silenceFor(command.minutes).map { CommandExecution.Spoken(it) }
    }

    /** Ejecuta la acción diferida tras confirmación explícita o ventana de cancelación agotada. */
    suspend fun confirm(request: ConfirmationRequest, cid: String): AppResult<CommandExecution.Spoken> = when (val action = request.action) {
        is DeferredAction.Call -> port.placeCall(action.phoneNumber).map { CommandExecution.Spoken("Llamando a ${action.contactName}") }
        is DeferredAction.ReadAloud -> AppResult.Success(CommandExecution.Spoken(ReadAloudFormatter.format(action.content)))
    }

    private fun handleRead(result: AppResult<ReadAloudContent>, cid: String): AppResult<CommandExecution> = when (result) {
        is AppResult.Failure -> result
        is AppResult.Success -> {
            val content = result.value
            if (passengerMode()) {
                val sender = content.sender?.takeIf { it.isNotBlank() } ?: content.appLabel
                AppResult.Success(
                    CommandExecution.NeedsConfirmation(
                        ConfirmationRequest(
                            kind = ConfirmationRequest.Kind.PASSENGER_READ,
                            announcement = "Nuevo mensaje de $sender, ¿lo leo?",
                            action = DeferredAction.ReadAloud(content),
                            requireExplicitYes = true,
                        ),
                    ),
                )
            } else {
                AppResult.Success(CommandExecution.Spoken(ReadAloudFormatter.format(content)))
            }
        }
    }
}
