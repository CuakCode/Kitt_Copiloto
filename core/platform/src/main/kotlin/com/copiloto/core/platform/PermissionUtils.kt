package com.copiloto.core.platform

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object PermissionUtils {
    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Permiso especial "Aparecer sobre otras apps"; exención para lanzar apps desde el FGS. */
    fun hasOverlayPermission(context: Context): Boolean = android.provider.Settings.canDrawOverlays(context)

    fun hasRecordAudio(context: Context): Boolean = has(context, Manifest.permission.RECORD_AUDIO)
    fun hasReadContacts(context: Context): Boolean = has(context, Manifest.permission.READ_CONTACTS)
    fun hasCallPhone(context: Context): Boolean = has(context, Manifest.permission.CALL_PHONE)
    fun hasNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) has(context, Manifest.permission.POST_NOTIFICATIONS) else true

    fun hasBluetoothConnect(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            has(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            has(context, Manifest.permission.BLUETOOTH)
        }

    fun isBluetoothEnabled(context: Context): Boolean {
        if (!hasBluetoothConnect(context)) return false
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
        val adapter: BluetoothAdapter = manager.adapter ?: return false
        return try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        }
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = android.provider.Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        return enabled.split(':').any { it.startsWith(context.packageName) }
    }

    fun isAccessibilityServiceEnabled(context: Context, serviceClass: Class<*>): Boolean {
        val expected = "${context.packageName}/${serviceClass.name}"
        val enabled = android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }
}
