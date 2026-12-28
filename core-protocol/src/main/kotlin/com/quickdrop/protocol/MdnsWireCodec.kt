package com.quickdrop.protocol

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin RFC 6762 / RFC 1035 mDNS wire encoder and parser used for active
 * Quick Share (`_FC9F5ED42C8A._tcp.local.`) queries with legacy unicast replies (§6.7).
 * Sending queries from an ephemeral UDP port to 224.0.0.251:5353 avoids conflicting with
 * the OS mDNS daemon on port 5353 and bypasses AP multicast-to-client reply filtering.
 */
object MdnsWireCodec {
    const val MDNS_MULTICAST_HOST = "224.0.0.251"
    const val MDNS_PORT = 5353
    const val QUICK_SHARE_FQDN = "_FC9F5ED42C8A._tcp.local."

    const val TYPE_A = 1
    const val TYPE_PTR = 12
    const val TYPE_TXT = 16
    const val TYPE_AAAA = 28
    const val TYPE_SRV = 33
    const val TYPE_ANY = 255

    const val CLASS_IN = 1
    private const val CLASS_UNICAST_RESPONSE_BIT = 0x8000
    private const val CLASS_CACHE_FLUSH_BIT = 0x8000

    data class SrvRecord(
        val name: String,
        val port: Int,
        val target: String,
        val ttlSeconds: Long,
    )

    data class TxtRecord(
        val name: String,
        val attributes: Map<String, ByteArray>,
        val ttlSeconds: Long,
    )

    data class PtrRecord(
        val name: String,
        val target: String,
        val ttlSeconds: Long,
    )

    data class AddressRecord(
        val name: String,
        val address: String,
        val isIpv4: Boolean,
        val ttlSeconds: Long,
    )

    data class MdnsResponse(
        val ptrRecords: List<PtrRecord>,
        val srvRecords: List<SrvRecord>,
        val txtRecords: List<TxtRecord>,
        val addressRecords: List<AddressRecord>,
    )

    data class QueryQuestion(
        val name: String,
        val qType: Int,
        val unicastResponse: Boolean = true,
    )

    data class MdnsQuery(
        val transactionId: Int,
        val questions: List<QueryQuestion>,
    )

    fun encodeQuery(
        questions: List<QueryQuestion>,
        transactionId: Int = 0,
    ): ByteArray {
        val out = ByteArrayOutputStream(128)
        // Header (12 bytes): ID, Flags=0, QDCOUNT, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
        writeU16(out, transactionId)
        writeU16(out, 0)
        writeU16(out, questions.size)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)
        for (q in questions) {
            writeDnsName(out, q.name)
            writeU16(out, q.qType)
            val qClass = CLASS_IN or (if (q.unicastResponse) CLASS_UNICAST_RESPONSE_BIT else 0)
            writeU16(out, qClass)
        }
        return out.toByteArray()
    }

    fun encodePtrQuery(
        serviceFqdn: String = QUICK_SHARE_FQDN,
        unicastResponse: Boolean = true,
        transactionId: Int = 0,
    ): ByteArray = encodeQuery(
        questions = listOf(QueryQuestion(serviceFqdn, TYPE_PTR, unicastResponse)),
        transactionId = transactionId,
    )

    fun encodeServiceDetailQuery(
        instanceFqdn: String,
        unicastResponse: Boolean = true,
        transactionId: Int = 0,
    ): ByteArray = encodeQuery(
        questions = listOf(
            QueryQuestion(instanceFqdn, TYPE_SRV, unicastResponse),
            QueryQuestion(instanceFqdn, TYPE_TXT, unicastResponse),
        ),
        transactionId = transactionId,
    )

    fun encodeHostAddressQuery(
        hostFqdn: String,
        unicastResponse: Boolean = true,
        transactionId: Int = 0,
    ): ByteArray = encodeQuery(
        questions = listOf(
            QueryQuestion(hostFqdn, TYPE_A, unicastResponse),
            QueryQuestion(hostFqdn, TYPE_AAAA, unicastResponse),
        ),
        transactionId = transactionId,
    )

    /**
     * Parses an incoming mDNS query packet (`QR = 0`) so [MdnsResponder] can answer
     * Quick Share PTR/SRV/TXT/A/AAAA questions directly.
     */
    fun parseQuery(data: ByteArray, length: Int = data.size): MdnsQuery? {
        val len = length.coerceAtMost(data.size)
        if (len < 12) return null
        val txId = readU16(data, 0)
        val flags = readU16(data, 2)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) return null
        val qdCount = readU16(data, 4)
        if (qdCount <= 0 || qdCount > 64) return null

        var offset = 12
        val questions = ArrayList<QueryQuestion>(qdCount)
        repeat(qdCount) {
            val (name, afterName) = readDnsName(data, len, offset) ?: return null
            if (afterName + 4 > len) return null
            val qType = readU16(data, afterName)
            val qClass = readU16(data, afterName + 2)
            offset = afterName + 4
            questions.add(
                QueryQuestion(
                    name = name,
                    qType = qType,
                    unicastResponse = (qClass and CLASS_UNICAST_RESPONSE_BIT) != 0,
                )
            )
        }
        return MdnsQuery(transactionId = txId, questions = questions)
    }

    /**
     * Encodes an RFC 6762 authoritative DNS-SD response (`QR=1, AA=1`) advertising a Quick Share
     * receiver endpoint with PTR, SRV, TXT, and A/AAAA records in a single UDP datagram.
     */
    fun encodeServiceAnnouncement(
        serviceInstanceName: String,
        hostLabel: String,
        port: Int,
        txtAttributes: Map<String, String>,
        ipv4Address: ByteArray? = null,
        ipv6Address: ByteArray? = null,
        serviceTypeFqdn: String = QUICK_SHARE_FQDN,
        ttlSeconds: Long = 120L,
        transactionId: Int = 0,
        answerPtr: Boolean = true,
        answerSrv: Boolean = true,
        answerTxt: Boolean = true,
        answerAddress: Boolean = true,
    ): ByteArray {
        val cleanType = serviceTypeFqdn.trim().trimEnd('.') + "."
        val instanceFqdn = "${serviceInstanceName.trim().trimEnd('.')}.$cleanType"
        val hostFqdn = "${hostLabel.trim().trimEnd('.')}.local."

        val answers = mutableListOf<ByteArray>()
        val additionals = mutableListOf<ByteArray>()

        fun buildPtr(): ByteArray = ByteArrayOutputStream(96).also { out ->
            writeDnsName(out, cleanType)
            writeU16(out, TYPE_PTR)
            writeU16(out, CLASS_IN) // PTR is shared record (no cache-flush bit)
            writeU32(out, ttlSeconds)
            val rdata = ByteArrayOutputStream(64).also { r -> writeDnsName(r, instanceFqdn) }.toByteArray()
            writeU16(out, rdata.size)
            out.write(rdata)
        }.toByteArray()

        fun buildSrv(): ByteArray = ByteArrayOutputStream(96).also { out ->
            writeDnsName(out, instanceFqdn)
            writeU16(out, TYPE_SRV)
            writeU16(out, CLASS_IN or CLASS_CACHE_FLUSH_BIT)
            writeU32(out, ttlSeconds)
            val rdata = ByteArrayOutputStream(64).also { r ->
                writeU16(r, 0) // priority
                writeU16(r, 0) // weight
                writeU16(r, port)
                writeDnsName(r, hostFqdn)
            }.toByteArray()
            writeU16(out, rdata.size)
            out.write(rdata)
        }.toByteArray()

        fun buildTxt(): ByteArray = ByteArrayOutputStream(192).also { out ->
            writeDnsName(out, instanceFqdn)
            writeU16(out, TYPE_TXT)
            writeU16(out, CLASS_IN or CLASS_CACHE_FLUSH_BIT)
            writeU32(out, ttlSeconds)
            val rdata = encodeTxtRdata(txtAttributes)
            writeU16(out, rdata.size)
            out.write(rdata)
        }.toByteArray()

        fun buildA(addr: ByteArray): ByteArray = ByteArrayOutputStream(48).also { out ->
            writeDnsName(out, hostFqdn)
            writeU16(out, TYPE_A)
            writeU16(out, CLASS_IN or CLASS_CACHE_FLUSH_BIT)
            writeU32(out, ttlSeconds)
            writeU16(out, 4)
            out.write(addr, 0, 4)
        }.toByteArray()

        fun buildAAAA(addr: ByteArray): ByteArray = ByteArrayOutputStream(64).also { out ->
            writeDnsName(out, hostFqdn)
            writeU16(out, TYPE_AAAA)
            writeU16(out, CLASS_IN or CLASS_CACHE_FLUSH_BIT)
            writeU32(out, ttlSeconds)
            writeU16(out, 16)
            out.write(addr, 0, 16)
        }.toByteArray()

        val ptrRecord = buildPtr()
        if (answerPtr) answers.add(ptrRecord)

        val srvRecord = buildSrv()
        if (answerSrv) answers.add(srvRecord) else if (answerPtr) additionals.add(srvRecord)

        val txtRecord = buildTxt()
        if (answerTxt) answers.add(txtRecord) else if (answerPtr || answerSrv) additionals.add(txtRecord)

        if (ipv4Address != null && ipv4Address.size == 4) {
            val aRecord = buildA(ipv4Address)
            if (answerAddress) answers.add(aRecord) else if (answerPtr || answerSrv) additionals.add(aRecord)
        }
        if (ipv6Address != null && ipv6Address.size == 16) {
            val aaaaRecord = buildAAAA(ipv6Address)
            if (answerAddress) answers.add(aaaaRecord) else if (answerPtr || answerSrv) additionals.add(aaaaRecord)
        }

        val out = ByteArrayOutputStream(512)
        writeU16(out, transactionId)
        writeU16(out, 0x8400) // QR=1 (Response), AA=1 (Authoritative)
        writeU16(out, 0) // QDCOUNT
        writeU16(out, answers.size)
        writeU16(out, 0) // NSCOUNT
        writeU16(out, additionals.size)
        answers.forEach { out.write(it) }
        additionals.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun encodeTxtRdata(attributes: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream(128)
        if (attributes.isEmpty()) {
            out.write(0)
            return out.toByteArray()
        }
        for ((key, value) in attributes) {
            val entry = "$key=$value".toByteArray(StandardCharsets.UTF_8)
            if (entry.size > 255) continue
            out.write(entry.size)
            out.write(entry)
        }
        if (out.size() == 0) out.write(0)
        return out.toByteArray()
    }

    fun parseResponse(data: ByteArray, length: Int = data.size): MdnsResponse? {
        val len = length.coerceAtMost(data.size)
        if (len < 12) return null
        val flags = readU16(data, 2)
        val isResponse = (flags and 0x8000) != 0
        if (!isResponse) return null

        val qdCount = readU16(data, 4)
        val anCount = readU16(data, 6)
        val nsCount = readU16(data, 8)
        val arCount = readU16(data, 10)
        val totalRr = anCount + nsCount + arCount
        if (totalRr <= 0 || totalRr > 256) return null

        var offset = 12
        repeat(qdCount) {
            val next = skipDnsName(data, len, offset) ?: return null
            offset = next + 4
            if (offset > len) return null
        }

        val ptrs = mutableListOf<PtrRecord>()
        val srvs = mutableListOf<SrvRecord>()
        val txts = mutableListOf<TxtRecord>()
        val addrs = mutableListOf<AddressRecord>()

        repeat(totalRr) {
            val (name, afterName) = readDnsName(data, len, offset) ?: return@repeat
            if (afterName + 10 > len) return@repeat
            val rrType = readU16(data, afterName)
            val ttl = readU32(data, afterName + 4)
            val rdLength = readU16(data, afterName + 8)
            val rdataStart = afterName + 10
            val rdataEnd = rdataStart + rdLength
            if (rdataEnd > len) return@repeat
            offset = rdataEnd

            when (rrType) {
                TYPE_PTR -> {
                    val target = readDnsName(data, len, rdataStart)?.first ?: return@repeat
                    ptrs.add(PtrRecord(name = name, target = target, ttlSeconds = ttl))
                }
                TYPE_SRV -> {
                    if (rdLength < 7) return@repeat
                    val port = readU16(data, rdataStart + 4)
                    val target = readDnsName(data, len, rdataStart + 6)?.first ?: return@repeat
                    srvs.add(SrvRecord(name = name, port = port, target = target, ttlSeconds = ttl))
                }
                TYPE_TXT -> {
                    val attrs = parseTxtRdata(data, rdataStart, rdataEnd)
                    txts.add(TxtRecord(name = name, attributes = attrs, ttlSeconds = ttl))
                }
                TYPE_A -> {
                    if (rdLength == 4) {
                        val ipBytes = data.copyOfRange(rdataStart, rdataEnd)
                        val addr = runCatching { InetAddress.getByAddress(ipBytes) as? Inet4Address }.getOrNull()
                        val host = addr?.hostAddress
                        if (host != null && !addr.isLoopbackAddress) {
                            addrs.add(AddressRecord(name = name, address = host, isIpv4 = true, ttlSeconds = ttl))
                        }
                    }
                }
                TYPE_AAAA -> {
                    if (rdLength == 16) {
                        val ipBytes = data.copyOfRange(rdataStart, rdataEnd)
                        val addr = runCatching { InetAddress.getByAddress(ipBytes) as? Inet6Address }.getOrNull()
                        val host = addr?.hostAddress
                        if (host != null && !addr.isLoopbackAddress) {
                            addrs.add(AddressRecord(name = name, address = host, isIpv4 = false, ttlSeconds = ttl))
                        }
                    }
                }
            }
        }
        return MdnsResponse(ptrs, srvs, txts, addrs)
    }

    /**
     * Normalizes either an `NsdManager` short service name (e.g. `I0FCRTQ...`) or a full DNS
     * instance name (e.g. `I0FCRTQ...._FC9F5ED42C8A._tcp.local.`) to a canonical lowercase key.
     */
    fun canonicalInstanceLabel(serviceName: String): String {
        val trimmed = serviceName.trim().trimEnd('.')
        return trimmed.substringBefore('.').lowercase()
    }

    fun isQuickShareService(name: String): Boolean {
        val normalized = name.trim().trimEnd('.').lowercase()
        val target = QUICK_SHARE_FQDN.trimEnd('.').lowercase()
        return normalized == target || normalized.endsWith(".$target")
    }

    fun parseTxtRdata(data: ByteArray, start: Int, end: Int): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        var pos = start
        while (pos < end) {
            val segLen = data[pos].toInt() and 0xFF
            pos++
            if (segLen == 0) continue
            if (pos + segLen > end) break
            val eqIdx = (pos until pos + segLen).firstOrNull { data[it] == '='.code.toByte() }
            if (eqIdx != null && eqIdx > pos) {
                val key = String(data, pos, eqIdx - pos, StandardCharsets.UTF_8)
                val value = data.copyOfRange(eqIdx + 1, pos + segLen)
                map[key] = value
            } else {
                val key = String(data, pos, segLen, StandardCharsets.UTF_8)
                map[key] = ByteArray(0)
            }
            pos += segLen
        }
        return map
    }

    private fun writeDnsName(out: ByteArrayOutputStream, name: String) {
        val labels = name.trim().trimEnd('.').split('.').filter { it.isNotEmpty() }
        for (label in labels) {
            val bytes = label.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size > 63) continue
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun skipDnsName(data: ByteArray, len: Int, startOffset: Int): Int? {
        var pos = startOffset
        var jumps = 0
        while (pos < len && jumps++ < 64) {
            val labelLen = data[pos].toInt() and 0xFF
            if (labelLen == 0) return pos + 1
            if ((labelLen and 0xC0) == 0xC0) {
                return if (pos + 1 < len) pos + 2 else null
            }
            pos += 1 + labelLen
        }
        return null
    }

    private fun readDnsName(data: ByteArray, len: Int, startOffset: Int): Pair<String, Int>? {
        val parts = mutableListOf<String>()
        var pos = startOffset
        var endPos = -1
        var jumped = false
        var jumps = 0
        while (pos < len && jumps++ < 64) {
            val labelLen = data[pos].toInt() and 0xFF
            if (labelLen == 0) {
                if (!jumped) endPos = pos + 1
                return parts.joinToString(".") to endPos
            }
            if ((labelLen and 0xC0) == 0xC0) {
                if (pos + 1 >= len) return null
                val ptr = ((labelLen and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                if (ptr >= len) return null
                if (!jumped) {
                    endPos = pos + 2
                    jumped = true
                }
                pos = ptr
                continue
            }
            val next = pos + 1 + labelLen
            if (next > len) return null
            parts.add(String(data, pos + 1, labelLen, StandardCharsets.UTF_8))
            pos = next
        }
        return null
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun readU32(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)
}
