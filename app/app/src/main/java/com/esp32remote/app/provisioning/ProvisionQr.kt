package com.esp32remote.app.provisioning

import com.esp32remote.app.data.optStringOrNull
import org.json.JSONException
import org.json.JSONObject

/** What a RainMaker provisioning QR code contains. */
class ProvisionQr(
    /** Bluetooth name of the node, e.g. "PROV_1A2B3C". */
    val deviceName: String,
    val pop: String?,
    /** User name for Security 2, if the code carries one. */
    val username: String?,
)

/**
 * Parses the payload of a provisioning QR code: the JSON the node prints on its serial
 * console (`{"ver":"v1","name":"PROV_xxxxxx","pop":"ab12cd","transport":"ble"}`) or the
 * compact form `NP:<name>|<pop>|<transport>`. Returns null for anything else.
 */
fun parseProvisionQr(raw: String): ProvisionQr? {
    val text = raw.trim()
    val qr = when {
        text.startsWith("NP:") -> {
            val fields = text.removePrefix("NP:").split('|')
            ProvisionQr(
                deviceName = fields.getOrElse(0) { "" }.trim(),
                pop = fields.getOrNull(1)?.takeIf { it.isNotEmpty() },
                username = null,
            )
        }

        text.startsWith("{") -> try {
            JSONObject(text)
        } catch (e: JSONException) {
            null
        }?.let { json ->
            ProvisionQr(
                deviceName = json.optString("name").trim(),
                pop = json.optStringOrNull("pop"),
                username = json.optStringOrNull("username"),
            )
        }

        else -> null
    }
    return qr?.takeIf { it.deviceName.isNotBlank() }
}
