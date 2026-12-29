package com.quickdrop.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.quickdrop.discovery.BleNearbyManager
import com.quickdrop.discovery.NsdDiscoveryManager
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.LengthPrefixedFrameIo
import com.quickdrop.protocol.OsType
import com.quickdrop.protocol.QuickShareFrames
import com.quickdrop.protocol.ShareFileMeta
import com.quickdrop.protocol.TransferOffer
import com.quickdrop.protocol.Ukey2Crypto
import com.quickdrop.protocol.VisibilityMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

/**
 * Background `connectedDevice` foreground service hosting the Quick Share TCP listener,
 * mDNS advertisement (`_FC9F5ED42C8A._tcp.`), BLE wake-up advertising, and transfer notifications.
 */
class QuickDropForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: QuickDropPreferences
    private lateinit var storage: FileStorageManager
    private lateinit var nsdManager: NsdDiscoveryManager
    private lateinit var bleManager: BleNearbyManager

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var expiryJob: Job? = null
    private val endpointId = EndpointInfoCodec.generateEndpointId()

    override fun onCreate() {
        super.onCreate()
        prefs = QuickDropPreferences(this)
        storage = FileStorageManager(this)
        nsdManager = NsdDiscoveryManager(this)
        bleManager = BleNearbyManager(this)
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ACCEPT -> {
                QuickDropTransferController.respondToIncoming(true)
                return START_NOT_STICKY
            }
            ACTION_REJECT -> {
                QuickDropTransferController.respondToIncoming(false)
                cancelTransferNotification()
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                QuickDropTransferController.requestCancel()
                cancelTransferNotification()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopListening()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_ADVERTISING -> {
                refreshAdvertisingIfRunning()
                return START_STICKY
            }
        }

        val notif = buildServiceNotification(
            title = intent?.getStringExtra(EXTRA_TITLE) ?: "QuickDrop",
            text = intent?.getStringExtra(EXTRA_STATUS) ?: "Ready to receive",
        )
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_SERVICE_ID, notif, serviceType)
        }.onFailure {
            Log.w(TAG, "Unable to enter foreground", it)
            stopSelf()
            return START_NOT_STICKY
        }

        startListeningIfNeeded()
        return START_STICKY
    }

    private fun startListeningIfNeeded() {
        if (serverJob?.isActive == true) {
            ensureAdvertisingAlive()
            return
        }
        serverJob = serviceScope.launch {
            val settings = prefs.settingsFlow.first()
            if (!settings.isCurrentlyVisible) {
                stopSelf()
                return@launch
            }
            runCatching {
                val ss = ServerSocket(0)
                serverSocket = ss
                lastListeningPort = ss.localPort
                activeEndpointId = endpointId
                nsdManager.startAdvertising(
                    endpointId = endpointId,
                    displayName = settings.deviceName,
                    port = ss.localPort,
                    deviceType = DeviceType.PHONE,
                    visible = true,
                )
                bleManager.startWakeupAdvertising(
                    endpointId = endpointId,
                    displayName = settings.deviceName,
                    deviceType = DeviceType.PHONE,
                    visible = true,
                )
                scheduleExpiryCheck(settings)

                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    launch { handleIncomingClient(client) }
                }
            }.onFailure {
                if (isActive) Log.w(TAG, "TCP listener stopped", it)
            }
        }
    }

    private fun scheduleExpiryCheck(settings: UserSettings) {
        expiryJob?.cancel()
        if (settings.visibilityMode != VisibilityMode.EVERYONE_10_MIN) return
        val remaining = settings.temporaryVisibleUntilEpochMs - System.currentTimeMillis()
        if (remaining > 0L) {
            expiryJob = serviceScope.launch {
                delay(remaining)
                prefs.setVisibilityMode(VisibilityMode.HIDDEN)
                stopListening()
                stopSelf()
            }
        }
    }

    private suspend fun handleIncomingClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 60_000
                sock.tcpNoDelay = true
                val input = sock.getInputStream()
                val output = sock.getOutputStream()

                // 1. Read ConnectionRequest
                val reqBytes = LengthPrefixedFrameIo.readFrame(input)
                val senderInfo = extractSenderInfo(reqBytes)
                val senderName = senderInfo.name
                val senderDeviceType = senderInfo.deviceType
                val stackLabel = if (senderInfo.isSamsung) "Samsung Quick Share" else "Google Quick Share"
                Log.i("QuickDropProto", "Inbound ConnectionRequest from $senderName ($senderDeviceType, stack=$stackLabel)")

                // 2. UKEY2 handshake (Server side)
                val handshake = Ukey2Crypto.HandshakeSession(isClient = false)
                val clientInit = LengthPrefixedFrameIo.readFrame(input)
                val serverInit = handshake.handleClientInitAndCreateServerInit(clientInit)
                LengthPrefixedFrameIo.writeFrame(output, serverInit)
                output.flush()
                val clientFinish = LengthPrefixedFrameIo.readFrame(input)
                val sessionKeys = handshake.handleClientFinish(clientFinish)
                Log.i("QuickDropProto", "Inbound UKEY2 complete (PIN=${sessionKeys.authPin4Digits})")

                // 3. Respond with dual Samsung-compatible + Google Quick Share (Pixel, Vivo, Oppo, Xiaomi)
                // ConnectionResponseFrame, then read client's ConnectionResponseFrame.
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
                val clientConnRespRaw = LengthPrefixedFrameIo.readFrame(input)
                val clientConnResp = QuickShareFrames.decodeConnectionResponse(clientConnRespRaw)
                val pendingFirstEncryptedFrame: ByteArray? = if (clientConnResp != null) {
                    Log.i(
                        "QuickDropProto",
                        "Inbound client ConnectionResponse ($stackLabel): accepted=${clientConnResp.accepted}, " +
                            "os=${clientConnResp.osType}, multiplex=${clientConnResp.multiplexSocketBitmask}, " +
                            "safeDisconnect=${clientConnResp.safeToDisconnectVersion}"
                    )
                    if (!clientConnResp.accepted) {
                        error("Connection rejected by $senderName")
                    }
                    null
                } else {
                    // Some Google Quick Share peers proceed straight to encrypted frames without echoing ConnectionResponse.
                    Log.i("QuickDropProto", "No plaintext ConnectionResponse from $senderName ($stackLabel); treating frame as encrypted")
                    clientConnRespRaw
                }

                val cipher = sessionKeys.createCipher()
                val idRandom = SecureRandom()
                fun nextPayloadId(): Long = (idRandom.nextLong() and Long.MAX_VALUE).let { if (it == 0L) 1L else it }
                fun sendBytesPayload(data: ByteArray) {
                    QuickShareFrames.encodeBytesPayloadFrames(nextPayloadId(), data).forEach { frame ->
                        LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(frame))
                    }
                    output.flush()
                }

                // 4. Exchange PairedKeyEncryption / PairedKeyResult wrapped in PayloadTransferFrame(BYTES) until IntroductionFrame arrives.
                // Always ensure both frames are sent before responding to IntroductionFrame for Samsung & Google Quick Share.
                var intro: QuickShareFrames.DecodedIntroduction? = null
                var sentPairedKeyEncryption = false
                var sentPairedKeyResult = false
                sendBytesPayload(QuickShareFrames.encodePairedKeyEncryption())
                sentPairedKeyEncryption = true

                var queuedEncryptedFrame: ByteArray? = pendingFirstEncryptedFrame
                val pendingBytes = mutableMapOf<Long, ByteArrayOutputStream>()
                val handshakeDeadlineMs = System.currentTimeMillis() + 30_000L
                while (intro == null) {
                    val remaining = handshakeDeadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        error("Timed out waiting for IntroductionFrame from $senderName")
                    }
                    sock.soTimeout = remaining.coerceIn(1_000L, 30_000L).toInt()
                    val rawFrame = queuedEncryptedFrame ?: LengthPrefixedFrameIo.readFrame(input)
                    queuedEncryptedFrame = null
                    val plain = cipher.decrypt(rawFrame)
                    if (QuickShareFrames.isKeepAliveRequest(plain)) {
                        LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(QuickShareFrames.encodeKeepAlive(true)))
                        output.flush()
                        continue
                    }
                    val outerType = QuickShareFrames.decodeFrameType(plain)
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
                        error("Sender $senderName disconnected before IntroductionFrame")
                    }
                    if (outerType == QuickShareFrames.FRAME_KEEP_ALIVE ||
                        outerType == QuickShareFrames.FRAME_BANDWIDTH_UPGRADE
                    ) {
                        continue
                    }
                    val chunk = QuickShareFrames.decodePayloadTransferFrame(plain)
                    if (chunk != null && chunk.payloadType == QuickShareFrames.PAYLOAD_TYPE_BYTES) {
                        val buf = pendingBytes.getOrPut(chunk.payloadId) { ByteArrayOutputStream() }
                        if (chunk.body.isNotEmpty()) {
                            if (buf.size() + chunk.body.size > MAX_CONTROL_PAYLOAD_BYTES) {
                                error("Handshake control payload exceeded limit from $senderName")
                            }
                            buf.write(chunk.body)
                        }
                        if (chunk.isLastChunk) {
                            val fullFrame = pendingBytes.remove(chunk.payloadId)?.toByteArray() ?: continue
                            when (QuickShareFrames.decodeShareFrameType(fullFrame)) {
                                QuickShareFrames.SHARE_FRAME_PAIRED_KEY_ENCRYPTION -> {
                                    val summary = QuickShareFrames.decodePairedKeyEncryptionSummary(fullFrame)
                                    val sizes = QuickShareFrames.decodePairedKeyEncryptionSizes(fullFrame)
                                    Log.i("QuickDropProto", "Inbound PairedKeyEncryption ($stackLabel, pke=$summary, field1=${sizes?.first}, field2=${sizes?.second})")
                                    if (!sentPairedKeyEncryption) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyEncryption())
                                        sentPairedKeyEncryption = true
                                    }
                                    if (!sentPairedKeyResult) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyResult())
                                        sentPairedKeyResult = true
                                    }
                                }
                                QuickShareFrames.SHARE_FRAME_PAIRED_KEY_RESULT -> {
                                    val status = QuickShareFrames.decodePairedKeyResultStatus(fullFrame)
                                    Log.i("QuickDropProto", "Inbound PairedKeyResult ($stackLabel, status=$status)")
                                    if (!sentPairedKeyEncryption) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyEncryption())
                                        sentPairedKeyEncryption = true
                                    }
                                    if (!sentPairedKeyResult) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyResult())
                                        sentPairedKeyResult = true
                                    }
                                }
                                QuickShareFrames.SHARE_FRAME_INTRODUCTION -> {
                                    if (!sentPairedKeyEncryption) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyEncryption())
                                        sentPairedKeyEncryption = true
                                    }
                                    if (!sentPairedKeyResult) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyResult())
                                        sentPairedKeyResult = true
                                    }
                                    intro = QuickShareFrames.decodeIntroductionFrame(fullFrame)
                                    Log.i("QuickDropProto", "Inbound IntroductionFrame ($stackLabel, files=${intro?.files?.size}, texts=${intro?.texts?.size})")
                                }
                                QuickShareFrames.SHARE_FRAME_CANCEL -> {
                                    error("Cancelled by $senderName before IntroductionFrame")
                                }
                            }
                        }
                    } else if (outerType == null) {
                        val decoded = QuickShareFrames.decodeIntroductionFrame(plain)
                        if (decoded != null) intro = decoded
                    }
                }
                val finalIntro = intro ?: error("Missing IntroductionFrame")

                val offer = TransferOffer(
                    senderName = senderName,
                    senderDeviceType = senderDeviceType,
                    pinCode = sessionKeys.authPin4Digits,
                    files = finalIntro.files,
                    texts = finalIntro.texts,
                )

                val activeOffer: TransferOffer = offer
                val settings = prefs.settingsFlow.first()
                QuickDropTransferController.resetCancel()

                val frameChannel = Channel<ByteArray>(capacity = FRAME_CHANNEL_CAPACITY)
                val readerJob = serviceScope.launch {
                    runCatching {
                        while (isActive) {
                            val plain = cipher.decrypt(LengthPrefixedFrameIo.readFrame(input))
                            frameChannel.send(plain)
                        }
                    }
                    frameChannel.close()
                }

                try {
                    // 5. Ask user via inline Receive card (foreground) or floating / lock-screen popup
                    // (background / closed from recents / locked), while keeping the socket alive for KeepAlive / Disconnection.
                    QuickDropTransferController.postState(TransferUiState.IncomingRequest(offer))
                    if (!IncomingOfferOverlayBridge.isAppInForeground) {
                        IncomingOfferOverlayBridge.onShowIncomingOffer?.invoke(offer)
                    }

                    val decisionDeferred = QuickDropTransferController.awaitIncomingDecision()
                    var cancelledBySender = false
                    while (!decisionDeferred.isCompleted) {
                        val shouldBreak = select<Boolean> {
                            decisionDeferred.onAwait { false }
                            frameChannel.onReceiveCatching { res ->
                                val plain = res.getOrNull()
                                if (plain == null) {
                                    cancelledBySender = true
                                    true
                                } else if (QuickShareFrames.isKeepAliveRequest(plain)) {
                                    runCatching {
                                        LengthPrefixedFrameIo.writeFrame(
                                            output,
                                            cipher.encrypt(QuickShareFrames.encodeKeepAlive(true))
                                        )
                                        output.flush()
                                    }
                                    false
                                } else if (QuickShareFrames.decodeFrameType(plain) == QuickShareFrames.FRAME_DISCONNECTION) {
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
                                    cancelledBySender = true
                                    true
                                } else {
                                    false
                                }
                            }
                        }
                        if (shouldBreak) break
                    }

                    if (cancelledBySender) {
                        cancelTransferNotification()
                        QuickDropTransferController.postState(
                            TransferUiState.IncomingDeclined(offer, cancelledBySender = true)
                        )
                        return@runCatching
                    }

                    val accepted = decisionDeferred.await()
                    cancelTransferNotification()
                    if (!accepted) {
                        IncomingOfferOverlayBridge.onDismissIncomingOffer?.invoke()
                        runCatching {
                            sendBytesPayload(QuickShareFrames.encodeConnectionResponseShare(false))
                        }
                        QuickDropTransferController.postState(
                            TransferUiState.IncomingDeclined(offer, cancelledBySender = false)
                        )
                        return@runCatching
                    }

                    sendBytesPayload(QuickShareFrames.encodeConnectionResponseShare(true))

                    // 6. Stream PayloadTransfer chunks directly to disk via MediaStore / SAF (constant RAM usage)
                    val fileMap = finalIntro.files.associateBy { it.payloadId }
                    val textMap = finalIntro.texts.associateBy { it.payloadId }
                    val expectedCount = finalIntro.files.size + finalIntro.texts.size
                    val activeFileWriters = mutableMapOf<Long, FileStorageManager.StreamingFileWriter>()
                    val activeFileMetas = mutableMapOf<Long, ShareFileMeta>()
                    val controlBuffers = mutableMapOf<Long, ByteArrayOutputStream>()
                    val totalBytes = offer.totalBytes
                    var receivedBytes = 0L
                    val startMs = System.currentTimeMillis()
                    var lastUiProgressMs = 0L
                    var lastNotifProgressMs = 0L
                    val completedFiles = mutableListOf<CompletedFileRef>()

                    try {
                        while (true) {
                            if (QuickDropTransferController.cancelFlag.get()) {
                                error("Transfer cancelled")
                            }
                            val frameBytes = frameChannel.receiveCatching().getOrNull() ?: break
                            if (QuickShareFrames.isKeepAliveRequest(frameBytes)) {
                                runCatching {
                                    LengthPrefixedFrameIo.writeFrame(output, cipher.encrypt(QuickShareFrames.encodeKeepAlive(true)))
                                    output.flush()
                                }
                                continue
                            }
                            val chunk = QuickShareFrames.decodePayloadTransferFrame(frameBytes)
                            if (chunk == null) {
                                if (QuickShareFrames.decodeFrameType(frameBytes) == QuickShareFrames.FRAME_DISCONNECTION) {
                                    val disc = QuickShareFrames.decodeDisconnection(frameBytes)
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
                                    break
                                }
                                continue
                            }
                            val isKnownText = textMap.containsKey(chunk.payloadId)
                            if (chunk.payloadType == QuickShareFrames.PAYLOAD_TYPE_BYTES && !isKnownText) {
                                val controlBuf = controlBuffers.getOrPut(chunk.payloadId) { ByteArrayOutputStream() }
                                if (chunk.body.isNotEmpty()) {
                                    if (controlBuf.size() + chunk.body.size > MAX_CONTROL_PAYLOAD_BYTES) {
                                        controlBuffers.remove(chunk.payloadId)
                                        error("Control payload exceeded limit from $senderName")
                                    }
                                    controlBuf.write(chunk.body)
                                }
                                if (chunk.isLastChunk) {
                                    val controlBytes = controlBuffers.remove(chunk.payloadId)?.toByteArray()
                                    if (controlBytes != null &&
                                        QuickShareFrames.decodeShareFrameType(controlBytes) == QuickShareFrames.SHARE_FRAME_CANCEL
                                    ) {
                                        error("Transfer cancelled by $senderName")
                                    }
                                }
                                continue
                            }

                            val meta = activeFileMetas.getOrPut(chunk.payloadId) {
                                val textMeta = textMap[chunk.payloadId]
                                fileMap[chunk.payloadId] ?: if (textMeta != null) {
                                    ShareFileMeta(
                                        payloadId = chunk.payloadId,
                                        name = textMeta.title.ifBlank { if (textMeta.isUrl) "shared_link.txt" else "shared_text.txt" }
                                            .let { if (it.endsWith(".txt")) it else "$it.txt" },
                                        sizeBytes = chunk.totalSize,
                                        mimeType = "text/plain",
                                    )
                                } else {
                                    ShareFileMeta(
                                        payloadId = chunk.payloadId,
                                        name = chunk.fileName.ifBlank { "quickdrop_file" },
                                        sizeBytes = chunk.totalSize,
                                        mimeType = "application/octet-stream",
                                        parentFolder = chunk.parentFolder,
                                    )
                                }
                            }
                            val writer = activeFileWriters.getOrPut(chunk.payloadId) {
                                storage.openStreamingWriter(
                                    fileName = meta.name,
                                    mimeType = meta.mimeType,
                                    parentFolder = meta.parentFolder.ifBlank { chunk.parentFolder },
                                    safTreeUriString = settings.saveTreeUri,
                                )
                            }
                            if (chunk.body.isNotEmpty()) {
                                writer.write(chunk.body)
                                receivedBytes += chunk.body.size
                            }

                            val nowMs = System.currentTimeMillis()
                            val shouldEmitUi = chunk.isLastChunk || lastUiProgressMs == 0L || (nowMs - lastUiProgressMs) >= PROGRESS_UI_THROTTLE_MS
                            val shouldEmitNotif = chunk.isLastChunk || lastNotifProgressMs == 0L || (nowMs - lastNotifProgressMs) >= PROGRESS_NOTIF_THROTTLE_MS
                            if (shouldEmitUi || shouldEmitNotif) {
                                val elapsedSec = ((nowMs - startMs).coerceAtLeast(1L)) / 1000.0
                                val bps = (receivedBytes / elapsedSec).toLong()
                                val eta = if (bps > 0) ((totalBytes - receivedBytes).coerceAtLeast(0L) / bps) else 0L
                                val transferState = TransferUiState.Transferring(
                                    direction = TransferDirection.RECEIVING,
                                    peerName = senderName,
                                    peerDeviceType = senderDeviceType,
                                    currentFileName = meta.name,
                                    completedBytes = receivedBytes,
                                    totalBytes = totalBytes.coerceAtLeast(receivedBytes),
                                    bytesPerSecond = bps,
                                    etaSeconds = eta,
                                    filesCompleted = completedFiles.size,
                                    totalFiles = expectedCount.coerceAtLeast(1),
                                    offer = activeOffer,
                                )
                                if (shouldEmitUi) {
                                    lastUiProgressMs = nowMs
                                    QuickDropTransferController.postState(transferState)
                                }
                                if (shouldEmitNotif) {
                                    lastNotifProgressMs = nowMs
                                    showProgressNotification(transferState)
                                }
                            }

                            if (chunk.isLastChunk) {
                                val finishedWriter = activeFileWriters.remove(chunk.payloadId)
                                activeFileMetas.remove(chunk.payloadId)
                                val saved = finishedWriter?.finish() ?: continue
                                completedFiles.add(
                                    CompletedFileRef(
                                        name = meta.name,
                                        uri = saved.uri,
                                        mimeType = meta.mimeType,
                                        sizeBytes = saved.bytesWritten,
                                        sha256Hex = saved.sha256Hex,
                                    )
                                )
                                if (completedFiles.size >= expectedCount && expectedCount > 0) {
                                    // Safe disconnect ACK drain for Samsung One UI 7+/8+ & modern Google Quick Share
                                    runCatching {
                                        val drainDeadlineMs = System.currentTimeMillis() + 2_000L
                                        while (System.currentTimeMillis() < drainDeadlineMs) {
                                            val remainingMs = (drainDeadlineMs - System.currentTimeMillis()).coerceAtLeast(100L)
                                            val postFrame = kotlinx.coroutines.withTimeoutOrNull(remainingMs) {
                                                frameChannel.receiveCatching().getOrNull()
                                            } ?: break
                                            if (QuickShareFrames.isKeepAliveRequest(postFrame)) {
                                                LengthPrefixedFrameIo.writeFrame(
                                                    output,
                                                    cipher.encrypt(QuickShareFrames.encodeKeepAlive(true))
                                                )
                                                output.flush()
                                            } else if (QuickShareFrames.decodeFrameType(postFrame) == QuickShareFrames.FRAME_DISCONNECTION) {
                                                val disc = QuickShareFrames.decodeDisconnection(postFrame)
                                                if (disc?.requestSafeToDisconnect == true) {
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
                                                break
                                            }
                                        }
                                    }
                                    break
                                }
                            }
                        }
                    } finally {
                        activeFileWriters.values.forEach { it.abort() }
                        activeFileWriters.clear()
                        activeFileMetas.clear()
                        controlBuffers.clear()
                    }

                    cancelTransferNotification()
                    QuickDropTransferController.postState(
                        TransferUiState.Completed(
                            direction = TransferDirection.RECEIVING,
                            peerName = senderName,
                            files = completedFiles,
                            totalBytes = receivedBytes,
                            offer = activeOffer,
                        )
                    )
                } finally {
                    readerJob.cancel()
                    frameChannel.close()
                }
            }.onFailure { err ->
                Log.w(TAG, "Incoming transfer error", err)
                cancelTransferNotification()
                val currentOffer = (QuickDropTransferController.state.value as? TransferUiState.IncomingRequest)?.offer
                    ?: (QuickDropTransferController.state.value as? TransferUiState.Transferring)?.offer
                QuickDropTransferController.postState(
                    TransferUiState.Error(
                        reason = err.message ?: "Transfer failed",
                        offer = currentOffer,
                    )
                )
            }
        }
    }

    private data class SenderInfo(
        val name: String,
        val deviceType: DeviceType,
        val rawEndpointInfo: ByteArray?,
        val isSamsung: Boolean = false,
    )

    private fun extractSenderInfo(rawConnectionRequest: ByteArray): SenderInfo =
        runCatching {
            val top = com.quickdrop.protocol.ProtobufReader(rawConnectionRequest).readFieldMap()
            val v1 = com.quickdrop.protocol.ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
            val req = com.quickdrop.protocol.ProtobufReader(v1[2]!!.first().bytesValue).readFieldMap()
            val rawEndpointInfo = req[6]?.firstOrNull()?.bytesValue
            val decoded = rawEndpointInfo?.let { EndpointInfoCodec.decodeRawEndpointInfo(it) }
            val isSamsung = rawEndpointInfo?.let { hasSamsungVendorTlv(it) } == true
            val legacyName = req[2]?.firstOrNull()?.asString()?.takeIf { it.isNotBlank() }
            val name = decoded?.displayName?.takeIf { it.isNotBlank() } ?: legacyName ?: "Nearby device"
            val type = decoded?.deviceType?.takeIf { it != DeviceType.UNKNOWN } ?: DeviceType.PHONE
            SenderInfo(name = name, deviceType = type, rawEndpointInfo = rawEndpointInfo, isSamsung = isSamsung)
        }.getOrDefault(SenderInfo(name = "Nearby device", deviceType = DeviceType.PHONE, rawEndpointInfo = null))

    /** Checks optional TLV records after the display name in `endpoint_info` for vendor ID `1` (Samsung). */
    private fun hasSamsungVendorTlv(raw: ByteArray): Boolean {
        if (raw.size < 18) return false
        val nameLen = raw[17].toInt() and 0xFF
        var pos = 18 + nameLen
        while (pos + 2 <= raw.size) {
            val tlvType = raw[pos].toInt() and 0xFF
            val tlvLen = raw[pos + 1].toInt() and 0xFF
            val valueStart = pos + 2
            val valueEnd = valueStart + tlvLen
            if (valueEnd > raw.size) break
            // NearDrop/Bada spec: TLV type 1 = vendor ID (1 = Samsung)
            if (tlvType == 1 && tlvLen >= 1 && (raw[valueStart].toInt() and 0xFF) == 1) {
                return true
            }
            pos = valueEnd
        }
        return false
    }

    private fun refreshAdvertisingIfRunning() {
        val port = serverSocket?.localPort ?: return
        serviceScope.launch {
            val settings = prefs.settingsFlow.first()
            if (!settings.isCurrentlyVisible) {
                stopListening()
                stopSelf()
                return@launch
            }
            activeEndpointId = endpointId
            nsdManager.startAdvertising(
                endpointId = endpointId,
                displayName = settings.deviceName,
                port = port,
                deviceType = DeviceType.PHONE,
                visible = true,
            )
            bleManager.startWakeupAdvertising(
                endpointId = endpointId,
                displayName = settings.deviceName,
                deviceType = DeviceType.PHONE,
                visible = true,
            )
        }
    }

    private fun ensureAdvertisingAlive() {
        val port = serverSocket?.localPort ?: return
        serviceScope.launch {
            val settings = prefs.settingsFlow.first()
            if (!settings.isCurrentlyVisible) {
                stopListening()
                stopSelf()
                return@launch
            }
            scheduleExpiryCheck(settings)
            if (!bleManager.isWakeupAdvertising.value) {
                bleManager.startWakeupAdvertising(
                    endpointId = endpointId,
                    displayName = settings.deviceName,
                    deviceType = DeviceType.PHONE,
                    visible = true,
                )
            }
            if (!nsdManager.isAdvertising.value) {
                nsdManager.startAdvertising(
                    endpointId = endpointId,
                    displayName = settings.deviceName,
                    port = port,
                    deviceType = DeviceType.PHONE,
                    visible = true,
                )
            }
        }
    }

    private fun stopListening() {
        expiryJob?.cancel()
        serverJob?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        lastListeningPort = 0
        activeEndpointId = null
        nsdManager.stopAdvertising()
        bleManager.stopWakeupAdvertising()
    }

    override fun onDestroy() {
        IncomingOfferOverlayBridge.onDismissIncomingOffer?.invoke()
        stopListening()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "QuickDrop Service", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_TRANSFER, "Incoming Transfers", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun buildServiceNotification(title: String, text: String): Notification {
        val smallIconRes = resources.getIdentifier("ic_stat_quickdrop", "drawable", packageName)
            .takeIf { it != 0 } ?: android.R.drawable.stat_sys_data_bluetooth
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, QuickDropForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(smallIconRes)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun showProgressNotification(state: TransferUiState.Transferring) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val smallIconRes = resources.getIdentifier("ic_stat_quickdrop", "drawable", packageName)
            .takeIf { it != 0 } ?: android.R.drawable.stat_sys_download
        val cancelPi = PendingIntent.getService(
            this,
            12,
            Intent(this, QuickDropForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_TRANSFER)
            .setSmallIcon(smallIconRes)
            .setContentTitle(state.peerName)
            .setContentText(state.currentFileName)
            .setProgress(100, (state.progress * 100).toInt(), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", cancelPi)
            .build()
        nm.notify(NOTIF_TRANSFER_ID, notif)
    }

    private fun cancelTransferNotification() {
        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_TRANSFER_ID)
    }

    companion object {
        private const val TAG = "QuickDropFgService"
        private const val CHANNEL_SERVICE = "quickdrop_service"
        private const val CHANNEL_TRANSFER = "quickdrop_transfer"
        private const val NOTIF_SERVICE_ID = 1001
        private const val NOTIF_TRANSFER_ID = 1002
        private const val FRAME_CHANNEL_CAPACITY = 4
        private const val MAX_CONTROL_PAYLOAD_BYTES = 1 * 1024 * 1024
        private const val PROGRESS_UI_THROTTLE_MS = 120L
        private const val PROGRESS_NOTIF_THROTTLE_MS = 450L

        const val ACTION_ACCEPT = "com.quickdrop.action.ACCEPT"
        const val ACTION_REJECT = "com.quickdrop.action.REJECT"
        const val ACTION_CANCEL = "com.quickdrop.action.CANCEL"
        const val ACTION_STOP = "com.quickdrop.action.STOP"
        const val ACTION_REFRESH_ADVERTISING = "com.quickdrop.action.REFRESH_ADVERTISING"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STATUS = "extra_status"

        @Volatile
        var lastListeningPort: Int = 0
            private set

        @Volatile
        var activeEndpointId: String? = null
            private set

        fun start(context: Context, title: String, status: String) {
            val intent = Intent(context, QuickDropForegroundService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STATUS, status)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun refreshAdvertising(context: Context) {
            if (activeEndpointId == null) return
            runCatching {
                context.startService(
                    Intent(context, QuickDropForegroundService::class.java).setAction(ACTION_REFRESH_ADVERTISING)
                )
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, QuickDropForegroundService::class.java).setAction(ACTION_STOP))
        }
    }
}
