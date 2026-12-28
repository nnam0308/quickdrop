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
import java.io.BufferedOutputStream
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
        if (serverJob?.isActive == true) return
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
                Log.i("QuickDropProto", "Inbound ConnectionRequest from $senderName ($senderDeviceType)")

                // 2. UKEY2 handshake (Server side)
                val handshake = Ukey2Crypto.HandshakeSession(isClient = false)
                val clientInit = LengthPrefixedFrameIo.readFrame(input)
                val serverInit = handshake.handleClientInitAndCreateServerInit(clientInit)
                LengthPrefixedFrameIo.writeFrame(output, serverInit)
                output.flush()
                val clientFinish = LengthPrefixedFrameIo.readFrame(input)
                val sessionKeys = handshake.handleClientFinish(clientFinish)
                Log.i("QuickDropProto", "Inbound UKEY2 complete (PIN=${sessionKeys.authPin4Digits})")

                // 3. Respond with Samsung-compatible ConnectionResponseFrame, then read client's ConnectionResponseFrame
                LengthPrefixedFrameIo.writeFrame(
                    output,
                    QuickShareFrames.encodeConnectionResponse(
                        accepted = true,
                        osType = OsType.ANDROID,
                        multiplexSocketBitmask = QuickShareFrames.MULTIPLEX_SOCKET_BITMASK_NONE,
                        safeToDisconnectVersion = QuickShareFrames.SAFE_TO_DISCONNECT_VERSION,
                    )
                )
                val clientConnRespRaw = LengthPrefixedFrameIo.readFrame(input)
                val clientConnResp = QuickShareFrames.decodeConnectionResponse(clientConnRespRaw)
                if (clientConnResp != null && !clientConnResp.accepted) {
                    error("Connection rejected by $senderName")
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

                // 4. Exchange PairedKeyEncryption / PairedKeyResult wrapped in PayloadTransferFrame(BYTES) until IntroductionFrame arrives
                var intro: QuickShareFrames.DecodedIntroduction? = null
                var sentPairedKeyEncryption = false
                var sentPairedKeyResult = false
                val pendingBytes = mutableMapOf<Long, ByteArrayOutputStream>()
                val handshakeDeadlineMs = System.currentTimeMillis() + 30_000L
                while (intro == null) {
                    val remaining = handshakeDeadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        error("Timed out waiting for IntroductionFrame from $senderName")
                    }
                    sock.soTimeout = remaining.coerceIn(1_000L, 30_000L).toInt()
                    val plain = cipher.decrypt(LengthPrefixedFrameIo.readFrame(input))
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
                    val chunk = QuickShareFrames.decodePayloadTransferFrame(plain)
                    if (chunk != null && chunk.payloadType == QuickShareFrames.PAYLOAD_TYPE_BYTES) {
                        val buf = pendingBytes.getOrPut(chunk.payloadId) { ByteArrayOutputStream() }
                        if (chunk.body.isNotEmpty()) buf.write(chunk.body)
                        if (chunk.isLastChunk) {
                            val fullFrame = pendingBytes.remove(chunk.payloadId)?.toByteArray() ?: continue
                            when (QuickShareFrames.decodeShareFrameType(fullFrame)) {
                                QuickShareFrames.SHARE_FRAME_PAIRED_KEY_ENCRYPTION -> {
                                    val summary = QuickShareFrames.decodePairedKeyEncryptionSummary(fullFrame)
                                    val sizes = QuickShareFrames.decodePairedKeyEncryptionSizes(fullFrame)
                                    Log.i("QuickDropProto", "Inbound PairedKeyEncryption (pke=$summary, field1=${sizes?.first}, field2=${sizes?.second})")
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
                                    Log.i("QuickDropProto", "Inbound PairedKeyResult (status=$status)")
                                    if (!sentPairedKeyResult) {
                                        sendBytesPayload(QuickShareFrames.encodePairedKeyResult())
                                        sentPairedKeyResult = true
                                    }
                                }
                                QuickShareFrames.SHARE_FRAME_INTRODUCTION -> {
                                    intro = QuickShareFrames.decodeIntroductionFrame(fullFrame)
                                    Log.i("QuickDropProto", "Inbound IntroductionFrame (files=${intro?.files?.size}, texts=${intro?.texts?.size})")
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
                val isSameAccount = senderInfo.rawEndpointInfo?.let {
                    EndpointInfoCodec.matchesAccountEmail(it, settings.signedInEmail)
                } == true

                QuickDropTransferController.resetCancel()

                val frameChannel = Channel<ByteArray>(Channel.UNLIMITED)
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
                    if (isSameAccount) {
                        Log.i("QuickDropProto", "Auto-accepting inbound transfer from same account ($senderName)")
                        cancelTransferNotification()
                        sendBytesPayload(QuickShareFrames.encodeConnectionResponseShare(true))
                        val initialReceiving = TransferUiState.Transferring(
                            direction = TransferDirection.RECEIVING,
                            peerName = senderName,
                            peerDeviceType = senderDeviceType,
                            currentFileName = offer.files.firstOrNull()?.name ?: "",
                            completedBytes = 0L,
                            totalBytes = offer.totalBytes.coerceAtLeast(1L),
                            bytesPerSecond = 0L,
                            etaSeconds = 0L,
                            filesCompleted = 0,
                            totalFiles = offer.itemCount.coerceAtLeast(1),
                            offer = activeOffer,
                        )
                        QuickDropTransferController.postState(initialReceiving)
                        showProgressNotification(initialReceiving)
                    } else {
                        // 5. Ask user via inline Receive card (foreground) or floating popup below status bar
                        // (background / closed from recents), while keeping the socket alive for KeepAlive / Disconnection.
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
                    }

                    // 6. Receive PayloadTransfer chunks & persist via MediaStore / SAF
                    val fileMap = finalIntro.files.associateBy { it.payloadId }
                    val textMap = finalIntro.texts.associateBy { it.payloadId }
                    val expectedCount = finalIntro.files.size + finalIntro.texts.size
                    val buffers = mutableMapOf<Long, MutableList<ByteArray>>()
                    val totalBytes = offer.totalBytes
                    var receivedBytes = 0L
                    val startMs = System.currentTimeMillis()
                    val completedFiles = mutableListOf<CompletedFileRef>()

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
                        continue
                    }
                    val list = buffers.getOrPut(chunk.payloadId) { mutableListOf() }
                    if (chunk.body.isNotEmpty()) {
                        list.add(chunk.body)
                        receivedBytes += chunk.body.size
                    }
                    val textMeta = textMap[chunk.payloadId]
                    val meta = fileMap[chunk.payloadId] ?: if (textMeta != null) {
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

                    val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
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
                        QuickDropTransferController.postState(transferState)
                        showProgressNotification(transferState)

                        if (chunk.isLastChunk) {
                            val saved = storage.saveStream(
                                fileName = meta.name,
                                mimeType = meta.mimeType,
                                parentFolder = meta.parentFolder.ifBlank { chunk.parentFolder },
                                safTreeUriString = settings.saveTreeUri,
                            ) { out ->
                                val buffered = BufferedOutputStream(out)
                                list.forEach { buffered.write(it) }
                                buffered.flush()
                            }
                            buffers.remove(chunk.payloadId)
                            completedFiles.add(
                                CompletedFileRef(
                                    name = meta.name,
                                    uri = saved.uri,
                                    mimeType = meta.mimeType,
                                    sizeBytes = saved.bytesWritten,
                                    sha256Hex = saved.sha256Hex,
                                )
                            )
                            if (completedFiles.size >= expectedCount && expectedCount > 0) break
                        }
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
    )

    private fun extractSenderInfo(rawConnectionRequest: ByteArray): SenderInfo =
        runCatching {
            val top = com.quickdrop.protocol.ProtobufReader(rawConnectionRequest).readFieldMap()
            val v1 = com.quickdrop.protocol.ProtobufReader(top[2]!!.first().bytesValue).readFieldMap()
            val req = com.quickdrop.protocol.ProtobufReader(v1[2]!!.first().bytesValue).readFieldMap()
            val rawEndpointInfo = req[6]?.firstOrNull()?.bytesValue
            val decoded = rawEndpointInfo?.let { EndpointInfoCodec.decodeRawEndpointInfo(it) }
            val legacyName = req[2]?.firstOrNull()?.asString()?.takeIf { it.isNotBlank() }
            val name = decoded?.displayName?.takeIf { it.isNotBlank() } ?: legacyName ?: "Nearby device"
            val type = decoded?.deviceType?.takeIf { it != DeviceType.UNKNOWN } ?: DeviceType.PHONE
            SenderInfo(name = name, deviceType = type, rawEndpointInfo = rawEndpointInfo)
        }.getOrDefault(SenderInfo(name = "Nearby device", deviceType = DeviceType.PHONE, rawEndpointInfo = null))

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
