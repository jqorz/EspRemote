package com.esp32remote.app.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Runtime permissions, in the combinations the app needs them. */
object Permissions {

    /** What the "add device" flow needs before it touches Bluetooth or Wi-Fi. */
    fun forProvisioning(): Array<String> = buildList {
        // Up to Android 11 a BLE scan needs the location permission.
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
    }.toTypedArray()

    /** The permissions of [permissions] that have not been granted. */
    fun missing(context: Context, permissions: Array<out String>): List<String> =
        permissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
}
