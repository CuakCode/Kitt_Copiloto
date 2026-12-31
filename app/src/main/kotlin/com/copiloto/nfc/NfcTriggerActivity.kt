package com.copiloto.nfc

import android.app.Activity
import android.nfc.NfcAdapter
import android.os.Bundle
import com.copiloto.core.common.AppLogger
import com.copiloto.core.platform.ServiceContract
import com.copiloto.service.ServiceStartGate
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Trampolín NFC sin interfaz. Solo acepta las acciones NDEF_DISCOVERED / TECH_DISCOVERED
 * declaradas en el manifiesto; ignora por completo extras y datos del Intent y lanza el
 * servicio con una acción fija (sin redirección de Intents).
 */
class NfcTriggerActivity : Activity(), KoinComponent {

    private val logger: AppLogger by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val action = intent?.action
            if (action != NfcAdapter.ACTION_NDEF_DISCOVERED && action != NfcAdapter.ACTION_TECH_DISCOVERED) {
                logger.warn("NFC", "INVALID_INTENT", "Intención NFC no permitida; se ignora")
                return
            }
            logger.info("NFC", "TRIGGER", "Etiqueta NFC leída: activando asistente")
            ServiceStartGate.start(applicationContext, ServiceContract.ACTION_NFC_TRIGGER, logger)
        } finally {
            finish()
        }
    }
}
