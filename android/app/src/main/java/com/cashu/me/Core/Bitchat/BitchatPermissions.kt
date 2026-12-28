package com.cashu.me.Core.Bitchat

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

enum class BitchatBleAvailability {
    Ready,
    HardwareUnavailable,
    PermissionRequired,
    BluetoothOff,
    LocationOff,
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

    /** After a refusal: whether Android would still show its question, or only the settings are left. */
    fun canAskAgain(context: Context): Boolean {
        val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>()
            .firstOrNull() ?: return false
        return requiredPermissions().any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    }

    fun hasBleHardware(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    fun isBluetoothEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter?.isEnabled == true
    }

    fun isLocationReady(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return LocationManagerCompat.isLocationEnabled(locationManager)
    }

    fun evaluate(context: Context): BitchatBleAvailability = when {
        !hasBleHardware(context) -> BitchatBleAvailability.HardwareUnavailable
        !hasAllPermissions(context) -> BitchatBleAvailability.PermissionRequired
        !isBluetoothEnabled(context) -> BitchatBleAvailability.BluetoothOff
        !isLocationReady(context) -> BitchatBleAvailability.LocationOff
        else -> BitchatBleAvailability.Ready
    }
}
