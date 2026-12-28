package com.quickdrop.protocol

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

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
    private const val ACCOUNT_SALT_DOMAIN = "quickdrop:account:v1:"
    private val random = SecureRandom()

    /**
     * Derives a 16-byte deterministic, privacy-preserving tag from a signed-in account email
     * for embedding inside `ConnectionRequestFrame.endpoint_info` salt bytes (offsets 1..16).
     * Returns null when no email is signed in.
     */
    fun encodeAccountSalt(email: String?): ByteArray? {
        val normalized = email?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((ACCOUNT_SALT_DOMAIN + normalized).toByteArray(StandardCharsets.UTF_8))
        return digest.copyOf(16)
    }

    /** Extracts the 16-byte salt/account tag from raw `endpoint_info` bytes (offsets 1..16). */
    fun extractEndpointInfoSalt(raw: ByteArray): ByteArray? {
        if (raw.size < 18) return null
        return raw.copyOfRange(1, 17)
    }

    /**
     * Returns true iff [localEmail] is non-blank and the raw `endpoint_info` salt matches the
     * SHA-256 tag for the exact same normalized email (constant-time comparison).
     */
    fun matchesAccountEmail(rawEndpointInfo: ByteArray, localEmail: String?): Boolean {
        val expected = encodeAccountSalt(localEmail) ?: return false
        val actual = extractEndpointInfoSalt(rawEndpointInfo) ?: return false
        return MessageDigest.isEqual(expected, actual)
    }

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
            val raw = decodeFlexibleBase64(cleaned) ?: return null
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

    data class BleFastAdvertisement(
        val endpointId: String,
        val endpointInfo: DecodedEndpointInfo,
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
            val raw = decodeFlexibleBase64(base64Url) ?: return null
            decodeRawEndpointInfo(raw)
        }.getOrNull()
    }

    /**
     * Encodes a Nearby Connections `0xFEF3` BLE Fast Advertisement packet matching
     * [decodeBleFastAdvertisement]:
     * - byte 0: version (2) | socketVersion (2) | fastAdvertisementFlag (0x02) -> `0x4A`
     * - bytes 1..4: 4-char ASCII endpointId
     * - byte 5: unsigned endpointInfo length
     * - bytes 6..(6 + endpointInfoLen): raw Quick Share EndpointInfo bytes
     */
    fun encodeBleFastAdvertisement(
        endpointId: String,
        displayName: String,
        deviceType: DeviceType = DeviceType.PHONE,
        visible: Boolean = true,
        randomBytes: ByteArray? = null,
    ): ByteArray {
        val cleanId = endpointId.padEnd(4, '0').take(4).toByteArray(StandardCharsets.US_ASCII)
        val rawInfo = encodeRawEndpointInfo(displayName, deviceType, visible, randomBytes)
        require(rawInfo.size <= 255) { "EndpointInfo exceeds BLE fast-adv length byte" }
        val buf = ByteArray(6 + rawInfo.size)
        buf[0] = 0x4A.toByte() // version=2, socketVersion=2, fastAdv=1, reserved=0
        System.arraycopy(cleanId, 0, buf, 1, 4)
        buf[5] = rawInfo.size.toByte()
        System.arraycopy(rawInfo, 0, buf, 6, rawInfo.size)
        return buf
    }

    /**
     * Parses a Nearby Connections `0xFEF3` BLE Fast Advertisement packet when present in
     * `ScanRecord.getServiceData(NEARBY_SERVICE_UUID)`.
     * Layout:
     * - byte 0: version (3 bits, 1..2) | socketVersion (3 bits) | fastAdvertisementFlag (0x02) | reserved
     * - bytes 1..4: 4-char ASCII endpointId
     * - byte 5: unsigned endpointInfo length (>= 18)
     * - bytes 6..(6 + endpointInfoLen): raw Quick Share EndpointInfo bytes
     */
    fun decodeBleFastAdvertisement(serviceData: ByteArray): BleFastAdvertisement? {
        return runCatching {
            if (serviceData.size < 24) return null
            val header = serviceData[0].toInt() and 0xFF
            val version = (header ushr 5) and 0x07
            val isFastAdv = (header and 0x02) != 0
            if (version !in 1..2 || !isFastAdv) return null
            val idBytes = serviceData.copyOfRange(1, 5)
            if (idBytes.any { b -> b !in 0x30..0x39 && b !in 0x41..0x5A && b !in 0x61..0x7A }) {
                return null
            }
            val endpointId = String(idBytes, StandardCharsets.US_ASCII)
            val infoLen = serviceData[5].toInt() and 0xFF
            if (infoLen < 18 || serviceData.size < 6 + infoLen) return null
            val rawInfo = serviceData.copyOfRange(6, 6 + infoLen)
            val decoded = decodeRawEndpointInfo(rawInfo) ?: return null
            if (!decoded.isVisible) return null
            BleFastAdvertisement(endpointId = endpointId, endpointInfo = decoded)
        }.getOrNull()
    }

    /**
     * Encodes the 24-byte Quick Share / Nearby Share `0xFE2C` Fast Initiation BLE Service Data
     * payload that wakes up stock Android Quick Share scanners (Pixel, Samsung, Vivo, Oppo, Xiaomi).
     * Layout: `FC 12 8E 01 42 00 00 00 00 00 00 00 00 00` + 10 random salt bytes.
     */
    fun encodeBleFastInitiationBeacon(randomBytes: ByteArray? = null): ByteArray {
        val salt = randomBytes ?: ByteArray(10).also { random.nextBytes(it) }
        require(salt.size == 10) { "Fast Initiation salt must be 10 bytes" }
        val buf = ByteArray(24)
        buf[0] = 0xFC.toByte()
        buf[1] = 0x12.toByte()
        buf[2] = 0x8E.toByte()
        buf[3] = 0x01.toByte()
        buf[4] = 0x42.toByte()
        // bytes 5..13 remain 0x00
        System.arraycopy(salt, 0, buf, 14, 10)
        return buf
    }

    /** Returns true when `0xFE2C` Service Data starts with the Quick Share model ID `FC 12 8E`. */
    fun isBleFastInitiationBeacon(serviceData: ByteArray): Boolean =
        serviceData.size >= 5 &&
            (serviceData[0].toInt() and 0xFF) == 0xFC &&
            (serviceData[1].toInt() and 0xFF) == 0x12 &&
            (serviceData[2].toInt() and 0xFF) == 0x8E

    private fun decodeFlexibleBase64(input: String): ByteArray? {
        val cleaned = input.trim()
            .trim('"')
            .trimEnd('\u0000')
            .replace('+', '-')
            .replace('/', '_')
            .trimEnd('=')
        if (cleaned.isEmpty()) return null
        return runCatching { Base64.getUrlDecoder().decode(cleaned) }.getOrNull()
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
