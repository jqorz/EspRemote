package com.esp32remote.app.data

import android.util.Log
import com.esp32remote.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Addresses of the cloud. The defaults come from app/build.gradle.kts. */
class RainMakerConfig(
    val baseUrl: String = BuildConfig.RAINMAKER_BASE_URL,
    val version: String = "v1",
    val claimBaseUrl: String = BuildConfig.RAINMAKER_CLAIM_BASE_URL,
) {
    /** Base of every REST call: the API version is part of the path. */
    val apiBaseUrl: String get() = baseUrl.trimEnd('/') + "/" + version
}

open class RainMakerException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The cloud could not be reached at all; the request may be retried. */
class NetworkException(cause: Throwable) : RainMakerException("连不上 RainMaker 云端，请检查手机网络", cause)

/** The session is gone: the user has to sign in again. */
class SessionExpiredException : RainMakerException("登录已过期，请重新登录")

/** The cloud answered with an error status. */
class ApiError(val httpCode: Int, val errorCode: String?, message: String) : RainMakerException(message)

/** The signed in user, as `GET user2` reports it. */
class UserInfo(val userId: String, val email: String)

/** Answer of `GET user/nodes/ota_update`. */
class OtaInfo(val available: Boolean, val description: String, val firmwareVersion: String?, val jobId: String?)

/**
 * Client of the REST API that the official RainMaker phone apps use.
 *
 * Every call is `https://api.rainmaker.espressif.com/v1/<path>` with the access token in the
 * `Authorization` header. The access token is refreshed with the refresh token when it expired.
 */
class RainMakerApi(
    private val session: SessionStore,
    private val config: RainMakerConfig = RainMakerConfig(),
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(CallLogger)
        .build(),
) {
    private val refreshLock = Any()

    // ---- account ---------------------------------------------------------------------------------

    /** Signs in with email and password and stores the session. */
    suspend fun login(email: String, password: String) {
        io {
            val answer = sendJson(
                "POST", "login2", authenticated = false,
                body = JSONObject().put("user_name", email.trim()).put("password", password),
            )
            session.save(
                accessToken = answer.getString("accesstoken"),
                idToken = answer.getString("idtoken"),
                refreshToken = answer.getString("refreshtoken"),
            )
        }
    }

    /** Creates an account. The cloud mails a verification code that [confirmSignUp] needs. */
    suspend fun signUp(email: String, password: String) {
        io {
            sendJson(
                "POST", "user2", authenticated = false,
                body = JSONObject().put("user_name", email.trim()).put("password", password),
            )
        }
    }

    /** Confirms the account with the code from the verification mail. */
    suspend fun confirmSignUp(email: String, code: String) {
        io {
            sendJson(
                "POST", "user2", authenticated = false,
                body = JSONObject().put("user_name", email.trim()).put("verification_code", code.trim()),
            )
        }
    }

    /** Asks the cloud to mail a code for resetting the password. */
    suspend fun forgotPassword(email: String) {
        io {
            sendJson(
                "PUT", "forgotpassword2", authenticated = false,
                body = JSONObject().put("user_name", email.trim()),
            )
        }
    }

    /** Sets a new password with the code from [forgotPassword]. */
    suspend fun resetPassword(email: String, code: String, newPassword: String) {
        io {
            sendJson(
                "PUT", "forgotpassword2", authenticated = false,
                body = JSONObject()
                    .put("user_name", email.trim())
                    .put("password", newPassword)
                    .put("verification_code", code.trim()),
            )
        }
    }

    /** Changes the password of the signed in user. The session ends afterwards. */
    suspend fun changePassword(oldPassword: String, newPassword: String) {
        io {
            sendJson("PUT", "password2", body = JSONObject().put("password", oldPassword).put("newpassword", newPassword))
        }
    }

    /** Signs out. The local session is dropped even when the cloud cannot be reached. */
    suspend fun logout() {
        try {
            io { sendJson("POST", "logout2", body = JSONObject().put("logout_all", false)) }
        } finally {
            session.clear()
        }
    }

    suspend fun userInfo(): UserInfo = io {
        val answer = sendJson("GET", "user2", query = mapOf("custom_data" to false))
        UserInfo(answer.optString("user_id"), answer.optString("user_name"))
    }

    // ---- nodes -----------------------------------------------------------------------------------

    /** All nodes of the user, with their configuration, parameter values and connectivity. */
    suspend fun nodes(): List<RmNode> = io {
        val nodes = LinkedHashMap<String, RmNode>()
        var startId: String? = null
        do {
            val page = sendJson(
                "GET", "user/nodes",
                query = mapOf(
                    "node_details" to true,
                    "config" to true,
                    "status" to true,
                    "params" to true,
                    "show_tags" to true,
                    "start_id" to startId,
                ),
            )
            val details = page.optJSONArray("node_details") ?: JSONArray()
            for (i in 0 until details.length()) {
                // A node whose configuration the cloud has not stored yet has no "config".
                val entry = details.optJSONObject(i)?.takeIf { it.has("config") } ?: continue
                RmNode.parse(entry).let { nodes[it.id] = it }
            }
            startId = page.optStringOrNull("next_id")
        } while (startId != null)
        nodes.values.toList()
    }

    /** One node, or null while the cloud does not know it yet. */
    suspend fun node(nodeId: String): RmNode? = io {
        val page = sendJson(
            "GET", "user/nodes",
            query = mapOf(
                "node_details" to true, "config" to true, "status" to true, "params" to true,
                "node_id" to nodeId,
            ),
        )
        page.optJSONArray("node_details")?.optJSONObject(0)?.takeIf { it.has("config") }?.let(RmNode::parse)
    }

    /** Whether the node is connected to the cloud right now. */
    suspend fun isOnline(nodeId: String): Boolean = io {
        val status = sendJson("GET", "user/nodes/status", query = mapOf("node_id" to nodeId))
        status.optJSONObject("connectivity")?.optBoolean("connected", false) ?: false
    }

    /** Parameter values of a node, keyed by device (or service) name and then parameter name. */
    suspend fun params(nodeId: String): Map<String, Map<String, Any?>> = io {
        val answer = sendJson("GET", "user/nodes/params", query = mapOf("node_id" to nodeId))
        answer.keys().asSequence().associateWith { answer.optJSONObject(it)?.toValueMap() ?: emptyMap() }
    }

    /** Writes parameters of one device (or service) of a node. */
    suspend fun setParams(nodeId: String, device: String, values: Map<String, Any?>) {
        val payload = JSONObject()
        val deviceParams = JSONObject()
        values.forEach { (name, value) -> deviceParams.put(name, value ?: JSONObject.NULL) }
        payload.put(device, deviceParams)
        setParams(nodeId, payload)
    }

    /** Writes a payload of the form `{"Switch1": {"Power": true}}` to a node. */
    suspend fun setParams(nodeId: String, payload: JSONObject) {
        io {
            val body = JSONArray().put(JSONObject().put("node_id", nodeId).put("payload", payload))
            send("PUT", "user/nodes/params", body = body)
        }
    }

    // ---- user / node association -----------------------------------------------------------------

    /** Asks the cloud to expect a node announcing itself with [secretKey]. Returns the request id. */
    suspend fun requestNodeMapping(nodeId: String, secretKey: String): String = io {
        sendJson(
            "PUT", "user/nodes/mapping",
            body = JSONObject()
                .put("node_id", nodeId)
                .put("secret_key", secretKey)
                .put("operation", "add"),
        ).getString("request_id")
    }

    /** "confirmed", "timedout" or still pending (null) for a request made with [requestNodeMapping]. */
    suspend fun nodeMappingStatus(requestId: String): String? = io {
        sendJson("GET", "user/nodes/mapping", query = mapOf("request_id" to requestId))
            .optStringOrNull("request_status")
    }

    /** Removes the node from the account of the user. */
    suspend fun removeNode(nodeId: String) {
        io {
            sendJson(
                "PUT", "user/nodes/mapping",
                body = JSONObject().put("node_id", nodeId).put("operation", "remove"),
            )
        }
    }

    /** Starts a challenge-response association. Returns the request id and the challenge. */
    suspend fun startChallengeMapping(): Pair<String, String> = io {
        val answer = sendJson("POST", "user/nodes/mapping/initiate", body = JSONObject())
        Pair(answer.getString("request_id"), answer.getString("challenge"))
    }

    /** Hands the node's signed challenge to the cloud. True when the association is accepted. */
    suspend fun confirmChallengeMapping(requestId: String, nodeId: String, signedChallenge: String): Boolean = io {
        val answer = sendJson(
            "POST", "user/nodes/mapping/verify",
            body = JSONObject()
                .put("request_id", requestId)
                .put("challenge_response", signedChallenge)
                .put("node_id", nodeId),
        )
        answer.optString("status") == "success"
    }

    // ---- assisted claiming -----------------------------------------------------------------------

    /** Registers the device information a node reported; the answer goes back to the node. */
    suspend fun startClaim(deviceInfo: JSONObject): JSONObject = io {
        sendJson("POST", "claim/initiate", baseUrl = config.claimBaseUrl, body = deviceInfo)
    }

    /** Sends the certificate signing request of a node; returns the certificate data for the node. */
    suspend fun finishClaim(csr: JSONObject): String = io {
        when (val answer = send("POST", "claim/verify", baseUrl = config.claimBaseUrl, body = csr)) {
            is String -> answer
            else -> answer.toString()
        }
    }

    // ---- OTA -------------------------------------------------------------------------------------

    suspend fun checkOta(nodeId: String): OtaInfo = io {
        val answer = sendJson("GET", "user/nodes/ota_update", query = mapOf("node_id" to nodeId))
        OtaInfo(
            available = answer.optBoolean("ota_available", false),
            description = answer.optStringOrNull("description") ?: "",
            firmwareVersion = answer.optStringOrNull("fw_version"),
            jobId = answer.optStringOrNull("ota_job_id"),
        )
    }

    suspend fun startOta(nodeId: String, jobId: String) {
        io {
            sendJson("POST", "user/nodes/ota_update", body = JSONObject().put("ota_job_id", jobId).put("node_id", nodeId))
        }
    }

    /** Status text of an OTA job, e.g. "in_progress" or "success". */
    suspend fun otaStatus(nodeId: String, jobId: String): String? = io {
        sendJson("GET", "user/nodes/ota_status", query = mapOf("node_id" to nodeId, "ota_job_id" to jobId))
            .optStringOrNull("status")
    }

    // ---- plumbing --------------------------------------------------------------------------------

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun sendJson(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: JSONObject? = null,
        authenticated: Boolean = true,
        baseUrl: String = config.apiBaseUrl,
    ): JSONObject = send(method, path, query, body, authenticated, baseUrl) as? JSONObject
        ?: throw RainMakerException("云端返回了无法识别的数据")

    /** Performs one call. The answer is a JSONObject, JSONArray, String or null. */
    private fun send(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: Any? = null,
        authenticated: Boolean = true,
        baseUrl: String = config.apiBaseUrl,
    ): Any? {
        val url = (baseUrl.trimEnd('/') + "/" + path).toHttpUrl().newBuilder().apply {
            query.forEach { (key, value) -> if (value != null) addQueryParameter(key, value.toString()) }
        }.build()
        val payload = when {
            method == "GET" -> null
            body != null -> body.toString().toRequestBody(JSON)
            // POST and PUT need a body; an empty JSON object is what the cloud expects.
            else -> "{}".toRequestBody(JSON)
        }
        val request = Request.Builder().url(url).method(method, payload)
        if (authenticated) {
            request.header("Authorization", accessToken())
        }
        return execute(request.build())
    }

    private fun execute(request: Request): Any? {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw NetworkException(e)
        }
        return response.use {
            val text = it.body?.string().orEmpty().trim()
            if (!it.isSuccessful) {
                // As in the official SDK: an authorized call that is rejected ends the session.
                if (it.code == 401 && request.header("Authorization") != null) session.clear()
                val error = runCatching { JSONObject(text) }.getOrNull()
                val code = error?.optStringOrNull("error_code")
                val description = error?.optStringOrNull("description")
                val status = it.code
                throw ApiError(
                    status, code,
                    // A description the cloud gives that is not understood is kept, so that it can
                    // still be reported and added to the known wordings.
                    CloudErrors.text(code, description)
                        ?: description?.let { "操作没有成功，云端返回的说明：$it" }
                        ?: defaultError(status),
                )
            }
            if (text.isEmpty()) null else try {
                JSONTokener(text).nextValue()
            } catch (e: JSONException) {
                text
            }
        }
    }

    private fun defaultError(code: Int): String = when (code) {
        401 -> "登录已过期，请重新登录"
        403 -> "没有权限执行这个操作"
        404 -> "云端找不到这个资源（404）"
        in 500..599 -> "云端服务出错（$code）"
        else -> "请求失败（HTTP $code）"
    }

    /**
     * A usable access token, refreshing the session if it expired.
     * Blocking: only call from [io].
     */
    private fun accessToken(): String {
        val current = session.session.value ?: throw SessionExpiredException()
        if (!Jwt.isExpired(current.accessToken)) return current.accessToken

        synchronized(refreshLock) {
            val latest = session.session.value ?: throw SessionExpiredException()
            if (!Jwt.isExpired(latest.accessToken)) return latest.accessToken
            val answer = send(
                "POST", "login2", authenticated = false,
                body = JSONObject().put("refreshtoken", latest.refreshToken),
            ) as? JSONObject ?: throw SessionExpiredException()
            session.save(answer.getString("accesstoken"), answer.getString("idtoken"), latest.refreshToken)
            return session.session.value?.accessToken ?: throw SessionExpiredException()
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * Logs every call to logcat under "RainMakerApi": method, URL, status and duration, plus the
 * body of failed calls. Successful bodies are not logged because they carry tokens.
 */
private object CallLogger : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val started = System.nanoTime()
        val response = chain.proceed(request)
        val ms = (System.nanoTime() - started) / 1_000_000
        val detail = if (response.isSuccessful) "" else " " + response.peekBody(300).string().replace('\n', ' ')
        Log.d("RainMakerApi", "${request.method} ${request.url} -> ${response.code} (${ms} ms)$detail")
        return response
    }
}
