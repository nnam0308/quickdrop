package com.quickdrop.protocol

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Nearby Connections / Quick Share V1 wire frames matching official
 * `offline_wire_formats.proto` and `sharing/proto/wire_format.proto`.
 * Includes Quick Share / One UI / Windows compatibility fields:
 * `os_info.type = ANDROID`, `multiplex_socket_bitmask = 0`, and `safe_to_disconnect_version = 1`.
 */
object QuickShareFrames {
    // OfflineFrame.V1Frame.FrameType
    const val FRAME_CONNECTION_REQUEST = 1
    const val FRAME_CONNECTION_RESPONSE = 2
    const val FRAME_PAYLOAD_TRANSFER = 3
    const val FRAME_BANDWIDTH_UPGRADE = 4
    const val FRAME_KEEP_ALIVE = 5
    const val FRAME_DISCONNECTION = 6

    // ConnectionResponseFrame.status (deprecated int32)
    const val LEGACY_STATUS_OK = 0
    const val LEGACY_STATUS_CONNECTION_REJECTED = 8004

    // ConnectionResponseFrame.ResponseStatus (field 3)
    const val RESPONSE_UNKNOWN = 0
    const val RESPONSE_ACCEPT = 1
    const val RESPONSE_REJECT = 2

    // Quick Share safe-to-disconnect protocol version (1 per offline_wire_formats.proto / NearDrop / Bada)
    const val SAFE_TO_DISCONNECT_VERSION = 1
    const val MULTIPLEX_SOCKET_BITMASK_NONE = 0

    // PayloadTransferFrame.PacketType
    const val PACKET_TYPE_DATA = 1
    const val PACKET_TYPE_CONTROL = 2

    // PayloadTransferFrame.PayloadHeader.PayloadType
    const val PAYLOAD_TYPE_BYTES = 1
    const val PAYLOAD_TYPE_FILE = 2
    const val PAYLOAD_TYPE_STREAM = 3

    // PayloadTransferFrame.PayloadChunk.Flags
    const val CHUNK_FLAG_LAST = 1

    // Quick Share inner V1Frame.FrameType (sharing/proto/wire_format.proto)
    const val SHARE_FRAME_INTRODUCTION = 1
    const val SHARE_FRAME_RESPONSE = 2
    const val SHARE_FRAME_PAIRED_KEY_ENCRYPTION = 3
    const val SHARE_FRAME_PAIRED_KEY_RESULT = 4
    const val SHARE_FRAME_CANCEL = 6

    // Quick Share PairedKeyResultFrame.Status (sharing/proto/wire_format.proto)
    const val PAIRED_KEY_STATUS_UNKNOWN = 0
    const val PAIRED_KEY_STATUS_SUCCESS = 1
    const val PAIRED_KEY_STATUS_FAIL = 2
    const val PAIRED_KEY_STATUS_UNABLE = 3

    // Quick Share ConnectionResponseFrame.Status (sharing/proto/wire_format.proto)
    const val INTRO_STATUS_ACCEPT = 1
    const val INTRO_STATUS_REJECT = 2
    const val INTRO_STATUS_NOT_ENOUGH_SPACE = 3

    // Medium enum
    const val MEDIUM_WIFI_LAN = 5
    const val MEDIUM_WIFI_DIRECT = 8

    private val random = SecureRandom()

    /**
     * Exact `offline_wire_formats.proto` `ConnectionRequestFrame` layout:
     * 1: endpoint_id, 2: endpoint_name, 3: handshake_data, 4: nonce,
     * 5: repeated mediums, 6: endpoint_info (RAW bytes, not base64url),
     * 8: keep_alive_interval_millis, 9: keep_alive_timeout_millis.
     */
    fun encodeConnectionRequest(
        endpointId: String,
        endpointName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        nonce: Int = random.nextInt(Int.MAX_VALUE),
        endpointInfoSalt: ByteArray? = null,
    ): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1) // version = V1
        writeMessage(2) { // v1
            writeEnum(1, FRAME_CONNECTION_REQUEST)
            writeMessage(2) { // connection_request
                writeString(1, endpointId)
                writeString(2, endpointName)
                writeInt32(4, nonce, writeDefault = true)
                writeEnum(5, MEDIUM_WIFI_LAN)
                writeBytes(
                    6,
                    EndpointInfoCodec.encodeRawEndpointInfo(
                        displayName = endpointName,
                        deviceType = deviceType,
                        visible = true,
                        randomBytes = endpointInfoSalt,
                    )
                )
                writeInt32(8, 5000, writeDefault = true) // keep_alive_interval_millis
                writeInt32(9, 30000, writeDefault = true) // keep_alive_timeout_millis
            }
        }
    }

    data class DecodedConnectionResponse(
        val accepted: Boolean,
        val osType: OsType,
        val multiplexSocketBitmask: Int,
        val safeToDisconnectVersion: Int,
    )

    /**
     * Exact `offline_wire_formats.proto` `ConnectionResponseFrame` layout compatible with both:
     * - Samsung Quick Share (One UI 7/8+): `os_info.type = ANDROID`, `multiplex_socket_bitmask = 0`, `safe_to_disconnect_version = 1`
     * - Google Quick Share (Pixel, Vivo, Oppo, Xiaomi, etc.): `status = 0`, `response = ACCEPT`, `os_info.type = ANDROID`, `safe_to_disconnect_version = 1`
     */
    fun encodeConnectionResponse(
        accepted: Boolean = true,
        osType: OsType = OsType.ANDROID,
        multiplexSocketBitmask: Int = MULTIPLEX_SOCKET_BITMASK_NONE,
        safeToDisconnectVersion: Int = SAFE_TO_DISCONNECT_VERSION,
    ): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1) // version = V1
        writeMessage(2) { // v1
            writeEnum(1, FRAME_CONNECTION_RESPONSE)
            writeMessage(3) { // connection_response
                writeInt32(1, if (accepted) LEGACY_STATUS_OK else LEGACY_STATUS_CONNECTION_REJECTED, writeDefault = true)
                writeEnum(3, if (accepted) RESPONSE_ACCEPT else RESPONSE_REJECT)
                writeMessage(4) { // os_info (Samsung requirement)
                    writeEnum(1, osType.code)
                }
                writeInt32(5, multiplexSocketBitmask, writeDefault = true) // MUST be 0 for Samsung
                writeInt32(7, safeToDisconnectVersion, writeDefault = true) // Required for Samsung
            }
        }
    }

    fun decodeConnectionResponse(frameBytes: ByteArray): DecodedConnectionResponse? {
        return runCatching {
            val top = ProtobufReader(frameBytes).readFieldMap()
            val v1Bytes = top[2]?.firstOrNull()?.bytesValue ?: return null
            val v1 = ProtobufReader(v1Bytes).readFieldMap()
            if (v1[1]?.firstOrNull()?.asInt() != FRAME_CONNECTION_RESPONSE) return null
            val respBytes = v1[3]?.firstOrNull()?.bytesValue ?: return null
            val resp = ProtobufReader(respBytes).readFieldMap()

            // Prefer field 3 (`response` enum: ACCEPT = 1, REJECT = 2); fallback to field 1 (`status`: 0 = STATUS_OK).
            val responseEnum = resp[3]?.firstOrNull()?.asInt()
            val legacyStatus = resp[1]?.firstOrNull()?.asInt()
            val accepted = when {
                responseEnum != null && responseEnum != RESPONSE_UNKNOWN -> responseEnum == RESPONSE_ACCEPT
                legacyStatus != null -> legacyStatus == LEGACY_STATUS_OK
                else -> true
            }

            val osInfoBytes = resp[4]?.firstOrNull()?.bytesValue
            val osType = if (osInfoBytes != null) {
                val osMap = ProtobufReader(osInfoBytes).readFieldMap()
                OsType.fromCode(osMap[1]?.firstOrNull()?.asInt() ?: 0)
            } else {
                OsType.UNKNOWN_OS
            }
            val bitmask = resp[5]?.firstOrNull()?.asInt() ?: 0
            val safeDisconnect = resp[7]?.firstOrNull()?.asInt() ?: 0
            DecodedConnectionResponse(
                accepted = accepted,
                osType = osType,
                multiplexSocketBitmask = bitmask,
                safeToDisconnectVersion = safeDisconnect,
            )
        }.getOrNull()
    }

    /**
     * `sharing/proto/wire_format.proto`:
     * `V1Frame.paired_key_encryption = field 4`
     * `PairedKeyEncryptionFrame`: `1 = signed_data (72B)`, `2 = secret_id_hash (6B)`.
     */
    fun encodePairedKeyEncryption(
        secretIdHash: ByteArray = ByteArray(6).also { random.nextBytes(it) },
        signedData: ByteArray = ByteArray(72).also { random.nextBytes(it) },
    ): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1) // version = V1
        writeMessage(2) {
            writeEnum(1, SHARE_FRAME_PAIRED_KEY_ENCRYPTION)
            writeMessage(4) {
                writeBytes(1, signedData, writeDefault = true)
                writeBytes(2, secretIdHash, writeDefault = true)
            }
        }
    }

    fun decodePairedKeyEncryptionSizes(bytes: ByteArray): Pair<Int, Int>? = runCatching {
        val top = ProtobufReader(bytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        if (v1[1]?.firstOrNull()?.asInt() != SHARE_FRAME_PAIRED_KEY_ENCRYPTION) return null
        val pke = ProtobufReader(v1[4]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        val f1Len = pke[1]?.firstOrNull()?.bytesValue?.size ?: -1
        val f2Len = pke[2]?.firstOrNull()?.bytesValue?.size ?: -1
        f1Len to f2Len
    }.getOrNull()

    fun decodePairedKeyEncryptionSummary(bytes: ByteArray): String? = runCatching {
        val top = ProtobufReader(bytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        if (v1[1]?.firstOrNull()?.asInt() != SHARE_FRAME_PAIRED_KEY_ENCRYPTION) return null
        val pke = ProtobufReader(v1[4]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        pke.keys.sorted().joinToString(",") { k ->
            val f = pke[k]?.firstOrNull()
            "$k:${f?.bytesValue?.size ?: -1}"
        }
    }.getOrNull()

    /** `sharing/proto/wire_format.proto`: V1Frame.paired_key_result = field 5. Status 3 = UNABLE (2 is FAIL!). */
    fun encodePairedKeyResult(status: Int = PAIRED_KEY_STATUS_UNABLE): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1)
        writeMessage(2) {
            writeEnum(1, SHARE_FRAME_PAIRED_KEY_RESULT)
            writeMessage(5) {
                writeEnum(1, status)
            }
        }
    }

    fun decodePairedKeyResultStatus(bytes: ByteArray): Int? = runCatching {
        val top = ProtobufReader(bytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        if (v1[1]?.firstOrNull()?.asInt() != SHARE_FRAME_PAIRED_KEY_RESULT) return null
        val pkr = ProtobufReader(v1[5]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        pkr[1]?.firstOrNull()?.asInt()
    }.getOrNull()

    fun encodeIntroductionFrame(
        files: List<ShareFileMeta> = emptyList(),
        texts: List<ShareTextMeta> = emptyList(),
    ): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1) // version = V1
        writeMessage(2) {
            writeEnum(1, SHARE_FRAME_INTRODUCTION)
            writeMessage(2) { // introduction
                files.forEach { file ->
                    writeMessage(1) { // file_metadata
                        writeString(1, file.name)
                        writeInt32(2, inferFileType(file.mimeType), writeDefault = true) // type
                        writeInt64(3, file.payloadId, writeDefault = true)
                        writeInt64(4, file.sizeBytes, writeDefault = true)
                        writeString(5, file.mimeType)
                        writeInt64(6, file.payloadId, writeDefault = true) // id (required non-zero on Quick Share)
                        if (file.parentFolder.isNotEmpty()) {
                            writeString(8, file.parentFolder)
                        }
                    }
                }
                texts.forEach { text ->
                    writeMessage(2) { // text_metadata
                        writeString(1, text.title)
                        writeEnum(2, if (text.isUrl) 2 else 1) // 1=TEXT, 2=URL
                        writeInt64(3, text.payloadId, writeDefault = true)
                        writeInt64(4, text.textContent.toByteArray(StandardCharsets.UTF_8).size.toLong(), writeDefault = true)
                    }
                }
            }
        }
    }

    data class DecodedIntroduction(
        val files: List<ShareFileMeta>,
        val texts: List<ShareTextMeta>,
    )

    fun decodeIntroductionFrame(bytes: ByteArray): DecodedIntroduction? {
        return runCatching {
            val top = ProtobufReader(bytes).readFieldMap()
            val v1Bytes = top[2]?.firstOrNull()?.bytesValue ?: return null
            val v1 = ProtobufReader(v1Bytes).readFieldMap()
            if (v1[1]?.firstOrNull()?.asInt() != SHARE_FRAME_INTRODUCTION) return null
            val introBytes = v1[2]?.firstOrNull()?.bytesValue ?: return null
            val intro = ProtobufReader(introBytes).readFieldMap()
            val files = intro[1].orEmpty().map { f ->
                val m = f.asMessage().readFieldMap()
                val f3 = m[3]?.firstOrNull()?.asLong()?.takeIf { it != 0L }
                val f6 = m[6]?.firstOrNull()?.asLong()?.takeIf { it != 0L }
                ShareFileMeta(
                    payloadId = f3 ?: f6 ?: 0L,
                    name = m[1]?.firstOrNull()?.asString().orEmpty(),
                    sizeBytes = m[4]?.firstOrNull()?.asLong() ?: 0L,
                    mimeType = m[5]?.firstOrNull()?.asString().orEmpty().ifBlank { "application/octet-stream" },
                    parentFolder = m[8]?.firstOrNull()?.asString().orEmpty(),
                )
            }
            val texts = intro[2].orEmpty().map { t ->
                val m = t.asMessage().readFieldMap()
                ShareTextMeta(
                    payloadId = m[3]?.firstOrNull()?.asLong() ?: 0L,
                    title = m[1]?.firstOrNull()?.asString().orEmpty(),
                    textContent = "",
                    isUrl = (m[2]?.firstOrNull()?.asInt() ?: 1) == 2,
                )
            }
            DecodedIntroduction(files, texts)
        }.getOrNull()
    }

    fun encodeConnectionResponseShare(accepted: Boolean): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1)
        writeMessage(2) {
            writeEnum(1, SHARE_FRAME_RESPONSE)
            writeMessage(3) {
                writeEnum(1, if (accepted) INTRO_STATUS_ACCEPT else INTRO_STATUS_REJECT)
            }
        }
    }

    fun decodeConnectionResponseShare(bytes: ByteArray): Int? = runCatching {
        val top = ProtobufReader(bytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        if (v1[1]?.firstOrNull()?.asInt() != SHARE_FRAME_RESPONSE) return null
        val resp = ProtobufReader(v1[3]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        resp[1]?.firstOrNull()?.asInt()
    }.getOrNull()

    fun decodeShareFrameType(bytes: ByteArray): Int? = runCatching {
        val top = ProtobufReader(bytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        v1[1]?.firstOrNull()?.asInt()
    }.getOrNull()

    /**
     * Exact `offline_wire_formats.proto` `PayloadTransferFrame` layout:
     * PayloadChunk: 1 = flags, 2 = offset, 3 = body.
     */
    fun encodePayloadTransferFrame(
        payloadId: Long,
        payloadType: Int,
        totalSize: Long,
        offset: Long,
        chunkBody: ByteArray,
        isLastChunk: Boolean,
        fileName: String = "",
        parentFolder: String = "",
    ): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1) // V1
        writeMessage(2) {
            writeEnum(1, FRAME_PAYLOAD_TRANSFER)
            writeMessage(4) { // payload_transfer
                writeEnum(1, PACKET_TYPE_DATA)
                writeMessage(2) { // payload_header
                    writeInt64(1, payloadId, writeDefault = true)
                    writeEnum(2, payloadType)
                    writeInt64(3, totalSize, writeDefault = true)
                    writeBool(4, false, writeDefault = true)
                    if (fileName.isNotEmpty()) writeString(5, fileName)
                    if (parentFolder.isNotEmpty()) writeString(6, parentFolder)
                }
                writeMessage(3) { // payload_chunk
                    writeInt32(1, if (isLastChunk) CHUNK_FLAG_LAST else 0, writeDefault = true)
                    writeInt64(2, offset, writeDefault = true)
                    writeBytes(3, chunkBody, writeDefault = true)
                }
            }
        }
    }

    /** Wraps a Quick Share negotiation frame in 2 `BYTES` PayloadTransferFrames (data + empty LAST_CHUNK). */
    fun encodeBytesPayloadFrames(payloadId: Long, data: ByteArray): List<ByteArray> = listOf(
        encodePayloadTransferFrame(
            payloadId = payloadId,
            payloadType = PAYLOAD_TYPE_BYTES,
            totalSize = data.size.toLong(),
            offset = 0L,
            chunkBody = data,
            isLastChunk = false,
        ),
        encodePayloadTransferFrame(
            payloadId = payloadId,
            payloadType = PAYLOAD_TYPE_BYTES,
            totalSize = data.size.toLong(),
            offset = data.size.toLong(),
            chunkBody = ByteArray(0),
            isLastChunk = true,
        ),
    )

    data class DecodedPayloadChunk(
        val payloadId: Long,
        val payloadType: Int,
        val totalSize: Long,
        val offset: Long,
        val body: ByteArray,
        val isLastChunk: Boolean,
        val fileName: String,
        val parentFolder: String,
    )

    fun decodePayloadTransferFrame(frameBytes: ByteArray): DecodedPayloadChunk? {
        return runCatching {
            val top = ProtobufReader(frameBytes).readFieldMap()
            val v1Bytes = top[2]?.firstOrNull()?.bytesValue ?: return null
            val v1 = ProtobufReader(v1Bytes).readFieldMap()
            if (v1[1]?.firstOrNull()?.asInt() != FRAME_PAYLOAD_TRANSFER) return null
            val transferBytes = v1[4]?.firstOrNull()?.bytesValue ?: return null
            val transfer = ProtobufReader(transferBytes).readFieldMap()
            if ((transfer[1]?.firstOrNull()?.asInt() ?: PACKET_TYPE_DATA) != PACKET_TYPE_DATA) return null
            val headerMap = transfer[2]?.firstOrNull()?.asMessage()?.readFieldMap() ?: return null
            val chunkMap = transfer[3]?.firstOrNull()?.asMessage()?.readFieldMap() ?: return null
            DecodedPayloadChunk(
                payloadId = headerMap[1]?.firstOrNull()?.asLong() ?: 0L,
                payloadType = headerMap[2]?.firstOrNull()?.asInt() ?: PAYLOAD_TYPE_BYTES,
                totalSize = headerMap[3]?.firstOrNull()?.asLong() ?: 0L,
                offset = chunkMap[2]?.firstOrNull()?.asLong() ?: 0L,
                body = chunkMap[3]?.firstOrNull()?.bytesValue ?: ByteArray(0),
                isLastChunk = ((chunkMap[1]?.firstOrNull()?.asInt() ?: 0) and CHUNK_FLAG_LAST) != 0,
                fileName = headerMap[5]?.firstOrNull()?.asString().orEmpty(),
                parentFolder = headerMap[6]?.firstOrNull()?.asString().orEmpty(),
            )
        }.getOrNull()
    }

    fun encodeKeepAlive(isAck: Boolean): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1)
        writeMessage(2) {
            writeEnum(1, FRAME_KEEP_ALIVE)
            writeMessage(6) { writeBool(1, isAck, writeDefault = true) }
        }
    }

    fun isKeepAliveRequest(frameBytes: ByteArray): Boolean = runCatching {
        val top = ProtobufReader(frameBytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return false).readFieldMap()
        if (v1[1]?.firstOrNull()?.asInt() != FRAME_KEEP_ALIVE) return false
        val ka = v1[6]?.firstOrNull()?.bytesValue ?: return true
        val ack = ProtobufReader(ka).readFieldMap()[1]?.firstOrNull()?.asBoolean() ?: false
        !ack
    }.getOrDefault(false)

    data class DecodedDisconnection(
        val requestSafeToDisconnect: Boolean,
        val ackSafeToDisconnect: Boolean,
    )

    fun encodeDisconnection(
        requestSafeToDisconnect: Boolean = true,
        ackSafeToDisconnect: Boolean = false,
    ): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1)
        writeMessage(2) {
            writeEnum(1, FRAME_DISCONNECTION)
            writeMessage(7) {
                writeBool(1, requestSafeToDisconnect, writeDefault = true)
                writeBool(2, ackSafeToDisconnect, writeDefault = true)
            }
        }
    }

    fun decodeDisconnection(frameBytes: ByteArray): DecodedDisconnection? = runCatching {
        val top = ProtobufReader(frameBytes).readFieldMap()
        val v1 = ProtobufReader(top[2]?.firstOrNull()?.bytesValue ?: return null).readFieldMap()
        if (v1[1]?.firstOrNull()?.asInt() != FRAME_DISCONNECTION) return null
        val disc = v1[7]?.firstOrNull()?.bytesValue?.let { ProtobufReader(it).readFieldMap() }.orEmpty()
        DecodedDisconnection(
            requestSafeToDisconnect = disc[1]?.firstOrNull()?.asBoolean() ?: false,
            ackSafeToDisconnect = disc[2]?.firstOrNull()?.asBoolean() ?: false,
        )
    }.getOrNull()

    fun decodeFrameType(frameBytes: ByteArray): Int? {
        return runCatching {
            val top = ProtobufReader(frameBytes).readFieldMap()
            val v1Bytes = top[2]?.firstOrNull()?.bytesValue ?: return null
            val v1 = ProtobufReader(v1Bytes).readFieldMap()
            v1[1]?.firstOrNull()?.asInt()
        }.getOrNull()
    }

    private fun inferFileType(mimeType: String): Int = when {
        mimeType.startsWith("image/") -> 1
        mimeType.startsWith("video/") -> 2
        mimeType.startsWith("audio/") -> 4
        else -> 0 // UNKNOWN
    }

    /** Encodes a Quick Share-compatible QR URI for direct Wi-Fi LAN discovery/pairing. */
    fun encodeQrPayload(payload: QrSharePayload): String {
        val raw = ProtobufWriter.write {
            writeString(1, payload.endpointId)
            writeString(2, payload.deviceName)
            writeString(3, payload.host)
            writeInt32(4, payload.port)
            writeString(5, payload.sessionToken)
        }
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        return "https://quickshare.google/qrcode#key=$b64"
    }

    fun decodeQrPayload(uri: String): QrSharePayload? {
        return runCatching {
            val marker = "#key="
            val idx = uri.indexOf(marker)
            if (idx < 0) return null
            val b64 = uri.substring(idx + marker.length).trim()
            val raw = Base64.getUrlDecoder().decode(b64)
            val m = ProtobufReader(raw).readFieldMap()
            val id = m[1]?.firstOrNull()?.asString() ?: return null
            val name = m[2]?.firstOrNull()?.asString().orEmpty().ifBlank { "Nearby device" }
            val host = m[3]?.firstOrNull()?.asString() ?: return null
            val port = m[4]?.firstOrNull()?.asInt() ?: return null
            val token = m[5]?.firstOrNull()?.asString().orEmpty()
            QrSharePayload(id, name, host, port, token)
        }.getOrNull()
    }
}
