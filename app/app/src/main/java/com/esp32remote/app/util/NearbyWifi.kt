package com.esp32remote.app.util

import android.content.Context
import android.net.wifi.WifiManager

/**
 * Wi-Fi networks the phone knows about.
 * Android only discloses SSIDs with ACCESS_FINE_LOCATION (and, from Android 13, with
 * NEARBY_WIFI_DEVICES), so every function fails soft and returns nothing.
 */
object NearbyWifi {

    /** SSID of the network the phone is connected to, or null. */
    @Suppress("DEPRECATION")
    fun currentSsid(context: Context): String? {
        val wifi = manager(context) ?: return null
        return try {
            cleanSsid(wifi.connectionInfo.ssid)
        } catch (e: SecurityException) {
            null
        }
    }

    /** SSIDs from the scan results of the phone. Asks for a fresh scan first. */
    @Suppress("DEPRECATION")
    fun scan(context: Context): List<String> {
        val wifi = manager(context) ?: return emptyList()
        return try {
            wifi.startScan()
            wifi.scanResults.orEmpty().mapNotNull { cleanSsid(it.SSID) }.distinct()
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    private fun manager(context: Context): WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    /** Removes the quotes Android puts around SSIDs and drops the placeholder of unknown networks. */
    private fun cleanSsid(ssid: String?): String? =
        ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
}
