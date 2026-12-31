package com.copiloto.core.platform

import android.annotation.SuppressLint
import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.AppLogger
import java.util.concurrent.Executor

/**
 * Vinculación de presencia con el coche mediante CompanionDeviceManager (CDM).
 * En Android 13+ usa el callback con `AssociationInfo`; en API 29-32 usa el callback clásico.
 */
class CompanionDeviceHelper(
    private val context: Context,
    private val logger: AppLogger,
) {
    private val manager: CompanionDeviceManager?
        get() = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager

    @Suppress("DEPRECATION")
    fun associatedAddresses(): List<String> {
        val cdm = manager ?: return emptyList()
        return try {
            cdm.associations.mapNotNull { it?.let(::normalizeMac) }
        } catch (e: SecurityException) {
            logger.warn("BT", "CDM_PERMISSION", "Sin permiso para consultar asociaciones CDM: ${e.message}")
            emptyList()
        } catch (e: RuntimeException) {
            logger.warn("BT", "CDM_ERROR", "No se pudieron leer asociaciones CDM: ${e.message}")
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun associate(
        activity: Activity,
        macAddress: String,
        onResult: (AppResult<Unit>) -> Unit,
    ): AppResult<Unit> {
        val cdm = manager ?: return AppResult.Failure(AppError.Unsupported("CompanionDeviceManager no disponible"))
        val mac = normalizeMac(macAddress)
        if (!MAC_REGEX.matches(mac)) return AppResult.Failure(AppError.InvalidInput("Dirección MAC inválida: $macAddress"))
        if (!PermissionUtils.hasBluetoothConnect(activity)) {
            return AppResult.Failure(AppError.Permission(android.Manifest.permission.BLUETOOTH_CONNECT))
        }
        return try {
            val filter = BluetoothDeviceFilter.Builder().setAddress(mac).build()
            val request = AssociationRequest.Builder()
                .addDeviceFilter(filter)
                .setSingleDevice(true)
                .setDisplayName("Kitt Copiloto")
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.associate(request, Executor { it.run() }, object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: IntentSender) {
                        try {
                            activity.startIntentSenderForResult(intentSender, CDM_REQUEST_CODE, null, 0, 0, 0)
                        } catch (e: IntentSender.SendIntentException) {
                            onResult(AppResult.Failure(AppError.Unexpected("No se pudo abrir la confirmación CDM: ${e.message}", e)))
                        }
                    }

                    override fun onAssociationCreated(association: AssociationInfo) {
                        logger.info("BT", "CDM_ASSOCIATED", "Dispositivo vinculado con CDM")
                        CompanionPresenceBus.appeared(association.deviceMacAddress?.toString() ?: mac)
                        onResult(AppResult.Success(Unit))
                    }

                    override fun onFailure(reason: CharSequence?) {
                        logger.warn("BT", "CDM_FAILED", "Fallo CDM: $reason")
                        onResult(AppResult.Failure(AppError.Unsupported("No se pudo vincular el coche: $reason")))
                    }
                })
            } else {
                cdm.associate(request, object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(intentSender: IntentSender) {
                        try {
                            activity.startIntentSenderForResult(intentSender, CDM_REQUEST_CODE, null, 0, 0, 0)
                            onResult(AppResult.Success(Unit))
                        } catch (e: IntentSender.SendIntentException) {
                            onResult(AppResult.Failure(AppError.Unexpected("No se pudo abrir la confirmación CDM: ${e.message}", e)))
                        }
                    }

                    override fun onFailure(reason: CharSequence?) {
                        logger.warn("BT", "CDM_FAILED", "Fallo CDM: $reason")
                        onResult(AppResult.Failure(AppError.Unsupported("No se pudo vincular el coche: $reason")))
                    }
                }, Handler(Looper.getMainLooper()))
            }
            AppResult.Success(Unit)
        } catch (e: SecurityException) {
            AppResult.Failure(AppError.Permission(android.Manifest.permission.BLUETOOTH_CONNECT))
        } catch (e: RuntimeException) {
            AppResult.Failure(AppError.Unexpected("Error CDM: ${e.message}", e))
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun disassociate(macAddress: String): AppResult<Unit> = try {
        manager?.disassociate(normalizeMac(macAddress))
        CompanionPresenceBus.disappeared(macAddress)
        AppResult.Success(Unit)
    } catch (e: SecurityException) {
        AppResult.Failure(AppError.Permission(android.Manifest.permission.BLUETOOTH_CONNECT))
    } catch (e: RuntimeException) {
        AppResult.Failure(AppError.Unexpected("Error desvinculando CDM: ${e.message}", e))
    }

    companion object {
        const val CDM_REQUEST_CODE = 4107
        private val MAC_REGEX = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
    }
}
