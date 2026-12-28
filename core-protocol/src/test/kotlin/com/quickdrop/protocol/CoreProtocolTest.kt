package com.quickdrop.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class CoreProtocolTest {

    @Test
    fun `protobuf roundtrip preserves Vietnamese UTF-8 strings, longs, and nested messages`() {
        val encoded = ProtobufWriter.write {
            writeInt32(1, 42)
            writeString(2, "Điện thoại của Nhật Nam — Chia sẻ tệp tiếng Việt!")
            writeInt64(3, 9_876_543_210L)
            writeMessage(4) {
                writeBool(1, true)
                writeBytes(2, byteArrayOf(0x0A, 0x0B, 0x0C))
            }
        }
        val fields = ProtobufReader(encoded).readFieldMap()
        assertEquals(42, fields[1]!!.first().asInt())
        assertEquals("Điện thoại của Nhật Nam — Chia sẻ tệp tiếng Việt!", fields[2]!!.first().asString())
        assertEquals(9_876_543_210L, fields[3]!!.first().asLong())
        val nested = fields[4]!!.first().asMessage().readFieldMap()
        assertTrue(nested[1]!!.first().asBoolean())
        assertArrayEquals(byteArrayOf(0x0A, 0x0B, 0x0C), nested[2]!!.first().bytesValue)
    }

    @Test
    fun `mDNS service name and TXT endpoint info encode and decode accurately`() {
        val id = EndpointInfoCodec.generateEndpointId()
        assertEquals(4, id.length)
        val serviceName = EndpointInfoCodec.encodeServiceName(id)
        assertEquals(id, EndpointInfoCodec.decodeEndpointIdFromServiceName(serviceName))

        val txt = EndpointInfoCodec.encodeEndpointInfo(
            displayName = "Máy tính bảng của Nam",
            deviceType = DeviceType.TABLET,
            visible = true,
        )
        val decoded = EndpointInfoCodec.decodeEndpointInfo(txt)
        assertNotNull(decoded)
        assertEquals("Máy tính bảng của Nam", decoded!!.displayName)
        assertEquals(DeviceType.TABLET, decoded.deviceType)
        assertTrue(decoded.isVisible)

        val hiddenRaw = EndpointInfoCodec.encodeRawEndpointInfo(
            displayName = "Hidden Phone",
            deviceType = DeviceType.PHONE,
            visible = false,
        )
        assertEquals(0x10, hiddenRaw[0].toInt() and 0x10)
        assertEquals(0x00, hiddenRaw[0].toInt() and 0x01)
        val hiddenDecoded = EndpointInfoCodec.decodeRawEndpointInfo(hiddenRaw)
        assertNotNull(hiddenDecoded)
        assertTrue(!hiddenDecoded!!.isVisible)
        assertEquals(DeviceType.PHONE, hiddenDecoded.deviceType)
    }

    @Test
    fun `Samsung compatible ConnectionResponseFrame carries ANDROID os_info, bitmask 0, and safe_to_disconnect`() {
        val frame = QuickShareFrames.encodeConnectionResponse(accepted = true)
        val top = ProtobufReader(frame).readFieldMap()
        val v1 = ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
        val resp = ProtobufReader(v1[3]!!.first().bytesValue).readFieldMap()
        assertEquals(QuickShareFrames.LEGACY_STATUS_OK, resp[1]!!.first().asInt())
        assertEquals(QuickShareFrames.RESPONSE_ACCEPT, resp[3]!!.first().asInt())
        assertEquals(0, resp[5]!!.first().asInt())
        assertEquals(QuickShareFrames.SAFE_TO_DISCONNECT_VERSION, resp[7]!!.first().asInt())

        val decoded = QuickShareFrames.decodeConnectionResponse(frame)
        assertNotNull(decoded)
        assertTrue(decoded!!.accepted)
        assertEquals(OsType.ANDROID, decoded.osType)
        assertEquals(0, decoded.multiplexSocketBitmask)
        assertEquals(QuickShareFrames.SAFE_TO_DISCONNECT_VERSION, decoded.safeToDisconnectVersion)

        // Legacy peer returning only status = 0 (STATUS_OK) without field 3 must be treated as ACCEPTED
        val legacyOk = ProtobufWriter.write {
            writeEnum(1, 1)
            writeMessage(2) {
                writeEnum(1, QuickShareFrames.FRAME_CONNECTION_RESPONSE)
                writeMessage(3) {
                    writeInt32(1, 0, writeDefault = true)
                }
            }
        }
        assertTrue(QuickShareFrames.decodeConnectionResponse(legacyOk)!!.accepted)

        // Reject frame returning response = 2 must be treated as REJECTED
        val rejected = QuickShareFrames.encodeConnectionResponse(accepted = false)
        assertTrue(!QuickShareFrames.decodeConnectionResponse(rejected)!!.accepted)
    }

    @Test
    fun `ConnectionRequestFrame encodes raw endpoint_info bytes at field 6 and keep-alive at fields 8 and 9`() {
        val reqFrame = QuickShareFrames.encodeConnectionRequest(
            endpointId = "AB12",
            endpointName = "QuickDrop Phone",
            deviceType = DeviceType.PHONE,
        )
        val top = ProtobufReader(reqFrame).readFieldMap()
        val v1 = ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
        val req = ProtobufReader(v1[2]!!.first().bytesValue).readFieldMap()
        assertEquals("AB12", req[1]!!.first().asString())
        assertEquals("QuickDrop Phone", req[2]!!.first().asString())
        val rawInfo = req[6]!!.first().bytesValue
        val decodedInfo = EndpointInfoCodec.decodeRawEndpointInfo(rawInfo)
        assertNotNull(decodedInfo)
        assertEquals("QuickDrop Phone", decodedInfo!!.displayName)
        assertEquals(DeviceType.PHONE, decodedInfo.deviceType)
        assertEquals(5000, req[8]!!.first().asInt())
        assertEquals(30000, req[9]!!.first().asInt())
    }

    @Test
    fun `PairedKeyEncryptionFrame uses official field numbers and SecureMessage uses D2D metadata type 13`() {
        val secretId = byteArrayOf(1, 2, 3, 4, 5, 6)
        val signed = ByteArray(72) { it.toByte() }
        val pke = QuickShareFrames.encodePairedKeyEncryption(secretId, signed)
        val top = ProtobufReader(pke).readFieldMap()
        val v1 = ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
        assertEquals(QuickShareFrames.SHARE_FRAME_PAIRED_KEY_ENCRYPTION, v1[1]!!.first().asInt())
        val body = ProtobufReader(v1[4]!!.first().bytesValue).readFieldMap()
        assertArrayEquals(signed, body[1]!!.first().bytesValue)
        assertArrayEquals(secretId, body[2]!!.first().bytesValue)
        assertEquals(72 to 6, QuickShareFrames.decodePairedKeyEncryptionSizes(pke))
        assertEquals("1:72,2:6", QuickShareFrames.decodePairedKeyEncryptionSummary(pke))

        val gcmMeta = ProtobufReader(Ukey2Crypto.encodeGcmMetadataD2D()).readFieldMap()
        assertEquals(13, gcmMeta[1]!!.first().asInt())
        assertEquals(1, gcmMeta[2]!!.first().asInt())

        val pkr = QuickShareFrames.encodePairedKeyResult()
        val pkrV1 = ProtobufReader(ProtobufReader(pkr).readFieldMap()[2]!!.first().bytesValue).readFieldMap()
        assertEquals(QuickShareFrames.SHARE_FRAME_PAIRED_KEY_RESULT, pkrV1[1]!!.first().asInt())
        val pkrBody = ProtobufReader(pkrV1[5]!!.first().bytesValue).readFieldMap()
        assertEquals(QuickShareFrames.PAIRED_KEY_STATUS_UNABLE, pkrBody[1]!!.first().asInt())
        assertEquals(3, pkrBody[1]!!.first().asInt())
        assertEquals(3, QuickShareFrames.decodePairedKeyResultStatus(pkr))
    }

    @Test
    fun `UKEY2 full handshake wraps Ukey2Message envelopes, derives identical 4-digit PIN, and SecureMessage decrypts bidirectionally`() {
        val client = Ukey2Crypto.HandshakeSession(isClient = true)
        val server = Ukey2Crypto.HandshakeSession(isClient = false)

        val clientInit = client.createClientInit()
        assertEquals(Ukey2Crypto.MSG_CLIENT_INIT, Ukey2Crypto.unwrapUkey2Message(clientInit).first)

        val serverInit = server.handleClientInitAndCreateServerInit(clientInit)
        assertEquals(Ukey2Crypto.MSG_SERVER_INIT, Ukey2Crypto.unwrapUkey2Message(serverInit).first)

        val (clientFinish, clientKeys) = client.handleServerInitAndCreateClientFinish(serverInit)
        assertEquals(Ukey2Crypto.MSG_CLIENT_FINISH, Ukey2Crypto.unwrapUkey2Message(clientFinish).first)

        val serverKeys = server.handleClientFinish(clientFinish)

        assertEquals(4, clientKeys.authPin4Digits.length)
        assertEquals(clientKeys.authPin4Digits, serverKeys.authPin4Digits)

        val clientCipher = clientKeys.createCipher()
        val serverCipher = serverKeys.createCipher()

        val msg1 = "Xin chào QuickDrop — file_01.jpg".toByteArray(Charsets.UTF_8)
        val enc1 = clientCipher.encrypt(msg1)
        val dec1 = serverCipher.decrypt(enc1)
        assertArrayEquals(msg1, dec1)

        val msg2 = "OK accept transfer".toByteArray(Charsets.UTF_8)
        val enc2 = serverCipher.encrypt(msg2)
        val dec2 = clientCipher.decrypt(enc2)
        assertArrayEquals(msg2, dec2)
    }

    @Test
    fun `UKEY2 ServerInit alert surfaces readable error instead of missing key`() {
        val client = Ukey2Crypto.HandshakeSession(isClient = true)
        client.createClientInit()
        val alertInner = ProtobufWriter.write {
            writeEnum(1, 100) // BAD_VERSION
            writeString(2, "unsupported version")
        }
        val alertFrame = Ukey2Crypto.wrapUkey2Message(Ukey2Crypto.MSG_ALERT, alertInner)
        val error = runCatching { client.handleServerInitAndCreateClientFinish(alertFrame) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message!!.contains("BAD_VERSION"))
        assertTrue(error.message!!.contains("unsupported version"))
    }

    @Test
    fun `IntroductionFrame and PayloadTransferFrame preserve folder structure and exact chunk layout`() {
        val content = "QuickDrop payload verification data 12345".toByteArray(Charsets.UTF_8)
        val checksum = Ukey2Crypto.sha256Hex(content)
        val introBytes = QuickShareFrames.encodeIntroductionFrame(
            files = listOf(
                ShareFileMeta(
                    payloadId = 1001L,
                    name = "photo.jpg",
                    sizeBytes = content.size.toLong(),
                    mimeType = "image/jpeg",
                    parentFolder = "Vacation/Day1",
                    sha256Hex = checksum,
                )
            ),
            texts = listOf(
                ShareTextMeta(2001L, "Link", "https://example.org", isUrl = true)
            )
        )
        val introTop = ProtobufReader(introBytes).readFieldMap()
        val introV1 = ProtobufReader(introTop[2]!!.first().bytesValue).readFieldMap()
        val introBody = ProtobufReader(introV1[2]!!.first().bytesValue).readFieldMap()
        val fileMetaRaw = ProtobufReader(introBody[1]!!.first().bytesValue).readFieldMap()
        assertEquals(1001L, fileMetaRaw[3]!!.first().asLong())
        assertEquals(1001L, fileMetaRaw[6]!!.first().asLong())

        val decodedIntro = QuickShareFrames.decodeIntroductionFrame(introBytes)
        assertNotNull(decodedIntro)
        assertEquals(1, decodedIntro!!.files.size)
        assertEquals(1001L, decodedIntro.files[0].payloadId)
        assertEquals("Vacation/Day1", decodedIntro.files[0].parentFolder)
        assertEquals("image/jpeg", decodedIntro.files[0].mimeType)
        assertEquals(1, decodedIntro.texts.size)
        assertTrue(decodedIntro.texts[0].isUrl)

        val chunkBytes = QuickShareFrames.encodePayloadTransferFrame(
            payloadId = 1001L,
            payloadType = QuickShareFrames.PAYLOAD_TYPE_FILE,
            totalSize = content.size.toLong(),
            offset = 12L,
            chunkBody = content,
            isLastChunk = true,
            fileName = "photo.jpg",
            parentFolder = "Vacation/Day1",
        )
        val top = ProtobufReader(chunkBytes).readFieldMap()
        val v1 = ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
        val transfer = ProtobufReader(v1[4]!!.first().bytesValue).readFieldMap()
        val rawChunk = ProtobufReader(transfer[3]!!.first().bytesValue).readFieldMap()
        assertEquals(QuickShareFrames.CHUNK_FLAG_LAST, rawChunk[1]!!.first().asInt())
        assertEquals(12L, rawChunk[2]!!.first().asLong())
        assertArrayEquals(content, rawChunk[3]!!.first().bytesValue)

        val decodedChunk = QuickShareFrames.decodePayloadTransferFrame(chunkBytes)
        assertNotNull(decodedChunk)
        assertEquals(checksum, Ukey2Crypto.sha256Hex(decodedChunk!!.body))
        assertEquals(12L, decodedChunk.offset)
        assertTrue(decodedChunk.isLastChunk)
        assertEquals("Vacation/Day1", decodedChunk.parentFolder)

        val bytesFrames = QuickShareFrames.encodeBytesPayloadFrames(777L, introBytes)
        assertEquals(2, bytesFrames.size)
        val firstRawChunk = ProtobufReader(
            ProtobufReader(
                ProtobufReader(bytesFrames[0]).readFieldMap()[2]!!.first().bytesValue
            ).readFieldMap()[4]!!.first().bytesValue
        ).readFieldMap()[3]!!.first().asMessage().readFieldMap()
        assertNotNull("Non-last PayloadChunk must explicitly serialize flags=0 for proto2 peers", firstRawChunk[1])
        assertEquals(0, firstRawChunk[1]!!.first().asInt())

        val first = QuickShareFrames.decodePayloadTransferFrame(bytesFrames[0])!!
        val last = QuickShareFrames.decodePayloadTransferFrame(bytesFrames[1])!!
        assertEquals(QuickShareFrames.PAYLOAD_TYPE_BYTES, first.payloadType)
        assertArrayEquals(introBytes, first.body)
        assertTrue(!first.isLastChunk)
        assertEquals(0, last.body.size)
        assertTrue(last.isLastChunk)
    }

    @Test
    fun `SecureMessage HKDF derives distinct keys using SecureMessage salt and client or server info`() {
        val nextSecret = ByteArray(32) { (it + 1).toByte() }
        val d2dSalt = Ukey2Crypto.sha256("D2D".toByteArray(Charsets.UTF_8))
        val smSalt = Ukey2Crypto.sha256("SecureMessage".toByteArray(Charsets.UTF_8))
        val clientMaster = Ukey2Crypto.hkdf(d2dSalt, nextSecret, "client".toByteArray(Charsets.UTF_8), 32)
        val serverMaster = Ukey2Crypto.hkdf(d2dSalt, nextSecret, "server".toByteArray(Charsets.UTF_8), 32)
        val clientEnc = Ukey2Crypto.hkdf(smSalt, clientMaster, "ENC:2".toByteArray(Charsets.UTF_8), 32)
        val clientMac = Ukey2Crypto.hkdf(smSalt, clientMaster, "SIG:1".toByteArray(Charsets.UTF_8), 32)
        val serverEnc = Ukey2Crypto.hkdf(smSalt, serverMaster, "ENC:2".toByteArray(Charsets.UTF_8), 32)
        val serverMac = Ukey2Crypto.hkdf(smSalt, serverMaster, "SIG:1".toByteArray(Charsets.UTF_8), 32)

        val clientCipher = SecureMessageCipher(clientEnc, serverEnc, clientMac, serverMac)
        val serverCipher = SecureMessageCipher(serverEnc, clientEnc, serverMac, clientMac)
        val payload = QuickShareFrames.encodeKeepAlive(false)
        val decrypted = serverCipher.decrypt(clientCipher.encrypt(payload))
        assertArrayEquals(payload, decrypted)
        assertTrue(QuickShareFrames.isKeepAliveRequest(decrypted))
        assertTrue(!QuickShareFrames.isKeepAliveRequest(QuickShareFrames.encodeKeepAlive(true)))
    }

    @Test
    fun `QR payload codec and length-prefixed framing roundtrip`() {
        val qr = QrSharePayload("AB12", "Pixel 9", "192.168.1.42", 45678, "tok-99")
        val uri = QuickShareFrames.encodeQrPayload(qr)
        assertTrue(uri.startsWith("https://quickshare.google/qrcode#key="))
        val parsed = QuickShareFrames.decodeQrPayload(uri)
        assertEquals(qr, parsed)

        val buf = ByteArrayOutputStream()
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7)
        LengthPrefixedFrameIo.writeFrame(buf, payload)
        val readBack = LengthPrefixedFrameIo.readFrame(ByteArrayInputStream(buf.toByteArray()))
        assertArrayEquals(payload, readBack)
    }

    @Test
    fun `NearDrop compatibility checks for safe disconnect version, explicit defaults, and PIN abs hash`() {
        assertEquals(1, QuickShareFrames.SAFE_TO_DISCONNECT_VERSION)

        val discReq = QuickShareFrames.encodeDisconnection(requestSafeToDisconnect = true, ackSafeToDisconnect = false)
        val decodedReq = QuickShareFrames.decodeDisconnection(discReq)
        assertNotNull(decodedReq)
        assertTrue(decodedReq!!.requestSafeToDisconnect)
        assertTrue(!decodedReq.ackSafeToDisconnect)

        val discAck = QuickShareFrames.encodeDisconnection(requestSafeToDisconnect = false, ackSafeToDisconnect = true)
        val decodedAck = QuickShareFrames.decodeDisconnection(discAck)
        assertNotNull(decodedAck)
        assertTrue(!decodedAck!!.requestSafeToDisconnect)
        assertTrue(decodedAck.ackSafeToDisconnect)

        // PayloadHeader.is_sensitive (field 4) must be explicitly encoded even when false
        val chunk = QuickShareFrames.encodePayloadTransferFrame(
            payloadId = 42L,
            payloadType = QuickShareFrames.PAYLOAD_TYPE_BYTES,
            totalSize = 3L,
            offset = 0L,
            chunkBody = byteArrayOf(1, 2, 3),
            isLastChunk = true,
        )
        val top = ProtobufReader(chunk).readFieldMap()
        val v1 = ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
        val transfer = ProtobufReader(v1[4]!!.first().bytesValue).readFieldMap()
        val header = ProtobufReader(transfer[2]!!.first().bytesValue).readFieldMap()
        assertNotNull(header[4])
        assertTrue(!header[4]!!.first().asBoolean())

        // FileMetadata.type (field 2) must be explicitly encoded even for UNKNOWN (0)
        val intro = QuickShareFrames.encodeIntroductionFrame(
            files = listOf(ShareFileMeta(99L, "doc.bin", 10L, "application/octet-stream"))
        )
        val introV1 = ProtobufReader(ProtobufReader(intro).readFieldMap()[2]!!.first().bytesValue).readFieldMap()
        val introBody = ProtobufReader(introV1[2]!!.first().bytesValue).readFieldMap()
        val fm = ProtobufReader(introBody[1]!!.first().bytesValue).readFieldMap()
        assertNotNull(fm[2])
        assertEquals(0, fm[2]!!.first().asInt())

        // NearDrop PIN derivation uses abs(hash) % 10000 for negative rolling hashes
        val negByte = byteArrayOf((-12).toByte())
        assertEquals("0012", Ukey2Crypto.toFourDigitPin(negByte))

        // Official OsType enum codes (Windows = 3, Android = 2, ChromeOS = 5)
        assertEquals(2, OsType.ANDROID.code)
        assertEquals(3, OsType.WINDOWS.code)
        assertEquals(OsType.WINDOWS, OsType.fromCode(3))
    }

    @Test
    fun `EndpointInfoCodec decodes padded or standard Base64 and BLE 0xFEF3 Fast Advertisements`() {
        val rawInfo = EndpointInfoCodec.encodeRawEndpointInfo(
            displayName = "Galaxy S24",
            deviceType = DeviceType.PHONE,
            visible = true,
        )
        val stdBase64WithPadding = java.util.Base64.getEncoder().encodeToString(rawInfo)
        val decodedTxt = EndpointInfoCodec.decodeEndpointInfo(" \"$stdBase64WithPadding\" ")
        assertNotNull(decodedTxt)
        assertEquals("Galaxy S24", decodedTxt!!.displayName)
        assertEquals(DeviceType.PHONE, decodedTxt.deviceType)
        assertTrue(decodedTxt.isVisible)

        val paddedServiceName = "${EndpointInfoCodec.encodeServiceName("AB99")}=="
        assertEquals("AB99", EndpointInfoCodec.decodeEndpointIdFromServiceName(paddedServiceName))

        val bleFastPacket = byteArrayOf(0x4A, 'A'.code.toByte(), 'B'.code.toByte(), '9'.code.toByte(), '9'.code.toByte(), rawInfo.size.toByte()) + rawInfo
        val bleDecoded = EndpointInfoCodec.decodeBleFastAdvertisement(bleFastPacket)
        assertNotNull(bleDecoded)
        assertEquals("AB99", bleDecoded!!.endpointId)
        assertEquals("Galaxy S24", bleDecoded.endpointInfo.displayName)
        assertEquals(DeviceType.PHONE, bleDecoded.endpointInfo.deviceType)

        // Hidden or non-fast-adv packet must return null
        val nonFast = bleFastPacket.copyOf().apply { this[0] = 0x48 }
        assertEquals(null, EndpointInfoCodec.decodeBleFastAdvertisement(nonFast))
    }

    @Test
    fun `MdnsWireCodec encodes QU PTR query and decodes compressed PTR SRV TXT A responses`() {
        val query = MdnsWireCodec.encodePtrQuery(unicastResponse = true, transactionId = 0x1234)
        assertEquals(0x12, query[0].toInt() and 0xFF)
        assertEquals(0x34, query[1].toInt() and 0xFF)
        assertEquals(1, ((query[4].toInt() and 0xFF) shl 8) or (query[5].toInt() and 0xFF))
        // Last two bytes are QCLASS with QU unicast-response bit (0x8001)
        assertEquals(0x80, query[query.size - 2].toInt() and 0xFF)
        assertEquals(0x01, query[query.size - 1].toInt() and 0xFF)

        // Build a synthetic mDNS response with DNS compression pointers
        val serviceName = EndpointInfoCodec.encodeServiceName("PX10")
        val txtValue = EndpointInfoCodec.encodeEndpointInfo("Pixel 10", DeviceType.PHONE, visible = true)
        val txtPair = "n=$txtValue".toByteArray(Charsets.UTF_8)

        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v ushr 8) and 0xFF); out.write(v and 0xFF) }
        fun u32(v: Long) { u16((v ushr 16).toInt()); u16(v.toInt()) }
        fun label(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            out.write(b.size); out.write(b)
        }

        // Header: ID=0x1234, Flags=0x8400 (response), QD=0, AN=1, NS=0, AR=3
        u16(0x1234); u16(0x8400); u16(0); u16(1); u16(0); u16(3)
        // PTR answer at offset 12: _FC9F5ED42C8A._tcp.local. -> <serviceName>.<ptr to 12>
        val serviceTypeOffset = out.size()
        label("_FC9F5ED42C8A"); label("_tcp"); label("local"); out.write(0)
        u16(MdnsWireCodec.TYPE_PTR); u16(MdnsWireCodec.CLASS_IN); u32(120)
        val ptrRdata = ByteArrayOutputStream().apply {
            val b = serviceName.toByteArray(Charsets.UTF_8)
            write(b.size); write(b)
            write(0xC0); write(serviceTypeOffset)
        }.toByteArray()
        val instanceOffset = out.size() + 2
        u16(ptrRdata.size); out.write(ptrRdata)

        // SRV additional: instance -> pixel10.local.:45678
        out.write(0xC0); out.write(instanceOffset)
        u16(MdnsWireCodec.TYPE_SRV); u16(MdnsWireCodec.CLASS_IN); u32(120)
        val hostOffset = out.size() + 2 + 6
        val srvRdata = ByteArrayOutputStream().apply {
            write(0); write(0); write(0); write(0)
            write((45678 ushr 8) and 0xFF); write(45678 and 0xFF)
            val h = "pixel10".toByteArray(Charsets.UTF_8)
            write(h.size); write(h)
            val l = "local".toByteArray(Charsets.UTF_8)
            write(l.size); write(l)
            write(0)
        }.toByteArray()
        u16(srvRdata.size); out.write(srvRdata)

        // TXT additional: instance -> n=<txtValue>
        out.write(0xC0); out.write(instanceOffset)
        u16(MdnsWireCodec.TYPE_TXT); u16(MdnsWireCodec.CLASS_IN); u32(120)
        u16(txtPair.size + 1); out.write(txtPair.size); out.write(txtPair)

        // A additional: pixel10.local. -> 192.168.1.55
        out.write(0xC0); out.write(hostOffset)
        u16(MdnsWireCodec.TYPE_A); u16(MdnsWireCodec.CLASS_IN); u32(120)
        u16(4); out.write(byteArrayOf(192.toByte(), 168.toByte(), 1, 55))

        val parsed = MdnsWireCodec.parseResponse(out.toByteArray())
        assertNotNull(parsed)
        assertEquals(1, parsed!!.ptrRecords.size)
        assertEquals(1, parsed.srvRecords.size)
        assertEquals(45678, parsed.srvRecords[0].port)
        assertEquals("pixel10.local", parsed.srvRecords[0].target)
        assertEquals(1, parsed.txtRecords.size)
        val decoded = EndpointInfoCodec.decodeEndpointInfo(String(parsed.txtRecords[0].attributes["n"]!!, Charsets.UTF_8))
        assertEquals("Pixel 10", decoded?.displayName)
        assertEquals(DeviceType.PHONE, decoded?.deviceType)
        assertEquals(1, parsed.addressRecords.size)
        assertEquals("192.168.1.55", parsed.addressRecords[0].address)

        // Canonical instance normalization matches NsdManager short name and full FQDN
        assertEquals(
            MdnsWireCodec.canonicalInstanceLabel(serviceName),
            MdnsWireCodec.canonicalInstanceLabel(parsed.ptrRecords[0].target),
        )
        assertTrue(MdnsWireCodec.isQuickShareService(parsed.ptrRecords[0].target))

        // Malformed / query packets return null safely
        assertEquals(null, MdnsWireCodec.parseResponse(query))
        assertEquals(null, MdnsWireCodec.parseResponse(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `EndpointInfoCodec account salt matches same normalized email and rejects mismatches or blanks`() {
        val salt = EndpointInfoCodec.encodeAccountSalt("  User@Example.COM ")
        assertNotNull(salt)
        assertEquals(16, salt!!.size)
        assertArrayEquals(salt, EndpointInfoCodec.encodeAccountSalt("user@example.com"))
        assertEquals(null, EndpointInfoCodec.encodeAccountSalt(null))
        assertEquals(null, EndpointInfoCodec.encodeAccountSalt("   "))

        val reqWithEmail = QuickShareFrames.encodeConnectionRequest(
            endpointId = "QD01",
            endpointName = "QuickDrop A",
            deviceType = DeviceType.PHONE,
            endpointInfoSalt = salt,
        )
        val reqTop = ProtobufReader(reqWithEmail).readFieldMap()
        val reqV1 = ProtobufReader(reqTop[2]!!.first().bytesValue).readFieldMap()
        val reqMsg = ProtobufReader(reqV1[2]!!.first().bytesValue).readFieldMap()
        val rawInfo = reqMsg[6]!!.first().bytesValue

        assertTrue(EndpointInfoCodec.matchesAccountEmail(rawInfo, "user@example.com"))
        assertTrue(EndpointInfoCodec.matchesAccountEmail(rawInfo, " USER@example.com\n"))
        assertTrue(!EndpointInfoCodec.matchesAccountEmail(rawInfo, "other@example.com"))
        assertTrue(!EndpointInfoCodec.matchesAccountEmail(rawInfo, null))
        assertTrue(!EndpointInfoCodec.matchesAccountEmail(rawInfo, ""))

        // Random-salt request must never match a signed-in email
        val randomRaw = EndpointInfoCodec.encodeRawEndpointInfo("Stranger", DeviceType.PHONE, visible = true)
        assertTrue(!EndpointInfoCodec.matchesAccountEmail(randomRaw, "user@example.com"))
    }

    @Test
    fun `BLE Fast Advertisement and mDNS query plus announcement roundtrip cleanly`() {
        val fastAdv = EndpointInfoCodec.encodeBleFastAdvertisement(
            endpointId = "V213",
            displayName = "V2134",
            deviceType = DeviceType.PHONE,
            visible = true,
        )
        val decodedFast = EndpointInfoCodec.decodeBleFastAdvertisement(fastAdv)
        assertNotNull(decodedFast)
        assertEquals("V213", decodedFast!!.endpointId)
        assertEquals("V2134", decodedFast.endpointInfo.displayName)
        assertEquals(DeviceType.PHONE, decodedFast.endpointInfo.deviceType)
        assertTrue(decodedFast.endpointInfo.isVisible)

        val ptrQuery = MdnsWireCodec.encodePtrQuery(unicastResponse = true, transactionId = 0x5678)
        val parsedQuery = MdnsWireCodec.parseQuery(ptrQuery)
        assertNotNull(parsedQuery)
        assertEquals(0x5678, parsedQuery!!.transactionId)
        assertEquals(1, parsedQuery.questions.size)
        assertEquals(MdnsWireCodec.TYPE_PTR, parsedQuery.questions[0].qType)
        assertTrue(parsedQuery.questions[0].unicastResponse)
        assertTrue(MdnsWireCodec.isQuickShareService(parsedQuery.questions[0].name))

        val serviceName = EndpointInfoCodec.encodeServiceName("V213")
        val txtVal = EndpointInfoCodec.encodeEndpointInfo("V2134", DeviceType.PHONE, visible = true)
        val announcement = MdnsWireCodec.encodeServiceAnnouncement(
            serviceInstanceName = serviceName,
            hostLabel = "quickdrop-v213",
            port = 43210,
            txtAttributes = mapOf("n" to txtVal),
            ipv4Address = byteArrayOf(192.toByte(), 168.toByte(), 1, 88),
            ttlSeconds = 120L,
            transactionId = 0x5678,
            answerPtr = true,
            answerSrv = false,
            answerTxt = false,
            answerAddress = false,
        )
        val parsedResp = MdnsWireCodec.parseResponse(announcement)
        assertNotNull(parsedResp)
        assertEquals(1, parsedResp!!.ptrRecords.size)
        assertEquals(1, parsedResp.srvRecords.size)
        assertEquals(43210, parsedResp.srvRecords[0].port)
        assertEquals(1, parsedResp.txtRecords.size)
        val decodedInfo = EndpointInfoCodec.decodeEndpointInfo(
            String(parsedResp.txtRecords[0].attributes["n"]!!, Charsets.UTF_8)
        )
        assertEquals("V2134", decodedInfo?.displayName)
        assertEquals(1, parsedResp.addressRecords.size)
        assertEquals("192.168.1.88", parsedResp.addressRecords[0].address)
    }

    @Test
    fun `decodeIntroductionFrame falls back to non-zero field 6 when field 3 is zero`() {
        val introBytes = ProtobufWriter.write {
            writeEnum(1, 1)
            writeMessage(2) {
                writeEnum(1, QuickShareFrames.SHARE_FRAME_INTRODUCTION)
                writeMessage(2) {
                    writeMessage(1) {
                        writeString(1, "fallback.jpg")
                        writeInt32(2, 1, writeDefault = true)
                        writeInt64(3, 0L, writeDefault = true)
                        writeInt64(4, 1234L, writeDefault = true)
                        writeString(5, "image/jpeg")
                        writeInt64(6, 555666777L, writeDefault = true)
                    }
                }
            }
        }
        val decoded = QuickShareFrames.decodeIntroductionFrame(introBytes)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.files.size)
        assertEquals(555666777L, decoded.files[0].payloadId)
        assertEquals("fallback.jpg", decoded.files[0].name)
        assertEquals(1234L, decoded.files[0].sizeBytes)
        assertEquals("image/jpeg", decoded.files[0].mimeType)
    }

    @Test
    fun `BLE 0xFE2C Fast Initiation beacon matches Quick Share prefix and fits legacy 31B PDU`() {
        val salt = ByteArray(10) { (it + 0x10).toByte() }
        val beacon = EndpointInfoCodec.encodeBleFastInitiationBeacon(salt)
        assertEquals(24, beacon.size)
        // 4 bytes AD header (len, 0x16, 0x2C, 0xFE) + 24 bytes data = 28 bytes (<= 31B legacy limit)
        assertTrue(4 + beacon.size <= 31)
        assertEquals(0xFC, beacon[0].toInt() and 0xFF)
        assertEquals(0x12, beacon[1].toInt() and 0xFF)
        assertEquals(0x8E, beacon[2].toInt() and 0xFF)
        assertEquals(0x01, beacon[3].toInt() and 0xFF)
        assertEquals(0x42, beacon[4].toInt() and 0xFF)
        for (i in 5..13) assertEquals(0, beacon[i].toInt())
        assertArrayEquals(salt, beacon.copyOfRange(14, 24))

        assertTrue(EndpointInfoCodec.isBleFastInitiationBeacon(beacon))
        assertTrue(!EndpointInfoCodec.isBleFastInitiationBeacon(byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x01, 0x02)))
        assertTrue(!EndpointInfoCodec.isBleFastInitiationBeacon(byteArrayOf(0xFC.toByte(), 0x12.toByte())))
    }
}
