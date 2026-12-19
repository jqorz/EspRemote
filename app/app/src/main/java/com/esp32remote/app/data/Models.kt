package com.esp32remote.app.data

import org.json.JSONArray
import org.json.JSONObject

/** JSON helpers for the loosely typed values of RainMaker parameters. */

/** Value of a JSON node as something the UI can show: nested objects become text. */
fun Any?.jsonValue(): Any? = when (this) {
    null, JSONObject.NULL -> null
    is JSONObject, is JSONArray -> toString()
    else -> this
}

/** All members of a JSON object as a map. */
fun JSONObject.toValueMap(): Map<String, Any?> =
    keys().asSequence().associateWith { opt(it).jsonValue() }

/** All members of a JSON array of strings. */
fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }
}

/** A string member of a JSON object, or null when it is missing or empty. */
fun JSONObject.optStringOrNull(key: String): String? = optString(key).ifEmpty { null }

/** One parameter of a device or service, as declared in the node configuration. */
class RmParam(
    val name: String,
    val type: String?,
    val dataType: String?,
    val uiType: String?,
    val properties: List<String>,
    val bounds: JSONObject?,
    val validStrings: List<String>?,
) {
    val writable: Boolean get() = properties.contains("write")

    /** A numeric entry of "bounds", or null when it is missing or not a number. */
    fun bound(key: String): Double? {
        val json = bounds ?: return null
        return when (val value = json.opt(key)) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }
    }

    /** Values a dropdown offers: "valid_strs", or the values listed in "bounds.min" / "bounds.max". */
    fun dropdownValues(): List<Any?> {
        validStrings?.let { return it }
        val json = bounds ?: return emptyList()
        val listed = mutableListOf<Any?>()
        for (key in listOf("min", "max")) {
            val value = json.opt(key)
            if (value is JSONArray) listed.addAll((0 until value.length()).map { value.opt(it) })
        }
        return listed.distinct()
    }

    companion object {
        fun parse(json: JSONObject) = RmParam(
            name = json.optString("name"),
            type = json.optStringOrNull("type"),
            dataType = json.optStringOrNull("data_type"),
            uiType = json.optStringOrNull("ui_type"),
            properties = json.optJSONArray("properties").toStringList(),
            bounds = json.optJSONObject("bounds"),
            validStrings = json.optJSONArray("valid_strs").toStringList(),
        )
    }
}

/** A device of a node, or one of its services (OTA, Time, System, ...). */
class RmDevice(
    /** Key of the device in the parameter JSON, e.g. "Switch1" or "System". */
    val name: String,
    val type: String?,
    val displayName: String,
    val primaryParamName: String?,
    val params: List<RmParam>,
) {
    val primaryParam: RmParam? get() = params.firstOrNull { it.name == primaryParamName }
    val paramByName: Map<String, RmParam> get() = params.associateBy { it.name }
}

/** A node (one ESP32) as the cloud reports it. */
class RmNode(
    val id: String,
    val type: String?,
    val name: String,
    val model: String?,
    val firmwareVersion: String?,
    val isPrimaryUser: Boolean,
    val connected: Boolean,
    /** Epoch seconds of the last connectivity change reported by the cloud. */
    val lastSeen: Long?,
    val devices: List<RmDevice>,
    val services: List<RmDevice>,
    /** Current parameter values, keyed by device (or service) name and then parameter name. */
    val values: Map<String, Map<String, Any?>>,
) {
    val serviceByName: Map<String, RmDevice> get() = services.associateBy { it.name }

    /** The node with all parameter values replaced. */
    fun withValues(values: Map<String, Map<String, Any?>>): RmNode = RmNode(
        id, type, name, model, firmwareVersion, isPrimaryUser, connected, lastSeen, devices, services, values,
    )

    /** The node with one parameter value replaced. */
    fun withValue(device: String, param: String, value: Any?): RmNode =
        withValues(values + (device to (values[device].orEmpty() + (param to value))))

    companion object {
        /** Parses one entry of "node_details" of `GET user/nodes`. */
        fun parse(json: JSONObject): RmNode {
            val values = json.optJSONObject("params")
            val config = json.optJSONObject("config") ?: JSONObject()
            val info = config.optJSONObject("info")
            val connectivity = json.optJSONObject("status")?.optJSONObject("connectivity")

            fun parseGroup(key: String): List<RmDevice> {
                val group = config.optJSONArray(key) ?: return emptyList()
                return (0 until group.length()).mapNotNull { group.optJSONObject(it) }.map { device ->
                    val deviceName = device.optString("name")
                    val deviceValues = values?.optJSONObject(deviceName)
                    val params = device.optJSONArray("params")?.let { array ->
                        (0 until array.length()).mapNotNull { array.optJSONObject(it) }.map(RmParam::parse)
                    } ?: emptyList()
                    val nameParam = params.firstOrNull { it.type == "esp.param.name" }
                    val displayName = nameParam?.let { param -> deviceValues?.optString(param.name) }
                        ?.takeIf { it.isNotEmpty() } ?: deviceName
                    RmDevice(
                        name = deviceName,
                        type = device.optStringOrNull("type"),
                        displayName = displayName,
                        primaryParamName = device.optStringOrNull("primary"),
                        params = params,
                    )
                }
            }

            val parsedValues = values?.keys()?.asSequence()?.associateWith { key ->
                values.optJSONObject(key)?.toValueMap() ?: emptyMap()
            } ?: emptyMap()

            return RmNode(
                id = json.optString("node_id"),
                type = json.optStringOrNull("node_type"),
                name = info?.optStringOrNull("name") ?: json.optString("node_id"),
                model = info?.optStringOrNull("model"),
                firmwareVersion = info?.optStringOrNull("fw_version"),
                isPrimaryUser = json.optBoolean("primary", false),
                connected = connectivity?.optBoolean("connected", false) ?: false,
                lastSeen = connectivity?.let { it.optLong("timestamp").takeIf { ts -> ts > 0 } },
                devices = parseGroup("devices"),
                services = parseGroup("services"),
                values = parsedValues,
            )
        }
    }
}
