package com.cashu.me.Core.Bitchat

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class BitchatBleAvailability {
    Ready,
    HardwareUnavailable,
    PermissionRequired,
    BluetoothOff,
}

object BitchatPermissions {
    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasAllPermissions(context: Context): Boolean =
        requiredPermissions().all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }

    fun hasBleHardware(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    fun isBluetoothEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter?.isEnabled == true
    }

    fun evaluate(context: Context): BitchatBleAvailability = when {
        !hasBleHardware(context) -> BitchatBleAvailability.HardwareUnavailable
        !hasAllPermissions(context) -> BitchatBleAvailability.PermissionRequired
        !isBluetoothEnabled(context) -> BitchatBleAvailability.BluetoothOff
        else -> BitchatBleAvailability.Ready
    }
}
