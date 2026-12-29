package com.quickdrop.service

import android.content.Context
import android.net.Uri
import android.util.Log
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.LengthPrefixedFrameIo
import com.quickdrop.protocol.NearbyEndpoint
import com.quickdrop.protocol.OsType
import com.quickdrop.protocol.QuickShareFrames
import com.quickdrop.protocol.ShareFileMeta
import com.quickdrop.protocol.ShareTextMeta
import com.quickdrop.protocol.Ukey2Crypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * Outbound Wi-Fi LAN Quick Share client executing the full protocol flow:
 * TCP connect -> ConnectionRequest -> UKEY2 -> PairedKey -> Introduction -> PayloadTransfer.
 */
class LanTransferClient(
    private val context: Context,
    private val storageManager: FileStorageManager,
) {
    private val random = SecureRandom()

    suspend fun send(
        target: NearbyEndpoint,
        senderDeviceName: String,
        items: List<SelectedShareItem>,
        onAwaitingAcceptance: (pinCode: String, stage: SendHandshakeStage) -> Unit = { _, _ -> },
        onProgress: (TransferUiState.Transferring) -> Unit,
    ): Result<TransferUiState.Completed> = withContext(Dispatchers.IO) {
        runCatching {
            require(items.isNotEmpty()) { "No items selected" }
            require(target.port > 0) { "Target endpoint has no TCP port (try same Wi-Fi LAN or QR)" }
            QuickDropTransferController.resetCancel()

            Log.i(TAG, "Connecting to ${target.displayName} (${target.host}:${target.port}) items=${items.size}")
            Socket().use { socket ->
                socket.connect(InetSocketAddress(target.host, target.port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = IO_TIMEOUT_MS
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                val output = socket.getOutputStream()

                // 1. Send ConnectionRequest
                val endpointId = EndpointInfoCodec.generateEndpointId()
                LengthPrefixedFrameIo.writeFrame(
                    output,
                    QuickShareFrames.encodeConnectionRequest(
                        endpointId = endpointId,
                        endpointName = senderDeviceName,
                        deviceType = DeviceType.PHONE,
                    )
                )
                output.flush()
                Log.i(TAG, "Sent ConnectionRequest (endpointId=$endpointId, name=$senderDeviceName)")

                // 2. UKEY2 handshake (ClientInit -> ServerInit -> ClientFinish)
                val handshake = Ukey2Crypto.HandshakeSession(isClient = true)
                LengthPrefixedFrameIo.writeFrame(output, handshake.createClientInit())
                output.flush()
                val serverInit = LengthPrefixedFrameIo.readFrame(input)
                val (clientFinish, sessionKeys) = handshake.handleServerInitAndCreateClientFinish(serverInit)
                LengthPrefixedFrameIo.writeFrame(output, clientFinish)
                output.flush()
                Log.i(TAG, "UKEY2 complete (PIN=${sessionKeys.authPin4Digits})")

                // 3. Read server's plaintext ConnectionResponse and send client's ConnectionResponse (Samsung compatible)
                val connRespRaw = LengthPrefixedFrameIo.readFrame(input)
                val connResp = QuickShareFrames.decodeConnectionResponse(connRespRaw)
                Log.i(
                    TAG,
                    "Peer ConnectionResponse: accepted=${connResp?.accepted}, os=${connResp?.osType}, " +
                        "multiplex=${connResp?.multiplexSocketBitmask}, safeDisconnect=${connResp?.safeToDisconnectVersion}"
                )
                if (connResp != null && !connResp.accepted) {
                    error("Connection rejected by ${target.displayName}")
                }
                LengthPrefixedFrameIo.writeFrame(
                    output,
                    QuickShareFrames.encodeConnectionResponse(
                        accepted = true,
                        osType = OsType.ANDROID,
                        multiplexSocketBitmask = QuickShareFrames.MULTIPLEX_SOCKET_BITMASK_NONE,
                        safeToDisconnectVersion = QuickShareFrames.SAFE_TO_DISCONNECT_VERSION,
                    )
                )
                output.flush()
                Log.i(TAG, "Sent client ConnectionResponse")

                val cipher = sessionKeys.createCipher()
                fun nextPayloadId(): Long = (random.nextLong() and Long.MAX_VALUE).let { if (it == 0L) 1L else it }
                fun sendBytesPayload(payloadId: Long, data: ByteArray, label: String) {
                    QuickShareFrames.encodeBytesPayloadFrames(payloadId, data).forEach { frame ->
                        LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(frame))
                    }
                    output.flush()
                    Log.i(TAG, "Sent $label (payloadId=$payloadId, size=${data.size})")
                }

                // 4. Exchange PairedKeyEncryption & PairedKeyResult with wall-clock deadline (so KEEP_ALIVE can't loop forever)
                val pendingBytes = mutableMapOf<Long, ByteArrayOutputStream>()
                var gotPeerPairedKeyEnc = false
                var peerPkeSummary: String? = null
                var gotPeerPairedKeyResult = false
                var peerPairedKeyStatus: Int? = null
                var sentPairedKeyResult = false
                var lastOuterType: Int? = null
                var lastShareType: Int? = null
                var keepAlivesAcked = 0

                fun diagSummary(): String =
                    "os=${connResp?.osType}, enc=$gotPeerPairedKeyEnc($peerPkeSummary), " +
                        "res=$gotPeerPairedKeyResult/$peerPairedKeyStatus, " +
                        "outer=$lastOuterType, share=$lastShareType, ka=$keepAlivesAcked"

                suspend fun readNextShareFrame(deadlineMs: Long, phaseLabel: String): Pair<Int, ByteArray> {
                    while (true) {
                        if (QuickDropTransferController.cancelFlag.get()) {
                            error("Transfer cancelled")
                        }
                        val remainingMs = deadlineMs - System.currentTimeMillis()
                        if (remainingMs <= 0L) {
                            error("Timed out during $phaseLabel with ${target.displayName} (${diagSummary()})")
                        }
                        socket.soTimeout = remainingMs.coerceIn(1_000L, IO_TIMEOUT_MS.toLong()).toInt()
                        val rawFrame = try {
                            LengthPrefixedFrameIo.readFrame(input)
                        } catch (e: Exception) {
                            error("Read failed during $phaseLabel: ${e.javaClass.simpleName}: ${e.message} (${diagSummary()})")
                        }
                        val plain = cipher.decrypt(rawFrame)
                        if (QuickShareFrames.isKeepAliveRequest(plain)) {
                            LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(QuickShareFrames.encodeKeepAlive(true)))
                            output.flush()
                            keepAlivesAcked++
                            Log.d(TAG, "Acked KEEP_ALIVE during $phaseLabel")
                            continue
                        }
                        val outerType = QuickShareFrames.decodeFrameType(plain)
                        lastOuterType = outerType
                        if (outerType == QuickShareFrames.FRAME_DISCONNECTION) {
                            val disc = QuickShareFrames.decodeDisconnection(plain)
                            if (disc?.requestSafeToDisconnect == true) {
                                runCatching {
                                    LengthPrefixedFrameIo.writeFrame(
                                        output,
                                        cipher.encrypt(
                                            QuickShareFrames.encodeDisconnection(
                                                requestSafeToDisconnect = false,
                                                ackSafeToDisconnect = true,
                                            )
                                        )
                                    )
                                    output.flush()
                                }
                            }
                            error(
                                "Disconnected by ${target.displayName} during $phaseLabel " +
                                    "(reqSafe=${disc?.requestSafeToDisconnect}, ${diagSummary()})"
                            )
                        }
                        if (outerType == QuickShareFrames.FRAME_KEEP_ALIVE) {
                            continue
                        }
                        val chunk = QuickShareFrames.decodePayloadTransferFrame(plain)
                        if (chunk != null && chunk.payloadType == QuickShareFrames.PAYLOAD_TYPE_BYTES) {
                            val buf = pendingBytes.getOrPut(chunk.payloadId) { ByteArrayOutputStream() }
                            if (chunk.body.isNotEmpty()) {
                                if (buf.size() + chunk.body.size > MAX_CONTROL_PAYLOAD_BYTES) {
                                    pendingBytes.remove(chunk.payloadId)
                                    error("Control payload exceeded limit from ${target.displayName}")
                                }
                                buf.write(chunk.body)
                            }
                            if (chunk.isLastChunk) {
                                val fullFrame = pendingBytes.remove(chunk.payloadId)?.toByteArray() ?: continue
                                val shareType = QuickShareFrames.decodeShareFrameType(fullFrame)
                                lastShareType = shareType
                                if (shareType == null) {
                                    Log.w(TAG, "Ignoring undecodable BYTES payload (size=${fullFrame.size}) during $phaseLabel")
                                    continue
                                }
                                return shareType to fullFrame
                            }
                        } else {
                            Log.d(TAG, "Ignoring outer frame type=$outerType during $phaseLabel")
                        }
                    }
                }

                onAwaitingAcceptance(sessionKeys.authPin4Digits, SendHandshakeStage.EXCHANGING_KEYS)

                sendBytesPayload(nextPayloadId(), QuickShareFrames.encodePairedKeyEncryption(), "PairedKeyEncryption")

                val pairedKeyDeadlineMs = System.currentTimeMillis() + PAIRED_KEY_TIMEOUT_MS
                while (!gotPeerPairedKeyEnc || !gotPeerPairedKeyResult) {
                    val (shareType, fullFrame) = readNextShareFrame(pairedKeyDeadlineMs, "PairedKey exchange")
                    when (shareType) {
                        QuickShareFrames.SHARE_FRAME_PAIRED_KEY_ENCRYPTION -> {
                            peerPkeSummary = QuickShareFrames.decodePairedKeyEncryptionSummary(fullFrame)
                            val sizes = QuickShareFrames.decodePairedKeyEncryptionSizes(fullFrame)
                            Log.i(TAG, "Received peer PairedKeyEncryption (pke=$peerPkeSummary, field1=${sizes?.first}, field2=${sizes?.second})")
                            gotPeerPairedKeyEnc = true
                            if (!sentPairedKeyResult) {
                                sendBytesPayload(nextPayloadId(), QuickShareFrames.encodePairedKeyResult(), "PairedKeyResult(UNABLE)")
                                sentPairedKeyResult = true
                            }
                        }
                        QuickShareFrames.SHARE_FRAME_PAIRED_KEY_RESULT -> {
                            val status = QuickShareFrames.decodePairedKeyResultStatus(fullFrame)
                            peerPairedKeyStatus = status
                            Log.i(TAG, "Received peer PairedKeyResult (status=$status)")
                            gotPeerPairedKeyResult = true
                            if (!sentPairedKeyResult) {
                                sendBytesPayload(nextPayloadId(), QuickShareFrames.encodePairedKeyResult(), "PairedKeyResult(UNABLE)")
                                sentPairedKeyResult = true
                            }
                        }
                        QuickShareFrames.SHARE_FRAME_CANCEL -> error("Cancelled by ${target.displayName} (${diagSummary()})")
                        else -> Log.w(TAG, "Unexpected share frame type=$shareType during PairedKey exchange")
                    }
                }

                // 5. Build & send IntroductionFrame preserving folder hierarchy
                val fileEntries = mutableListOf<Pair<ShareFileMeta, SelectedShareItem>>()
                val textEntries = mutableListOf<Pair<ShareTextMeta, SelectedShareItem>>()
                items.forEach { item ->
                    val payloadId = nextPayloadId()
                    if (item.isTextOrUrl) {
                        textEntries.add(
                            ShareTextMeta(
                                payloadId = payloadId,
                                title = item.displayName,
                                textContent = item.textContent.orEmpty(),
                                isUrl = item.isUrl,
                            ) to item
                        )
                    } else {
                        fileEntries.add(
                            ShareFileMeta(
                                payloadId = payloadId,
                                name = item.displayName,
                                sizeBytes = item.sizeBytes,
                                mimeType = item.mimeType,
                                parentFolder = item.parentFolder,
                            ) to item
                        )
                    }
                }

                val introBytes = QuickShareFrames.encodeIntroductionFrame(
                    files = fileEntries.map { it.first },
                    texts = textEntries.map { it.first },
                )
                sendBytesPayload(nextPayloadId(), introBytes, "IntroductionFrame(files=${fileEntries.size}, texts=${textEntries.size})")

                // Only switch UI to "Waiting…" once IntroductionFrame has actually been sent to the receiver
                onAwaitingAcceptance(sessionKeys.authPin4Digits, SendHandshakeStage.WAITING_ACCEPT)

                // 5b. Wait for receiver's Quick Share ACCEPT/REJECT response with wall-clock deadline
                var acceptedByPeer = false
                val offerDeadlineMs = System.currentTimeMillis() + OFFER_RESPONSE_TIMEOUT_MS
                while (!acceptedByPeer) {
                    val (shareType, fullFrame) = readNextShareFrame(offerDeadlineMs, "waiting for accept")
                    when (shareType) {
                        QuickShareFrames.SHARE_FRAME_RESPONSE -> {
                            val respStatus = QuickShareFrames.decodeConnectionResponseShare(fullFrame)
                            Log.i(TAG, "Received peer SHARE_FRAME_RESPONSE (status=$respStatus)")
                            when (respStatus) {
                                QuickShareFrames.INTRO_STATUS_ACCEPT -> acceptedByPeer = true
                                QuickShareFrames.INTRO_STATUS_REJECT -> error("Transfer declined by ${target.displayName}")
                                QuickShareFrames.INTRO_STATUS_NOT_ENOUGH_SPACE -> error("Not enough storage space on ${target.displayName}")
                                else -> error("Unexpected response ($respStatus) from ${target.displayName}")
                            }
                        }
                        QuickShareFrames.SHARE_FRAME_CANCEL -> error("Transfer cancelled by ${target.displayName}")
                        else -> Log.w(TAG, "Unexpected share frame type=$shareType while waiting for accept")
                    }
                }
                socket.soTimeout = IO_TIMEOUT_MS

                // 6. Stream payloads with speed & ETA calculation
                val totalBytes = fileEntries.sumOf { it.first.sizeBytes } +
                    textEntries.sumOf { it.first.textContent.toByteArray(StandardCharsets.UTF_8).size.toLong() }
                var completedBytes = 0L
                val startTimeMs = System.currentTimeMillis()
                val completedRefs = mutableListOf<CompletedFileRef>()
                var filesDone = 0
                val totalCount = fileEntries.size + textEntries.size

                val firstItemName = fileEntries.firstOrNull()?.first?.name
                    ?: textEntries.firstOrNull()?.first?.title.orEmpty()
                onProgress(
                    TransferUiState.Transferring(
                        direction = TransferDirection.SENDING,
                        peerName = target.displayName,
                        peerDeviceType = target.deviceType,
                        currentFileName = firstItemName,
                        completedBytes = 0L,
                        totalBytes = totalBytes,
                        bytesPerSecond = 0L,
                        etaSeconds = 0L,
                        filesCompleted = 0,
                        totalFiles = totalCount,
                        peerEndpointId = target.endpointId,
                        peerHost = target.host,
                        peerPort = target.port,
                    )
                )

                val buffer = ByteArray(CHUNK_SIZE_BYTES)
                var lastProgressMs = 0L
                for ((meta, item) in fileEntries) {
                    val uri = item.uri ?: continue
                    val inputStream = storageManager.openInputStream(uri)
                        ?: error("Cannot open ${item.displayName}")
                    inputStream.use { stream ->
                        var offset = 0L
                        while (true) {
                            if (QuickDropTransferController.cancelFlag.get()) {
                                error("Transfer cancelled")
                            }
                            val read = stream.read(buffer)
                            if (read <= 0) {
                                val endFrame = QuickShareFrames.encodePayloadTransferFrame(
                                    payloadId = meta.payloadId,
                                    payloadType = QuickShareFrames.PAYLOAD_TYPE_FILE,
                                    totalSize = meta.sizeBytes,
                                    offset = offset,
                                    chunkBody = ByteArray(0),
                                    isLastChunk = true,
                                    fileName = meta.name,
                                    parentFolder = meta.parentFolder,
                                )
                                LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(endFrame))
                                val elapsedSec = ((System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)) / 1000.0
                                val bps = (completedBytes / elapsedSec).toLong()
                                val eta = if (bps > 0) ((totalBytes - completedBytes).coerceAtLeast(0L) / bps) else 0L
                                onProgress(
                                    TransferUiState.Transferring(
                                        direction = TransferDirection.SENDING,
                                        peerName = target.displayName,
                                        peerDeviceType = target.deviceType,
                                        currentFileName = meta.name,
                                        completedBytes = completedBytes,
                                        totalBytes = totalBytes,
                                        bytesPerSecond = bps,
                                        etaSeconds = eta,
                                        filesCompleted = filesDone + 1,
                                        totalFiles = totalCount,
                                        peerEndpointId = target.endpointId,
                                        peerHost = target.host,
                                        peerPort = target.port,
                                    )
                                )
                                lastProgressMs = System.currentTimeMillis()
                                break
                            }
                            val body = if (read == buffer.size) buffer else buffer.copyOf(read)
                            val chunkFrame = QuickShareFrames.encodePayloadTransferFrame(
                                payloadId = meta.payloadId,
                                payloadType = QuickShareFrames.PAYLOAD_TYPE_FILE,
                                totalSize = meta.sizeBytes,
                                offset = offset,
                                chunkBody = body,
                                isLastChunk = false,
                                fileName = meta.name,
                                parentFolder = meta.parentFolder,
                            )
                            LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(chunkFrame))
                            offset += read
                            completedBytes += read

                            val nowMs = System.currentTimeMillis()
                            if (lastProgressMs == 0L || (nowMs - lastProgressMs) >= PROGRESS_UI_THROTTLE_MS) {
                                lastProgressMs = nowMs
                                val elapsedSec = ((nowMs - startTimeMs).coerceAtLeast(1L)) / 1000.0
                                val bps = (completedBytes / elapsedSec).toLong()
                                val eta = if (bps > 0) ((totalBytes - completedBytes).coerceAtLeast(0L) / bps) else 0L
                                onProgress(
                                    TransferUiState.Transferring(
                                        direction = TransferDirection.SENDING,
                                        peerName = target.displayName,
                                        peerDeviceType = target.deviceType,
                                        currentFileName = meta.name,
                                        completedBytes = completedBytes,
                                        totalBytes = totalBytes,
                                        bytesPerSecond = bps,
                                        etaSeconds = eta,
                                        filesCompleted = filesDone,
                                        totalFiles = totalCount,
                                        peerEndpointId = target.endpointId,
                                        peerHost = target.host,
                                        peerPort = target.port,
                                    )
                                )
                            }
                        }
                    }
                    filesDone++
                    completedRefs.add(
                        CompletedFileRef(
                            name = meta.name,
                            uri = uri,
                            mimeType = meta.mimeType,
                            sizeBytes = meta.sizeBytes,
                            sha256Hex = "",
                        )
                    )
                }

                for ((meta, item) in textEntries) {
                    val bytes = meta.textContent.toByteArray(StandardCharsets.UTF_8)
                    sendBytesPayload(meta.payloadId, bytes, "TextPayload")
                    completedBytes += bytes.size
                    filesDone++
                    completedRefs.add(
                        CompletedFileRef(
                            name = item.displayName,
                            uri = Uri.EMPTY,
                            mimeType = "text/plain",
                            sizeBytes = bytes.size.toLong(),
                            sha256Hex = Ukey2Crypto.sha256Hex(bytes),
                        )
                    )
                }

                // Safe disconnect handshake (required by One UI 7+ and modern Quick Share receivers)
                runCatching {
                    LengthPrefixedFrameIo.writeFrame(
                        output,
                        cipher.encrypt(
                            QuickShareFrames.encodeDisconnection(
                                requestSafeToDisconnect = true,
                                ackSafeToDisconnect = false,
                            )
                        )
                    )
                    output.flush()
                    socket.soTimeout = SAFE_DISCONNECT_WAIT_MS
                    val drainDeadline = System.currentTimeMillis() + SAFE_DISCONNECT_WAIT_MS
                    while (System.currentTimeMillis() < drainDeadline) {
                        val plain = cipher.decrypt(LengthPrefixedFrameIo.readFrame(input))
                        val outer = QuickShareFrames.decodeFrameType(plain)
                        if (outer == QuickShareFrames.FRAME_DISCONNECTION) break
                    }
                }

                TransferUiState.Completed(
                    direction = TransferDirection.SENDING,
                    peerName = target.displayName,
                    files = completedRefs,
                    totalBytes = totalBytes,
                )
            }
        }
    }

    companion object {
        private const val TAG = "QuickDropProto"
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val PAIRED_KEY_TIMEOUT_MS = 15_000L
        private const val OFFER_RESPONSE_TIMEOUT_MS = 60_000L
        private const val IO_TIMEOUT_MS = 30_000
        private const val SAFE_DISCONNECT_WAIT_MS = 2_000
        private const val CHUNK_SIZE_BYTES = 64 * 1024
        private const val MAX_CONTROL_PAYLOAD_BYTES = 1 * 1024 * 1024
        private const val PROGRESS_UI_THROTTLE_MS = 120L
    }
}
