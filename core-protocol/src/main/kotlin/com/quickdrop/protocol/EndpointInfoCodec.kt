package com.quickdrop.protocol

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Encodes and decodes Quick Share / Nearby Share mDNS TXT endpoint records for
 * service type `_FC9F5ED42C8A._tcp.`.
 */
object EndpointInfoCodec {
    const val MDNS_SERVICE_TYPE = "_FC9F5ED42C8A._tcp."
    const val MDNS_SERVICE_TYPE_NO_TRAILING_DOT = "_FC9F5ED42C8A._tcp"
    const val TXT_RECORD_NAME = "n"

    private const val ENDPOINT_ID_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val SERVICE_ID_PCP = 0x23 // P2P_CLUSTER
    private val random = SecureRandom()

    /** Generates a 4-character alphanumeric endpoint ID matching Nearby Connections format. */
    fun generateEndpointId(): String = buildString(4) {
        repeat(4) {
            append(ENDPOINT_ID_CHARS[random.nextInt(ENDPOINT_ID_CHARS.length)])
        }
    }

    /**
     * Builds the mDNS service name: Base64url(versionByte + endpointId(4) + serviceIdHash(3) + 2 reserved).
     * Mirrors NearDrop/Quick Share advertisement naming rules.
     */
    fun encodeServiceName(endpointId: String): String {
        require(endpointId.length == 4) { "Endpoint ID must be 4 characters" }
        val raw = ByteArray(10)
        raw[0] = SERVICE_ID_PCP.toByte()
        val idBytes = endpointId.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(idBytes, 0, raw, 1, 4)
        // Quick Share / Nearby Share service ID hash for "NearbySharing" (0xFC, 0x9F, 0x5E)
        raw[5] = 0xFC.toByte()
        raw[6] = 0x9F.toByte()
        raw[7] = 0x5E.toByte()
        raw[8] = 0x00
        raw[9] = 0x00
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    fun decodeEndpointIdFromServiceName(serviceName: String): String? {
        return runCatching {
            val cleaned = serviceName.trim().substringBefore('.')
            val raw = Base64.getUrlDecoder().decode(cleaned)
            if (raw.size < 5) return null
            String(raw, 1, 4, StandardCharsets.US_ASCII)
        }.getOrNull()
    }

    /**
     * Builds the raw `endpoint_info` byte array used directly in `ConnectionRequestFrame.endpoint_info`
     * and Base64url-encoded for the mDNS `n` TXT record:
     * byte 0: version (3 bits) + visibility (1 bit) + deviceType (3 bits) + reserved (1 bit)
     * bytes 1..16: 16 random salt/auth bytes (ignored when invisible)
     * byte 17: UTF-8 display name length (0..255)
     * bytes 18..: UTF-8 display name
     */
    fun encodeRawEndpointInfo(
        displayName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        visible: Boolean = true,
        randomBytes: ByteArray? = null,
    ): ByteArray {
        val truncatedName = truncateUtf8(displayName, 128)
        val salt = randomBytes ?: ByteArray(16).also { random.nextBytes(it) }
        require(salt.size == 16) { "Salt must be 16 bytes" }
        val header = (((deviceType.code and 0x07) shl 1) or (if (visible) 0 else 0x10)).toByte()
        val buf = ByteArray(18 + truncatedName.size)
        buf[0] = header
        System.arraycopy(salt, 0, buf, 1, 16)
        buf[17] = truncatedName.size.toByte()
        System.arraycopy(truncatedName, 0, buf, 18, truncatedName.size)
        return buf
    }

    /** Encodes the `n` TXT record payload as Base64url without padding. */
    fun encodeEndpointInfo(
        displayName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        visible: Boolean = true,
        randomBytes: ByteArray? = null,
    ): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(encodeRawEndpointInfo(displayName, deviceType, visible, randomBytes))

    data class DecodedEndpointInfo(
        val displayName: String,
        val deviceType: DeviceType,
        val isVisible: Boolean,
    )

    fun decodeRawEndpointInfo(raw: ByteArray): DecodedEndpointInfo? {
        return runCatching {
            if (raw.size < 18) return null
            val header = raw[0].toInt() and 0xFF
            val isHidden = (header and 0x10) != 0
            val deviceType = DeviceType.fromCode((header ushr 1) and 0x07)
            val nameLen = raw[17].toInt() and 0xFF
            if (raw.size < 18 + nameLen) return null
            val name = String(raw, 18, nameLen, StandardCharsets.UTF_8).ifBlank { "Nearby device" }
            DecodedEndpointInfo(name, deviceType, !isHidden)
        }.getOrNull()
    }

    fun decodeEndpointInfo(base64Url: String): DecodedEndpointInfo? {
        return runCatching {
            val normalized = base64Url.trim()
            val raw = Base64.getUrlDecoder().decode(normalized)
            decodeRawEndpointInfo(raw)
        }.getOrNull()
    }

    private fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return bytes
        var end = maxBytes
        // Avoid splitting a multi-byte UTF-8 character
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOf(end)
    }
}
