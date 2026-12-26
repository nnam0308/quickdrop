package com.quickdrop.protocol

enum class DeviceType(val code: Int) {
    UNKNOWN(0),
    PHONE(1),
    TABLET(2),
    LAPTOP(3);

    companion object {
        fun fromCode(code: Int): DeviceType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

enum class OsType(val code: Int) {
    UNKNOWN_OS(0),
    LINUX(1),
    ANDROID(2),
    WINDOWS(3),
    APPLE(4),
    CHROME_OS(5);

    companion object {
        fun fromCode(code: Int): OsType = entries.firstOrNull { it.code == code } ?: UNKNOWN_OS
    }
}

enum class VisibilityMode {
    HIDDEN,
    YOUR_DEVICES,
    ALWAYS,
    EVERYONE_10_MIN,
}

enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    ENGLISH("en"),
    VIETNAMESE("vi");

    companion object {
        fun fromTag(tag: String): AppLanguage = entries.firstOrNull { it.tag == tag } ?: SYSTEM
    }
}

enum class DiscoverySource {
    MDNS_LAN,
    BLE_WAKEUP,
    WIFI_DIRECT,
    QR_CODE,
}

data class NearbyEndpoint(
    val endpointId: String,
    val displayName: String,
    val deviceType: DeviceType,
    val host: String,
    val port: Int,
    val source: DiscoverySource = DiscoverySource.MDNS_LAN,
    val lastSeenEpochMs: Long = System.currentTimeMillis(),
)

data class ShareFileMeta(
    val payloadId: Long,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val parentFolder: String = "",
    val sha256Hex: String = "",
)

data class ShareTextMeta(
    val payloadId: Long,
    val title: String,
    val textContent: String,
    val isUrl: Boolean,
)

data class TransferOffer(
    val senderName: String,
    val senderDeviceType: DeviceType,
    val pinCode: String,
    val files: List<ShareFileMeta> = emptyList(),
    val texts: List<ShareTextMeta> = emptyList(),
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes } + texts.sumOf { it.textContent.toByteArray(Charsets.UTF_8).size.toLong() }
    val itemCount: Int get() = files.size + texts.size
}

data class QrSharePayload(
    val endpointId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val sessionToken: String,
)
