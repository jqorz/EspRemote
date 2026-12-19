package com.esp32remote.app.provisioning

import com.esp32remote.app.data.NetworkException
import com.esp32remote.app.data.RainMakerApi
import com.esp32remote.app.data.RainMakerException
import kotlinx.coroutines.delay
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** Endpoints of the node that carry RainMaker specific messages. */
private const val ENDPOINT_USER_MAPPING = "cloud_user_assoc"
private const val ENDPOINT_CLAIM = "rmaker_claim"
private const val ENDPOINT_CHALLENGE = "ch_resp"

/** How often the cloud is asked whether it has matched the node with the user. */
private const val CONFIRMATION_POLL_MS = 5_000L

/** How long to wait for that match; the cloud itself gives up after a few minutes. */
private const val CONFIRMATION_TIMEOUT_MS = 3 * 60_000L

/** The phone may still be without internet right after provisioning; retry like the official SDK. */
private const val REGISTRATION_ATTEMPTS = 5

/** Chunk size for the certificate when the node did not reveal one. */
private const val DEFAULT_CLAIM_CHUNK = 200

/**
 * The steps that bind a node to the account of the user. This mirrors the provisioning
 * flow of the official RainMaker phone SDK:
 *
 * - a node that advertises "ch_resp" signs a challenge of the cloud;
 * - any other node stores a user id plus a secret key ("cloud_user_assoc") and announces
 *   itself with them once it is online; the cloud then confirms a pending mapping request;
 * - a node built for assisted claiming additionally needs [claim] before anything else.
 */
class NodeOnboarding(private val ble: Provisioner, private val api: RainMakerApi) {

    /** Identifies the node after the association and, for the classic flow, the secret it announces. */
    class Association(val nodeId: String, val secretKey: String?)

    /** A random secret for the classic flow. */
    fun newSecretKey(): String = UUID.randomUUID().toString()

    /** Classic flow: stores the user id and a secret key on the node. */
    suspend fun associateWithSecret(userId: String, secretKey: String): Association {
        val request = RainMakerProto.encodeSetUserMapping(userId, secretKey)
        val answer = RainMakerProto.decodeSetUserMapping(ble.send(ENDPOINT_USER_MAPPING, request))
            ?: throw ProvisionException("设备没有回应关联请求")
        if (answer.status != RainMakerProto.STATUS_SUCCESS || answer.nodeId.isEmpty()) {
            throw ProvisionException("设备拒绝了关联请求（状态 ${answer.status}）")
        }
        return Association(answer.nodeId, secretKey)
    }

    /** Challenge flow: the node signs a challenge of the cloud, the cloud verifies the signature. */
    suspend fun associateWithChallenge(): Association {
        val (requestId, challenge) = api.startChallengeMapping()
        val answer = RainMakerProto.decodeChallengeAnswer(
            ble.send(ENDPOINT_CHALLENGE, RainMakerProto.encodeChallengeRequest(challenge)),
        ) ?: throw ProvisionException("设备没有回应关联请求")
        if (answer.status != RainMakerProto.STATUS_SUCCESS) {
            throw ProvisionException("设备拒绝了关联请求（状态 ${answer.status}）")
        }
        val signed = answer.signedChallenge ?: throw ProvisionException("设备没有返回签名")
        if (!api.confirmChallengeMapping(requestId, answer.nodeId, signed)) {
            throw RainMakerException("云端没有接受这台设备的签名")
        }
        return Association(answer.nodeId, secretKey = null)
    }

    /**
     * Waits until the cloud has matched the node with the account of the user, which only
     * happens once the node is online. False when that did not happen in time.
     */
    suspend fun awaitCloudConfirmation(association: Association): Boolean {
        val secretKey = association.secretKey ?: return true

        var requestId: String? = null
        for (attempt in 1..REGISTRATION_ATTEMPTS) {
            try {
                requestId = api.requestNodeMapping(association.nodeId, secretKey)
                break
            } catch (e: NetworkException) {
                if (attempt < REGISTRATION_ATTEMPTS) delay(CONFIRMATION_POLL_MS)
            }
        }
        val id = requestId ?: throw RainMakerException("云端暂时无法登记设备关联，请检查手机网络后重试")

        val deadline = System.currentTimeMillis() + CONFIRMATION_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            when (api.nodeMappingStatus(id)) {
                "confirmed" -> return true
                "timedout" -> return false
            }
            delay(CONFIRMATION_POLL_MS)
        }
        return false
    }

    /**
     * Assisted claiming: relays the exchange between the node and the claiming service until
     * the node holds its MQTT certificate. [progress] receives a short text per step.
     */
    suspend fun claim(progress: (String) -> Unit) {
        try {
            progress("读取设备信息")
            val start = claimAnswer(ENDPOINT_CLAIM, RainMakerProto.encodeClaimStart())
            val deviceInfo = try {
                JSONObject(String(start.payload, Charsets.UTF_8))
            } catch (e: JSONException) {
                // The payload is plain text on some firmware versions; the cloud accepts it as "data".
                JSONObject().put("data", String(start.payload, Charsets.UTF_8))
            }

            progress("向云端登记设备")
            val cloudAnswer = api.startClaim(deviceInfo).toString()

            progress("获取证书签名请求")
            var answer = claimAnswer(ENDPOINT_CLAIM, RainMakerProto.encodeClaimInit(cloudAnswer))
            val csr = StringBuilder()
            var chunkSize = 0
            while (true) {
                val chunk = String(answer.payload, Charsets.UTF_8)
                if (answer.offset == 0) {
                    csr.setLength(0)
                    csr.append(chunk)
                    chunkSize = answer.payload.size
                } else {
                    csr.append(chunk)
                }
                if (csr.length >= answer.totalLength) break
                answer = claimAnswer(ENDPOINT_CLAIM, RainMakerProto.encodeClaimContinue())
            }

            progress("等待云端签发证书")
            val csrBody = try {
                JSONObject(csr.toString())
            } catch (e: JSONException) {
                JSONObject().put("csr", csr.toString())
            }
            val certificate = api.finishClaim(csrBody).toByteArray(Charsets.UTF_8)

            progress("写入设备证书")
            val step = if (chunkSize > 0) chunkSize else DEFAULT_CLAIM_CHUNK
            var offset = 0
            while (offset < certificate.size) {
                claimAnswer(ENDPOINT_CLAIM, RainMakerProto.encodeClaimVerify(certificate, offset, step))
                offset += step
            }
            progress("设备证书已写入")
        } catch (e: Exception) {
            // Let the node leave its claiming state; the error itself is passed on.
            runCatching { ble.send(ENDPOINT_CLAIM, RainMakerProto.encodeClaimAbort()) }
            throw e
        }
    }

    private suspend fun claimAnswer(endpoint: String, request: ByteArray): RainMakerProto.ClaimAnswer {
        val answer = RainMakerProto.decodeClaimAnswer(ble.send(endpoint, request))
            ?: throw ProvisionException("设备没有回应 claiming 请求")
        if (answer.status != RainMakerProto.STATUS_SUCCESS) {
            throw ProvisionException("设备拒绝了 claiming 请求（状态 ${answer.status}）")
        }
        return answer
    }
}
