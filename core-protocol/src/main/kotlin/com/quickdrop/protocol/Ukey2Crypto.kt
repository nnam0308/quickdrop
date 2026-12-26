package com.quickdrop.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JDK implementation of UKEY2 (P-256 ECDH + SHA-512 commitment + HKDF-SHA256)
 * and SecureMessage (AES-256-CBC + HMAC-SHA256 Encrypt-then-MAC) matching the
 * official `ukey2.proto`, `securemessage.proto`, and `device_to_device_messages.proto`
 * wire formats used by Quick Share / NearDrop.
 */
object Ukey2Crypto {
    // Ukey2Message.Type
    const val MSG_ALERT = 1
    const val MSG_CLIENT_INIT = 2
    const val MSG_SERVER_INIT = 3
    const val MSG_CLIENT_FINISH = 4

    // Ukey2HandshakeCipher
    const val CIPHER_P256_SHA512 = 100

    // SecureMessage schemes
    private const val SIG_SCHEME_HMAC_SHA256 = 1
    private const val ENC_SCHEME_AES_256_CBC = 2

    // securegcm.Type.DEVICE_TO_DEVICE_MESSAGE = 13
    private const val GCM_TYPE_DEVICE_TO_DEVICE_MESSAGE = 13

    private val secureRandom = SecureRandom()
    private val hkdfInfoClientKey = "client".toByteArray(StandardCharsets.UTF_8)
    private val hkdfInfoServerKey = "server".toByteArray(StandardCharsets.UTF_8)
    private val hkdfSaltD2D = sha256("D2D".toByteArray(StandardCharsets.UTF_8))
    private val hkdfSaltSecureMessage = sha256("SecureMessage".toByteArray(StandardCharsets.UTF_8))
    private val hkdfInfoEncrypt = "ENC:2".toByteArray(StandardCharsets.UTF_8)
    private val hkdfInfoMac = "SIG:1".toByteArray(StandardCharsets.UTF_8)

    data class SessionKeys(
        val authPin4Digits: String,
        val encryptKey: ByteArray,
        val decryptKey: ByteArray,
        val encryptMacKey: ByteArray,
        val decryptMacKey: ByteArray,
    ) {
        fun createCipher(): SecureMessageCipher = SecureMessageCipher(
            encryptKey = encryptKey,
            decryptKey = decryptKey,
            encryptMacKey = encryptMacKey,
            decryptMacKey = decryptMacKey,
        )
    }

    class HandshakeSession(private val isClient: Boolean) {
        private val keyPair: KeyPair = generateP256KeyPair()
        private var clientInitFrameBytes: ByteArray = ByteArray(0)
        private var serverInitFrameBytes: ByteArray = ByteArray(0)
        private var expectedCommitment: ByteArray = ByteArray(0)
        private var clientFinishFrameBytes: ByteArray = ByteArray(0)

        /** Returns serialized `Ukey2Message(CLIENT_INIT, Ukey2ClientInit)`. */
        fun createClientInit(): ByteArray {
            require(isClient) { "Only client creates ClientInit" }
            val random = ByteArray(32).also { secureRandom.nextBytes(it) }
            val clientFinishInner = ProtobufWriter.write {
                writeBytes(1, encodeGenericPublicKey(keyPair.public as ECPublicKey))
            }
            // Per UKEY2 spec, commitment is SHA-512 of the FULL serialized Ukey2Message(CLIENT_FINISH).
            clientFinishFrameBytes = wrapUkey2Message(MSG_CLIENT_FINISH, clientFinishInner)
            val commitment = sha512(clientFinishFrameBytes)

            val clientInitInner = ProtobufWriter.write {
                writeInt32(1, 1) // version = 1
                writeBytes(2, random)
                writeMessage(3) { // repeated CipherCommitment cipher_commitments
                    writeEnum(1, CIPHER_P256_SHA512)
                    writeBytes(2, commitment)
                }
                writeString(4, "AES_256_CBC-HMAC_SHA256")
            }
            clientInitFrameBytes = wrapUkey2Message(MSG_CLIENT_INIT, clientInitInner)
            return clientInitFrameBytes
        }

        /** Accepts serialized `Ukey2Message(CLIENT_INIT)` and returns serialized `Ukey2Message(SERVER_INIT)`. */
        fun handleClientInitAndCreateServerInit(rawClientInitFrame: ByteArray): ByteArray {
            require(!isClient) { "Only server handles ClientInit" }
            val (msgType, msgData) = unwrapUkey2Message(rawClientInitFrame)
            if (msgType == MSG_ALERT) {
                error("UKEY2 Alert from peer during ClientInit: ${decodeUkey2Alert(msgData)}")
            }
            require(msgType == MSG_CLIENT_INIT) {
                "Expected UKEY2 CLIENT_INIT (2), got message_type=$msgType"
            }

            clientInitFrameBytes = rawClientInitFrame
            val map = ProtobufReader(msgData).readFieldMap()
            val commitments = map[3].orEmpty().map { it.asMessage().readFieldMap() }
            val chosen = commitments.firstOrNull {
                (it[1]?.firstOrNull()?.asInt() ?: 0) == CIPHER_P256_SHA512
            } ?: commitments.firstOrNull()
                ?: error("Missing cipher_commitments in UKEY2 ClientInit")
            expectedCommitment = chosen[2]?.firstOrNull()?.bytesValue
                ?: error("Missing commitment bytes in UKEY2 ClientInit")

            val random = ByteArray(32).also { secureRandom.nextBytes(it) }
            val pubProto = encodeGenericPublicKey(keyPair.public as ECPublicKey)
            val serverInitInner = ProtobufWriter.write {
                writeInt32(1, 1) // version = 1
                writeBytes(2, random)
                writeEnum(3, CIPHER_P256_SHA512)
                writeBytes(4, pubProto)
            }
            serverInitFrameBytes = wrapUkey2Message(MSG_SERVER_INIT, serverInitInner)
            return serverInitFrameBytes
        }

        /**
         * Accepts serialized `Ukey2Message(SERVER_INIT)` and returns
         * `(serialized Ukey2Message(CLIENT_FINISH), SessionKeys)`.
         */
        fun handleServerInitAndCreateClientFinish(rawServerInitFrame: ByteArray): Pair<ByteArray, SessionKeys> {
            require(isClient) { "Only client handles ServerInit" }
            val (msgType, msgData) = unwrapUkey2Message(rawServerInitFrame)
            if (msgType == MSG_ALERT) {
                error("UKEY2 Alert from peer during ServerInit: ${decodeUkey2Alert(msgData)}")
            }
            require(msgType == MSG_SERVER_INIT) {
                "Expected UKEY2 SERVER_INIT (3), got message_type=$msgType"
            }

            serverInitFrameBytes = rawServerInitFrame
            val map = ProtobufReader(msgData).readFieldMap()
            val cipher = map[3]?.firstOrNull()?.asInt() ?: 0
            require(cipher == 0 || cipher == CIPHER_P256_SHA512) {
                "Unsupported UKEY2 handshake cipher: $cipher"
            }
            val serverPubBytes = map[4]?.firstOrNull()?.bytesValue
                ?: error("Missing server public key in UKEY2 ServerInit")
            val serverPub = decodeGenericPublicKey(serverPubBytes)
            val keys = deriveSessionKeys(serverPub, isClient = true)
            return clientFinishFrameBytes to keys
        }

        /** Accepts serialized `Ukey2Message(CLIENT_FINISH)` and verifies its SHA-512 commitment. */
        fun handleClientFinish(rawClientFinishFrame: ByteArray): SessionKeys {
            require(!isClient) { "Only server handles ClientFinish" }
            val (msgType, msgData) = unwrapUkey2Message(rawClientFinishFrame)
            if (msgType == MSG_ALERT) {
                error("UKEY2 Alert from peer during ClientFinish: ${decodeUkey2Alert(msgData)}")
            }
            require(msgType == MSG_CLIENT_FINISH) {
                "Expected UKEY2 CLIENT_FINISH (4), got message_type=$msgType"
            }

            val actualCommit = sha512(rawClientFinishFrame)
            require(MessageDigest.isEqual(actualCommit, expectedCommitment)) {
                "UKEY2 commitment verification failed"
            }
            val map = ProtobufReader(msgData).readFieldMap()
            val clientPubBytes = map[1]?.firstOrNull()?.bytesValue
                ?: error("Missing client public key in UKEY2 ClientFinish")
            val clientPub = decodeGenericPublicKey(clientPubBytes)
            return deriveSessionKeys(clientPub, isClient = false)
        }

        private fun deriveSessionKeys(peerPublicKey: PublicKey, isClient: Boolean): SessionKeys {
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(keyPair.private)
            ka.doPhase(peerPublicKey, true)
            val sharedSecret = ka.generateSecret()
            val dhs = sha256(sharedSecret)
            // Per UKEY2 spec, info is the concatenation of raw ClientInit and ServerInit Ukey2Message bytes.
            val ukeyInfo = clientInitFrameBytes + serverInitFrameBytes
            val nextSecret = hkdf(
                salt = "UKEY2 v1 next".toByteArray(StandardCharsets.UTF_8),
                ikm = dhs,
                info = ukeyInfo,
                length = 32,
            )
            val authString = hkdf(
                salt = "UKEY2 v1 auth".toByteArray(StandardCharsets.UTF_8),
                ikm = dhs,
                info = ukeyInfo,
                length = 32,
            )

            val clientMaster = hkdf(salt = hkdfSaltD2D, ikm = nextSecret, info = hkdfInfoClientKey, length = 32)
            val serverMaster = hkdf(salt = hkdfSaltD2D, ikm = nextSecret, info = hkdfInfoServerKey, length = 32)

            val clientEnc = hkdf(salt = hkdfSaltSecureMessage, ikm = clientMaster, info = hkdfInfoEncrypt, length = 32)
            val clientMac = hkdf(salt = hkdfSaltSecureMessage, ikm = clientMaster, info = hkdfInfoMac, length = 32)
            val serverEnc = hkdf(salt = hkdfSaltSecureMessage, ikm = serverMaster, info = hkdfInfoEncrypt, length = 32)
            val serverMac = hkdf(salt = hkdfSaltSecureMessage, ikm = serverMaster, info = hkdfInfoMac, length = 32)

            return SessionKeys(
                authPin4Digits = toFourDigitPin(authString),
                encryptKey = if (isClient) clientEnc else serverEnc,
                decryptKey = if (isClient) serverEnc else clientEnc,
                encryptMacKey = if (isClient) clientMac else serverMac,
                decryptMacKey = if (isClient) serverMac else clientMac,
            )
        }
    }

    fun wrapUkey2Message(type: Int, messageData: ByteArray): ByteArray = ProtobufWriter.write {
        writeEnum(1, type)
        writeBytes(2, messageData, writeDefault = true)
    }

    fun unwrapUkey2Message(raw: ByteArray): Pair<Int, ByteArray> {
        val map = ProtobufReader(raw).readFieldMap()
        val msgType = map[1]?.firstOrNull()?.asInt()
            ?: error("Invalid Ukey2Message: missing message_type (field 1)")
        val msgData = map[2]?.firstOrNull()?.bytesValue ?: ByteArray(0)
        return msgType to msgData
    }

    fun decodeUkey2Alert(alertData: ByteArray): String = runCatching {
        val map = ProtobufReader(alertData).readFieldMap()
        val code = map[1]?.firstOrNull()?.asInt() ?: 0
        val desc = map[2]?.firstOrNull()?.asString().orEmpty()
        val name = when (code) {
            1 -> "BAD_MESSAGE"
            2 -> "BAD_MESSAGE_TYPE"
            3 -> "INCORRECT_MESSAGE"
            4 -> "BAD_MESSAGE_DATA"
            100 -> "BAD_VERSION"
            101 -> "BAD_RANDOM"
            102 -> "BAD_HANDSHAKE_CIPHER"
            103 -> "BAD_NEXT_PROTOCOL"
            104 -> "BAD_PUBLIC_KEY"
            200 -> "INTERNAL_ERROR"
            else -> "ALERT_$code"
        }
        if (desc.isNotBlank()) "$name: $desc" else name
    }.getOrDefault("Unknown UKEY2 alert")

    /** Matches NearDrop/Nearby Connections 4-digit visual confirmation token derivation (`abs(hash) % 10000`). */
    fun toFourDigitPin(authString: ByteArray): String {
        var acc = 0L
        var mult = 1L
        val mod = 9973L
        for (b in authString) {
            val signed = b.toLong()
            acc = (acc + signed * mult) % mod
            mult = (mult * 31L) % mod
        }
        val positive = kotlin.math.abs(acc) % 10000L
        return positive.toString().padStart(4, '0')
    }

    fun generateP256KeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        return kpg.generateKeyPair()
    }

    private fun encodeGenericPublicKey(key: ECPublicKey): ByteArray = ProtobufWriter.write {
        writeEnum(1, 1) // EC_P256
        writeMessage(2) {
            writeBytes(1, toSignedTwoComplement33(key.w.affineX))
            writeBytes(2, toSignedTwoComplement33(key.w.affineY))
        }
    }

    private fun decodeGenericPublicKey(bytes: ByteArray): PublicKey {
        val outer = ProtobufReader(bytes).readFieldMap()
        val ecMap = outer[2]?.firstOrNull()?.asMessage()?.readFieldMap()
            ?: error("Missing EC_P256 public key fields")
        val x = BigInteger(ecMap[1]?.firstOrNull()?.bytesValue ?: error("Missing EC x"))
        val y = BigInteger(ecMap[2]?.firstOrNull()?.bytesValue ?: error("Missing EC y"))
        val params = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(ECParameterSpec::class.java)
        val spec = ECPublicKeySpec(ECPoint(x, y), params)
        return KeyFactory.getInstance("EC").generatePublic(spec)
    }

    private fun toSignedTwoComplement33(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size >= 33) raw else ByteArray(33 - raw.size) + raw
    }

    fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val input = t + info + byteArrayOf(counter.toByte())
            t = hmacSha256(prk, input)
            val copyLen = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, copyLen)
            offset += copyLen
            counter++
        }
        return result
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun sha256Hex(data: ByteArray): String = sha256(data).joinToString("") { "%02x".format(it) }

    internal fun encodeGcmMetadataD2D(): ByteArray = ProtobufWriter.write {
        writeEnum(1, GCM_TYPE_DEVICE_TO_DEVICE_MESSAGE)
        writeInt32(2, 1) // version = 1
    }

    internal const val SCHEME_SIG_HMAC_SHA256 = SIG_SCHEME_HMAC_SHA256
    internal const val SCHEME_ENC_AES_256_CBC = ENC_SCHEME_AES_256_CBC
}

/**
 * Stateful Encrypt-then-MAC frame cipher using `SecureMessage` (`securemessage.proto`)
 * wrapping `DeviceToDeviceMessage` (`device_to_device_messages.proto`).
 */
class SecureMessageCipher(
    private val encryptKey: ByteArray,
    private val decryptKey: ByteArray,
    private val encryptMacKey: ByteArray,
    private val decryptMacKey: ByteArray,
) {
    private val random = SecureRandom()
    private val gcmMetadata = Ukey2Crypto.encodeGcmMetadataD2D()
    private var txSeq = 0
    private var rxSeq = 0

    @Synchronized
    fun encrypt(plaintext: ByteArray): ByteArray {
        txSeq++
        val d2dMessage = ProtobufWriter.write {
            writeBytes(1, plaintext, writeDefault = true)
            writeInt32(2, txSeq)
        }
        val iv = ByteArray(16).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encryptKey, "AES"), IvParameterSpec(iv))
        val ciphertext = cipher.doFinal(d2dMessage)

        val headerAndBody = ProtobufWriter.write {
            writeMessage(1) { // Header
                writeEnum(1, Ukey2Crypto.SCHEME_SIG_HMAC_SHA256)
                writeEnum(2, Ukey2Crypto.SCHEME_ENC_AES_256_CBC)
                writeBytes(5, iv)
                writeBytes(6, gcmMetadata)
            }
            writeBytes(2, ciphertext)
        }
        val tag = Ukey2Crypto.hmacSha256(encryptMacKey, headerAndBody)
        return ProtobufWriter.write {
            writeBytes(1, headerAndBody)
            writeBytes(2, tag)
        }
    }

    @Synchronized
    fun decrypt(secureMessageBytes: ByteArray): ByteArray {
        val outer = ProtobufReader(secureMessageBytes).readFieldMap()
        val headerAndBody = outer[1]?.firstOrNull()?.bytesValue ?: error("Missing SecureMessage header_and_body")
        val tag = outer[2]?.firstOrNull()?.bytesValue ?: error("Missing SecureMessage signature")
        val expectedTag = Ukey2Crypto.hmacSha256(decryptMacKey, headerAndBody)
        require(MessageDigest.isEqual(tag, expectedTag)) { "SecureMessage HMAC verification failed" }

        val inner = ProtobufReader(headerAndBody).readFieldMap()
        val header = inner[1]?.firstOrNull()?.asMessage()?.readFieldMap() ?: error("Missing SecureMessage header")
        val iv = header[5]?.firstOrNull()?.bytesValue ?: error("Missing SecureMessage IV")
        val ciphertext = inner[2]?.firstOrNull()?.bytesValue ?: error("Missing SecureMessage body")

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(decryptKey, "AES"), IvParameterSpec(iv))
        val d2dBytes = cipher.doFinal(ciphertext)

        val d2d = ProtobufReader(d2dBytes).readFieldMap()
        val seq = d2d[2]?.firstOrNull()?.asInt() ?: error("Missing DeviceToDeviceMessage sequence_number")
        require(seq == rxSeq + 1) { "Unexpected DeviceToDeviceMessage sequence_number: got $seq, expected ${rxSeq + 1}" }
        rxSeq = seq
        return d2d[1]?.firstOrNull()?.bytesValue ?: ByteArray(0)
    }
}

/**
 * 4-byte big-endian length-prefixed framing used over TCP sockets in Quick Share.
 */
object LengthPrefixedFrameIo {
    const val MAX_FRAME_BYTES = 8 * 1024 * 1024 // 8 MB safety ceiling

    fun writeFrame(output: OutputStream, payload: ByteArray) {
        val dos = DataOutputStream(output)
        dos.writeInt(payload.size)
        dos.write(payload)
        dos.flush()
    }

    fun readFrame(input: InputStream): ByteArray {
        val dis = DataInputStream(input)
        val length = dis.readInt()
        require(length in 1..MAX_FRAME_BYTES) { "Invalid frame length: $length" }
        val buf = ByteArray(length)
        dis.readFully(buf)
        return buf
    }

    fun intToBigEndian(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
}
