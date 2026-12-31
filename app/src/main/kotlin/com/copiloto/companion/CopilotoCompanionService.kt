package com.copiloto.companion

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import androidx.annotation.RequiresApi
import com.copiloto.core.common.AppLogger
import com.copiloto.core.platform.CompanionPresenceBus
import com.copiloto.core.platform.ServiceContract
import com.copiloto.service.ServiceStartGate
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Servicio de presencia CompanionDeviceManager. Al aparecer el coche vinculado publica la
 * presencia y solicita el armado; si Android bloquea el FGS en segundo plano, ServiceStartGate
 * deja la notificación prioritaria de un toque.
 */
@RequiresApi(Build.VERSION_CODES.S)
class CopilotoCompanionService : CompanionDeviceService(), KoinComponent {

    private val logger: AppLogger by inject()

    private fun macOf(association: AssociationInfo): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) association.deviceMacAddress?.toString() else null

    override fun onDeviceAppeared(association: AssociationInfo) {
        val mac = macOf(association)
        logger.info("BT", "CDM_APPEARED", "Dispositivo CDM presente", metrics = mapOf("macKnown" to if (mac != null) 1.0 else 0.0))
        CompanionPresenceBus.appeared(mac)
        ServiceStartGate.start(this, ServiceContract.ACTION_COMPANION_ARM, logger)
    }

    override fun onDeviceDisappeared(association: AssociationInfo) {
        val mac = macOf(association)
        logger.info("BT", "CDM_DISAPPEARED", "Dispositivo CDM ausente")
        CompanionPresenceBus.disappeared(mac)
    }

    override fun onDeviceAppeared(macAddress: String) {
        logger.info("BT", "CDM_APPEARED", "Dispositivo CDM presente")
        CompanionPresenceBus.appeared(macAddress)
        ServiceStartGate.start(this, ServiceContract.ACTION_COMPANION_ARM, logger)
    }

    override fun onDeviceDisappeared(macAddress: String) {
        logger.info("BT", "CDM_DISAPPEARED", "Dispositivo CDM ausente")
        CompanionPresenceBus.disappeared(macAddress)
    }
}
