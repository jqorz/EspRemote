package com.esp32remote.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The tokens of a signed in RainMaker user, plus the user id carried by the ID token. */
data class Session(
    val userId: String,
    val accessToken: String,
    val idToken: String,
    val refreshToken: String,
)

/** Keeps the RainMaker session in the app's private storage and publishes it as state. */
class SessionStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("rainmaker_session", Context.MODE_PRIVATE)

    private val _session = MutableStateFlow(read())
    val session: StateFlow<Session?> = _session

    private fun read(): Session? {
        val access = prefs.getString(KEY_ACCESS, null) ?: return null
        val id = prefs.getString(KEY_ID, null) ?: return null
        val refresh = prefs.getString(KEY_REFRESH, null) ?: return null
        return Session(Jwt.userId(id).orEmpty(), access, id, refresh)
    }

    fun save(accessToken: String, idToken: String, refreshToken: String) {
        prefs.edit()
            .putString(KEY_ACCESS, accessToken)
            .putString(KEY_ID, idToken)
            .putString(KEY_REFRESH, refreshToken)
            .apply()
        _session.value = read()
    }

    fun clear() {
        prefs.edit().clear().apply()
        _session.value = null
    }

    private companion object {
        const val KEY_ACCESS = "access_token"
        const val KEY_ID = "id_token"
        const val KEY_REFRESH = "refresh_token"
    }
}
