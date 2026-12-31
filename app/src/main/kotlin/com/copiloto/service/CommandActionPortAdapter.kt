package com.copiloto.service

import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppLogger
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.map
import com.copiloto.core.domain.ActionResponse
import com.copiloto.core.domain.ContactAlias
import com.copiloto.core.domain.CommandActionPort
import com.copiloto.core.domain.MediaAction
import com.copiloto.core.domain.NavApp
import com.copiloto.core.domain.ReadAloudContent
import com.copiloto.core.domain.ResolvedContactInfo
import com.copiloto.core.domain.SearchEngine
import com.copiloto.core.domain.StatusKind
import com.copiloto.core.platform.ContactResolver
import com.copiloto.core.platform.DeviceStatusProvider
import com.copiloto.core.platform.IntentLauncher
import com.copiloto.core.platform.NotificationBufferService

/** Adapta los puertos de dominio a los componentes Android de core:platform. */
class CommandActionPortAdapter(
    private val logger: AppLogger,
    private val contactResolver: ContactResolver,
    private val intentLauncher: IntentLauncher,
    private val deviceStatusProvider: DeviceStatusProvider,
    private val aliasProvider: suspend () -> List<ContactAlias>,
    private val silenceHandler: (Int?) -> AppResult<String>,
) : CommandActionPort {

    override suspend fun navigate(destination: String, app: NavApp): AppResult<String> =
        intentLauncher.launchNavigation(destination, app).map { it.description }

    override suspend fun playYouTube(query: String, app: String?): AppResult<ActionResponse> =
        intentLauncher.searchYouTube(query, app).map { ActionResponse(it.description, it.autoPlayArmedFor) }

    override suspend fun searchBrave(query: String, engine: SearchEngine?): AppResult<String> =
        intentLauncher.searchBrave(query, engine).map { it.description }

    override suspend fun readWhatsApp(): AppResult<ReadAloudContent> =
        NotificationBufferService.readLatestWhatsAppResult()

    override suspend fun readLastNotification(): AppResult<ReadAloudContent> =
        NotificationBufferService.readLatestNotificationResult()

    override suspend fun resolveContact(query: String): AppResult<ResolvedContactInfo> {
        val aliases = aliasProvider()
        return contactResolver.resolve(query, aliases).map { ResolvedContactInfo(it.displayName, it.phoneNumber) }
    }

    override suspend fun placeCall(phoneNumber: String): AppResult<String> =
        intentLauncher.placeCall(phoneNumber).map { it.description }

    override suspend fun controlMedia(action: MediaAction): AppResult<String> =
        intentLauncher.controlMedia(action).map { it.description }

    override suspend fun reportStatus(kind: StatusKind): AppResult<String> = when (kind) {
        StatusKind.TIME -> AppResult.Success(deviceStatusProvider.timeSpeech())
        StatusKind.BATTERY -> AppResult.Success(deviceStatusProvider.batterySpeech())
    }

    override fun silenceFor(minutes: Int?): AppResult<String> = silenceHandler(minutes)
}
