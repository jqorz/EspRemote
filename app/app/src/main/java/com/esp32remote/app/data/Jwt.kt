package com.esp32remote.app.data

import org.json.JSONObject
import java.util.Base64

/** Helpers for the JWT tokens the RainMaker cloud hands out. */
internal object Jwt {

    /** Payload of a JWT as JSON, or null when the token is not a well formed JWT. */
    fun payload(token: String): JSONObject? = runCatching {
        val encoded = token.split('.')[1]
        JSONObject(String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8))
    }.getOrNull()

    /** True when the token is unusable or its "exp" is within [leewaySeconds]. */
    fun isExpired(token: String, leewaySeconds: Long = 30): Boolean {
        val expires = payload(token)?.optLong("exp", 0L) ?: return true
        return System.currentTimeMillis() / 1000 >= expires - leewaySeconds
    }

    /** The RainMaker user id stored in the ID token, or null. */
    fun userId(idToken: String): String? =
        payload(idToken)?.optString("custom:user_id")?.takeIf { it.isNotEmpty() }
}
