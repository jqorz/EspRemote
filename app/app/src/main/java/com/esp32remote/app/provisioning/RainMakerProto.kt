package com.esp32remote.app.provisioning

/**
 * Messages of the RainMaker specific protocomm endpoints.
 *
 * The field numbers follow `esp_rmaker_user_mapping.proto`, `esp_rmaker_claim.proto` and
 * `esp_rmaker_chal_resp.proto` of esp-rainmaker, which is also what the official phone SDK sends.
 */
internal object RainMakerProto {

    /** Answer of the node on the "cloud_user_assoc" endpoint. */
    class UserMappingAnswer(val status: Int, val nodeId: String)

    /** Answer of the node on the "rmaker_claim" endpoint: a status and one chunk of data. */
    class ClaimAnswer(val status: Int, val payload: ByteArray, val offset: Int, val totalLength: Int)

    /** Answer of the node on the "ch_resp" endpoint. */
    class ChallengeAnswer(val status: Int, val nodeId: String, val signedChallenge: String?)

    /** Status value all three protocols use for success. */
    const val STATUS_SUCCESS = 0

    private val EMPTY = ByteArray(0)

    // ---- cloud_user_assoc: RMakerConfigPayload -----------------------------------------------------

    private const val CMD_SET_USER_MAPPING = 0

    /** Asks the node to announce itself to the cloud with [userId] and [secretKey]. */
    fun encodeSetUserMapping(userId: String, secretKey: String): ByteArray = PbWriter().apply {
        varint(1, CMD_SET_USER_MAPPING.toLong())
        message(10) {
            string(1, userId)
            string(2, secretKey)
        }
    }.toByteArray()

    /** Parses the node's answer. Null when the answer is not a set-user-mapping response. */
    fun decodeSetUserMapping(data: ByteArray): UserMappingAnswer? {
        var answer: UserMappingAnswer? = null
        val reader = PbReader(data)
        while (reader.next()) {
            when (reader.field) {
                11 -> {
                    var status = STATUS_SUCCESS
                    var nodeId: String? = null
                    reader.nested { resp ->
                        when (resp.field) {
                            1 -> status = resp.varint().toInt()
                            2 -> nodeId = resp.string()
                            else -> resp.skip()
                        }
                    }
                    answer = UserMappingAnswer(status, nodeId.orEmpty())
                }
                else -> reader.skip()
            }
        }
        return answer
    }

    // ---- rmaker_claim: RMakerClaimPayload ----------------------------------------------------------

    private const val CMD_CLAIM_START = 0
    private const val CMD_CLAIM_INIT = 2
    private const val CMD_CLAIM_VERIFY = 4
    private const val CMD_CLAIM_ABORT = 6

    /** `RMakerClaimPayload` carrying a `PayloadBuf` (offset, payload, total length). */
    private fun claimCommand(type: Int, offset: Int, payload: ByteArray, totalLength: Int): ByteArray =
        PbWriter().apply {
            varint(1, type.toLong())
            message(10) {
                varint(1, offset.toLong())
                bytes(2, payload)
                varint(3, totalLength.toLong())
            }
        }.toByteArray()

    /** First message of a claim: the node answers with its device information. */
    fun encodeClaimStart(): ByteArray = claimCommand(CMD_CLAIM_START, 0, EMPTY, 0)

    /** Hands the answer of the claiming service to the node; the node answers with a CSR chunk. */
    fun encodeClaimInit(cloudAnswer: String): ByteArray {
        val data = cloudAnswer.toByteArray(Charsets.UTF_8)
        return claimCommand(CMD_CLAIM_INIT, 0, data, data.size)
    }

    /** Asks for the next CSR chunk. */
    fun encodeClaimContinue(): ByteArray = claimCommand(CMD_CLAIM_INIT, 0, EMPTY, 0)

    /** Sends one chunk of the certificate data to the node. */
    fun encodeClaimVerify(certificate: ByteArray, offset: Int, chunkSize: Int): ByteArray {
        val end = minOf(offset + chunkSize, certificate.size)
        return claimCommand(CMD_CLAIM_VERIFY, offset, certificate.copyOfRange(offset, end), certificate.size)
    }

    /** Cancels a claim after an error. */
    fun encodeClaimAbort(): ByteArray = claimCommand(CMD_CLAIM_ABORT, 0, EMPTY, 0)

    /** Parses the node's answer. Null when it carries no response payload. */
    fun decodeClaimAnswer(data: ByteArray): ClaimAnswer? {
        var answer: ClaimAnswer? = null
        val reader = PbReader(data)
        while (reader.next()) {
            when (reader.field) {
                11 -> {
                    var status = STATUS_SUCCESS
                    var payload = EMPTY
                    var offset = 0
                    var total = 0
                    reader.nested { resp ->
                        when (resp.field) {
                            1 -> status = resp.varint().toInt()
                            2 -> resp.nested { buf ->
                                when (buf.field) {
                                    1 -> offset = buf.varint().toInt()
                                    2 -> payload = buf.bytes()
                                    3 -> total = buf.varint().toInt()
                                    else -> buf.skip()
                                }
                            }
                            else -> resp.skip()
                        }
                    }
                    answer = ClaimAnswer(status, payload, offset, total)
                }
                else -> reader.skip()
            }
        }
        return answer
    }

    // ---- ch_resp: RMakerChRespPayload --------------------------------------------------------------

    private const val CMD_CHALLENGE_RESPONSE = 0

    /** Relays the challenge of the cloud to the node. */
    fun encodeChallengeRequest(challenge: String): ByteArray = PbWriter().apply {
        varint(1, CMD_CHALLENGE_RESPONSE.toLong())
        varint(2, STATUS_SUCCESS.toLong())
        message(10) { bytes(1, challenge.toByteArray(Charsets.UTF_8)) }
    }.toByteArray()

    /** Parses the node's answer: its node id and the signed challenge as a hex string. */
    fun decodeChallengeAnswer(data: ByteArray): ChallengeAnswer? {
        var status = STATUS_SUCCESS
        var answer: ChallengeAnswer? = null
        val reader = PbReader(data)
        while (reader.next()) {
            when (reader.field) {
                2 -> status = reader.varint().toInt()
                11 -> {
                    var nodeId = ""
                    var signed: String? = null
                    reader.nested { resp ->
                        when (resp.field) {
                            1 -> signed = resp.bytes().joinToString("") { "%02x".format(it) }
                            2 -> nodeId = resp.string()
                            else -> resp.skip()
                        }
                    }
                    answer = ChallengeAnswer(status, nodeId, signed)
                }
                else -> reader.skip()
            }
        }
        return answer
    }
}
