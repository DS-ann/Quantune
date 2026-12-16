package com.dsann.quantune.windows

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.swing.SwingUtilities
import kotlin.math.abs

data class DesktopSharedTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val thumbnail: String = "",
    /** Used only by direct local-network rooms; never serialized into the internet-room protocol. */
    val localFileUrl: String? = null,
    val localFileName: String? = null
)

data class DesktopRoomJoinRequest(val userId: String, val username: String)

data class DesktopRoomChatMessage(
    val id: String,
    val senderId: String,
    val senderName: String,
    val text: String,
    val timestampMs: Long
)

data class DesktopRemotePlaybackState(
    val sequence: Long,
    val action: String,
    val track: DesktopSharedTrack?,
    val positionMs: Long,
    val isPlaying: Boolean,
    val queue: List<DesktopSharedTrack>,
    val queueTitle: String?,
    val receivedAtMs: Long
)

/**
 * Windows Listen Together client. It supports both the existing protobuf/WebSocket
 * internet room and a direct TCP + mDNS local-network room.
 */
class DesktopListenTogetherClient : AutoCloseable {
    companion object {
        const val DEFAULT_SERVER = "wss://quantune-listen-server.redmipad1.workers.dev/ws"
        private const val MAX_CHAT_LENGTH = 500
        private const val MAX_CHAT_MESSAGES = 100
    }

    private val httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(20))
        .build()
    private val scheduler: ScheduledExecutorService =
        Executors.newScheduledThreadPool(2) { task ->
            Thread(task, "Quantune Listen Together").apply { isDaemon = true }
        }
    private val localTransport = DesktopLocalRoomTransport()
    @Volatile private var localMode = false
    @Volatile private var localUserName = "Listener"

    @Volatile private var socket: WebSocket? = null
    @Volatile private var activeServerUrl: String? = null
    @Volatile private var sessionToken: String? = null
    @Volatile private var manuallyDisconnected = true
    @Volatile private var generation = 0L
    @Volatile private var pendingHandshake: ByteArray? = null
    @Volatile private var initialHandshakeSent = false
    @Volatile private var reconnectHandshakePending = false

    private var reconnectAttempt = 0
    private var reconnectFuture: ScheduledFuture<*>? = null
    private var pingFuture: ScheduledFuture<*>? = null
    private val pingSequence = AtomicLong(0L)
    private val pendingPingSamples = ConcurrentHashMap<Long, Pair<Long, Long>>()
    private var serverClockOffsetMs = 0L
    private var hasServerClockOffset = false
    private var lastSyncRequestAt = 0L
    private var remoteSequence = 0L

    private var lastTrack: DesktopSharedTrack? = null
    private var lastQueue: List<DesktopSharedTrack> = emptyList()
    private var lastHostPositionMs = 0L
    private var lastHostPlaying = false
    private var lastPlaybackUpdatedAt = 0L

    var connectionState by mutableStateOf("Disconnected")
        private set
    var roomCode by mutableStateOf<String?>(null)
        private set
    var role by mutableStateOf("NONE")
        private set
    var statusMessage by mutableStateOf("Create a room or join a friend's room.")
        private set
    var joinPending by mutableStateOf(false)
        private set
    var currentUserId by mutableStateOf<String?>(null)
        private set
    var remotePlayback by mutableStateOf<DesktopRemotePlaybackState?>(null)
        private set
    var unreadChatCount by mutableStateOf(0)
        private set
    var localAddress by mutableStateOf<String?>(null)
        private set
    var localRoomHostAddress by mutableStateOf<String?>(null)
        private set
    var localDiscoveryStatus by mutableStateOf("Nearby room discovery has not started.")
        private set
    var onLocalPlaybackControl: ((Boolean) -> Unit)? = null

    val discoveredLocalRooms = mutableStateListOf<DesktopDiscoveredLocalRoom>()
    val roomUsers = mutableStateListOf<String>()
    val joinRequests = mutableStateListOf<DesktopRoomJoinRequest>()
    val chatMessages = mutableStateListOf<DesktopRoomChatMessage>()

    val isInRoom: Boolean get() = roomCode != null
    val isChatAvailable: Boolean get() = isInRoom && connectionState == "Connected"
    val isLocalRoom: Boolean get() = localMode

    init {
        localTransport.onJoinRequest = { id, name ->
            onUi {
                if (localMode && role == "HOST") {
                    joinRequests.removeAll { it.userId == id }
                    joinRequests.add(DesktopRoomJoinRequest(id, name))
                    statusMessage = "$name wants to join your local room."
                }
            }
        }
        localTransport.onPeerMessage = { id, name, message ->
            onUi { if (localMode && role == "HOST") handleLocalPeerMessage(id, name, message) }
        }
        localTransport.onClientApproved = { pin, hostName, userId, users, state, history ->
            onUi {
                if (localMode) {
                    roomCode = pin
                    currentUserId = userId
                    role = "GUEST"
                    joinPending = false
                    roomUsers.clear()
                    roomUsers.addAll(users)
                    chatMessages.clear()
                    chatMessages.addAll(history.mapNotNull(::parseLocalChatMessage).takeLast(MAX_CHAT_MESSAGES))
                    unreadChatCount = 0
                    connectionState = "Connected"
                    statusMessage = "Connected directly to $hostName on your local network."
                    state?.let(::handleLocalMessage)
                }
            }
        }
        localTransport.onClientMessage = { message ->
            onUi {
                when (message.localString("type")) {
                    "rejected" -> {
                        statusMessage = message.localString("message") ?: "The local host rejected the join request."
                        localMode = false
                        localTransport.stop()
                        connectionState = "Connection error"
                        joinPending = false
                        clearRoomState()
                    }
                    "connection_error" -> {
                        statusMessage = message.localString("message") ?: "Could not connect to the local room."
                        localMode = false
                        localTransport.stop()
                        connectionState = "Connection error"
                        joinPending = false
                        clearRoomState()
                    }
                    else -> if (localMode) handleLocalMessage(message)
                }
            }
        }
        localTransport.onClientDisconnected = {
            onUi {
                if (localMode && role == "GUEST") {
                    localMode = false
                    localAddress = null
                    clearRoomState()
                    connectionState = "Disconnected"
                    statusMessage = "The local host disconnected."
                }
            }
        }
        localTransport.onDiscoveryChanged = { rooms ->
            onUi {
                discoveredLocalRooms.clear()
                discoveredLocalRooms.addAll(rooms)
            }
        }
        localTransport.onDiscoveryStatus = { status ->
            onUi { localDiscoveryStatus = status }
        }
    }

    fun createLocalRoom(username: String) {
        val clean = username.trim().take(32)
        require(clean.isNotBlank()) { "Enter a display name." }
        leaveRoom(updateMessage = false)
        val room = localTransport.host(clean)
        localMode = true
        localUserName = clean
        localRoomHostAddress = null
        currentUserId = java.util.UUID.randomUUID().toString()
        roomCode = room.pin
        role = "HOST"
        joinPending = false
        connectionState = "Connected"
        localAddress = room.endpoint
        roomUsers.clear()
        roomUsers.add("$clean (host)")
        joinRequests.clear()
        remotePlayback = null
        statusMessage = "Local room is discoverable on this Wi-Fi or hotspot. Share the six-digit PIN with listeners."
    }

    fun discoverLocalRooms() {
        localDiscoveryStatus = "Searching this Wi-Fi network for Quantune rooms…"
        localTransport.discover()
    }

    fun stopLocalRoomDiscovery() {
        localTransport.stopDiscovery()
        discoveredLocalRooms.clear()
        localDiscoveryStatus = "Nearby room discovery stopped."
    }

    fun joinLocalRoom(room: DesktopDiscoveredLocalRoom, username: String) {
        val clean = username.trim().take(32)
        require(clean.isNotBlank()) { "Enter a display name." }
        require(room.pin.matches(Regex("\\d{6}"))) { "Enter the six-digit PIN shown by the host." }
        leaveRoom(updateMessage = false)
        localMode = true
        localUserName = clean
        localRoomHostAddress = room.hostAddress
        joinPending = true
        connectionState = "Connecting"
        statusMessage = "Connecting directly to " + room.serviceName + "…"
        localTransport.join(room, clean)
    }

    fun joinLocalRoom(hostAddress: String, pin: String, username: String) {
        val clean = username.trim().take(32)
        require(clean.isNotBlank()) { "Enter a display name." }
        require(pin.trim().matches(Regex("\\d{6}"))) { "Enter the six-digit room PIN." }
        val endpoint = hostAddress.trim()
        val separator = endpoint.lastIndexOf(':')
        require(separator > 0 && separator < endpoint.lastIndex) { "Enter the host as IP:port." }
        val host = endpoint.substring(0, separator).removePrefix("[").removeSuffix("]")
        val port = endpoint.substring(separator + 1).toIntOrNull()
            ?: throw IllegalArgumentException("The host port is invalid.")
        require(port in 1..65535) { "The host port is invalid." }
        joinLocalRoom(DesktopDiscoveredLocalRoom("Manual room", host, port, pin.trim()), clean)
    }

    fun createRoom(username: String, serverUrl: String = DEFAULT_SERVER) {
        val clean = username.trim().take(32)
        require(clean.isNotBlank()) { "Enter a display name." }
        connectAndSend(serverUrl, "create_room", ProtoWriter().string(1, clean).toByteArray())
    }

    fun joinRoom(roomCode: String, username: String, serverUrl: String = DEFAULT_SERVER) {
        val cleanName = username.trim().take(32)
        val cleanCode = roomCode.trim().uppercase()
        require(cleanName.isNotBlank()) { "Enter a display name." }
        require(cleanCode.isNotBlank()) { "Enter a room code." }
        val payload = ProtoWriter().string(1, cleanCode).string(2, cleanName).toByteArray()
        connectAndSend(serverUrl, "join_room", payload)
    }

    private fun connectAndSend(serverUrl: String, type: String, payload: ByteArray) {
        val normalized = serverUrl.trim()
        require(normalized.startsWith("wss://") || normalized.startsWith("ws://")) {
            "Server address must start with wss:// or ws://."
        }
        require(normalized.length <= 300) { "Server address is too long." }

        leaveRoom(updateMessage = false)
        generation += 1L
        val currentGeneration = generation
        manuallyDisconnected = false
        activeServerUrl = normalized
        pendingHandshake = encodeEnvelope(type, payload)
        initialHandshakeSent = false
        joinPending = type == "join_room"
        reconnectAttempt = 0
        connectionState = "Connecting"
        statusMessage = "Connecting to the Listen Together server…"
        openSocket(currentGeneration)
    }

    private fun openSocket(expectedGeneration: Long) {
        if (manuallyDisconnected || expectedGeneration != generation) return
        val address = activeServerUrl ?: return
        val listener = object : WebSocket.Listener {
            private val fragments = ByteArrayOutputStream()

            override fun onOpen(webSocket: WebSocket) {
                if (expectedGeneration != generation || manuallyDisconnected) {
                    webSocket.abort()
                    return
                }
                socket = webSocket
                webSocket.request(1)
                val token = sessionToken
                if (!token.isNullOrBlank()) {
                    reconnectHandshakePending = true
                    connectionState = "Reconnecting"
                    statusMessage = "Rejoining your listening room…"
                    sendOn(webSocket, encodeEnvelope("reconnect", ProtoWriter().string(1, token).toByteArray()))
                } else {
                    connectionState = "Connected"
                    val handshake = pendingHandshake
                    if (handshake != null) {
                        sendOn(webSocket, handshake)
                        pendingHandshake = null
                        initialHandshakeSent = true
                        statusMessage = if (joinPending) {
                            "Join request sent. Waiting for the host to approve…"
                        } else {
                            "Connected. Creating your room…"
                        }
                    }
                }
            }

            override fun onBinary(
                webSocket: WebSocket,
                data: ByteBuffer,
                last: Boolean
            ): CompletionStage<*>? {
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                synchronized(fragments) {
                    fragments.write(bytes)
                    if (last) {
                        val message = fragments.toByteArray()
                        fragments.reset()
                        if (expectedGeneration == generation && socket === webSocket) {
                            onUi {
                                runCatching { handleEnvelope(message) }
                                    .onFailure { statusMessage = "A room update could not be decoded." }
                            }
                        }
                    }
                }
                webSocket.request(1)
                return CompletableFuture.completedFuture(null)
            }

            override fun onText(
                webSocket: WebSocket,
                data: CharSequence,
                last: Boolean
            ): CompletionStage<*>? {
                webSocket.request(1)
                return CompletableFuture.completedFuture(null)
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                if (expectedGeneration == generation && socket === webSocket) {
                    socket = null
                    handleConnectionLoss(expectedGeneration, "Room connection closed.")
                }
                return CompletableFuture.completedFuture(null)
            }

            override fun onError(webSocket: WebSocket, error: Throwable) {
                if (expectedGeneration == generation && (socket == null || socket === webSocket)) {
                    socket = null
                    handleConnectionLoss(
                        expectedGeneration,
                        error.message ?: "Connection to the room was interrupted."
                    )
                }
            }
        }

        try {
            httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .header("User-Agent", "Quantune Windows")
                .buildAsync(URI.create(address), listener)
                .whenComplete { _, error ->
                    if (error != null && expectedGeneration == generation) {
                        handleConnectionLoss(expectedGeneration, error.message ?: "Could not connect to the room server.")
                    }
                }
        } catch (error: Exception) {
            handleConnectionLoss(expectedGeneration, error.message ?: "Invalid room server address.")
        }
    }

    private fun sendOn(webSocket: WebSocket, message: ByteArray) {
        runCatching {
            webSocket.sendBinary(ByteBuffer.wrap(message), true)
        }.onFailure {
            webSocket.abort()
        }
    }

    private fun handleConnectionLoss(expectedGeneration: Long, reason: String) {
        onUi {
            if (manuallyDisconnected || expectedGeneration != generation) return@onUi
            stopPings()
            if (!sessionToken.isNullOrBlank() || (!initialHandshakeSent && pendingHandshake != null)) {
                connectionState = "Reconnecting"
                statusMessage = "$reason Reconnecting…"
                scheduleReconnect(expectedGeneration)
            } else {
                connectionState = "Connection error"
                statusMessage = reason
                joinPending = false
                clearRoomState()
            }
        }
    }

    private fun scheduleReconnect(expectedGeneration: Long) {
        if (manuallyDisconnected || expectedGeneration != generation || activeServerUrl.isNullOrBlank()) return
        if (reconnectFuture?.isDone == false) return
        val delays = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
        val delayMs = delays[reconnectAttempt.coerceAtMost(delays.lastIndex)]
        reconnectAttempt++
        reconnectFuture = scheduler.schedule({
            if (expectedGeneration != generation || manuallyDisconnected) return@schedule
            if (socket == null) openSocket(expectedGeneration)
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    fun approveJoin(userId: String) {
        if (role != "HOST" || userId.isBlank()) return
        if (localMode) {
            val request = joinRequests.firstOrNull { it.userId == userId } ?: return
            val users = roomUsers.toList() + request.username
            localTransport.approve(
                peerId = userId,
                users = users,
                state = localCurrentPlaybackSnapshot(),
                chatHistory = chatMessages.takeLast(MAX_CHAT_MESSAGES).map(::localChatJson)
            )
            roomUsers.add(request.username)
            joinRequests.removeAll { it.userId == userId }
            statusMessage = request.username + " joined your local room."
            return
        }
        send("approve_join", ProtoWriter().string(1, userId).toByteArray())
        joinRequests.removeAll { it.userId == userId }
    }

    fun rejectJoin(userId: String, reason: String = "Join request rejected by host.") {
        if (role != "HOST" || userId.isBlank()) return
        if (localMode) {
            localTransport.reject(userId, reason)
            joinRequests.removeAll { it.userId == userId }
            return
        }
        send(
            "reject_join",
            ProtoWriter().string(1, userId).string(2, reason.take(200)).toByteArray()
        )
        joinRequests.removeAll { it.userId == userId }
    }

    fun cancelJoinRequest() {
        if (joinPending) leaveRoom("Join request cancelled.")
    }

    private fun leaveRoom(reason: String) {
        leaveRoom(updateMessage = false)
        statusMessage = reason
    }

    fun leaveRoom(updateMessage: Boolean = true) {
        if (localMode) {
            val previousRole = role
            localMode = false
            localRoomHostAddress = null
            localTransport.stop()
            localAddress = null
            clearRoomState()
            connectionState = "Disconnected"
            if (updateMessage) {
                statusMessage = if (previousRole == "HOST") "Local room closed." else "You left the local room."
            }
            return
        }
        val hadRoom = roomCode != null
        val previousRole = role
        val wasJoining = joinPending
        manuallyDisconnected = true
        generation++
        reconnectFuture?.cancel(false)
        reconnectFuture = null
        stopPings()
        if (hadRoom || wasJoining) send("leave_room", byteArrayOf())
        socket?.sendClose(WebSocket.NORMAL_CLOSURE, "Leaving room")
        socket = null
        activeServerUrl = null
        pendingHandshake = null
        sessionToken = null
        reconnectHandshakePending = false
        initialHandshakeSent = false
        hasServerClockOffset = false
        serverClockOffsetMs = 0L
        lastSyncRequestAt = 0L
        clearRoomState()
        connectionState = "Disconnected"
        if (updateMessage) {
            statusMessage = when {
                wasJoining && !hadRoom -> "Join request cancelled."
                hadRoom && previousRole == "HOST" -> "Room closed."
                hadRoom -> "You left the listening room."
                else -> statusMessage
            }
        }
    }

    private fun clearRoomState() {
        localRoomHostAddress = null
        roomCode = null
        role = "NONE"
        currentUserId = null
        joinPending = false
        roomUsers.clear()
        joinRequests.clear()
        chatMessages.clear()
        unreadChatCount = 0
        remotePlayback = null
        lastTrack = null
        lastQueue = emptyList()
        lastHostPositionMs = 0L
        lastHostPlaying = false
        lastPlaybackUpdatedAt = 0L
    }

    fun sendChatMessage(rawText: String): Boolean {
        val clean = rawText.trim().take(MAX_CHAT_LENGTH)
        if (clean.isBlank() || !isChatAvailable) return false
        if (localMode) {
            if (role == "HOST") {
                val chat = DesktopRoomChatMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    senderId = currentUserId.orEmpty(),
                    senderName = localUserName,
                    text = clean,
                    timestampMs = System.currentTimeMillis()
                )
                appendLocalChat(chat, countAsUnread = false)
                localTransport.broadcast(localChatJson(chat))
            } else {
                localTransport.sendGuest(JsonObject().apply {
                    addProperty("type", "chat_send")
                    addProperty("text", clean)
                })
            }
            return true
        }
        send("chat", ProtoWriter().string(1, clean).toByteArray())
        return true
    }

    fun markChatRead() {
        unreadChatCount = 0
    }

    fun sendTrackChange(
        track: DesktopSharedTrack,
        positionMs: Long = 0L,
        upcomingQueue: List<DesktopSharedTrack> = emptyList()
    ) {
        if (role != "HOST") return
        lastTrack = track
        sendPlayback(
            action = "change_track",
            track = track,
            positionMs = positionMs,
            queue = upcomingQueue,
            queueTitle = "Listen Together",
            replaceQueue = true
        )
    }

    fun sendHostQueue(upcomingQueue: List<DesktopSharedTrack>, title: String = "Listen Together") {
        if (role != "HOST") return
        sendPlayback(
            action = "sync_queue",
            track = null,
            positionMs = estimatedHostPosition(),
            queue = upcomingQueue,
            queueTitle = title,
            replaceQueue = true
        )
    }

    fun sendHostPlayback(isPlaying: Boolean, track: DesktopSharedTrack?, positionMs: Long) {
        if (role != "HOST") return
        if (track != null) lastTrack = track
        sendPlayback(if (isPlaying) "play" else "pause", track ?: lastTrack, positionMs)
    }

    fun sendHostSeek(track: DesktopSharedTrack?, positionMs: Long) {
        if (role != "HOST") return
        sendPlayback("seek", track ?: lastTrack, positionMs)
    }

    fun sendGuestPlaybackControl(isPlaying: Boolean, positionMs: Long) {
        if (role != "GUEST" || !isInRoom) return
        val action = if (isPlaying) "play" else "pause"
        if (localMode) {
            localTransport.sendGuest(JsonObject().apply {
                addProperty("type", "playback_control")
                addProperty("action", action)
            })
            return
        }
        val writer = ProtoWriter().string(1, action).varint(3, positionMs.coerceAtLeast(0L))
        if (hasServerClockOffset) writer.varint(11, serverNowMs())
        send("playback_action", writer.toByteArray())
    }

    private fun sendPlayback(
        action: String,
        track: DesktopSharedTrack?,
        positionMs: Long,
        queue: List<DesktopSharedTrack>? = null,
        queueTitle: String? = null,
        replaceQueue: Boolean = false
    ) {
        val playing = when (action) {
            "play" -> true
            "pause", "change_track" -> false
            else -> lastHostPlaying
        }
        val effectivePosition = if (action == "sync_queue") estimatedHostPosition() else positionMs.coerceAtLeast(0L)
        lastHostPositionMs = effectivePosition
        lastHostPlaying = playing
        lastPlaybackUpdatedAt = System.currentTimeMillis()
        if (queue != null) lastQueue = queue

        if (localMode) {
            val localMessage = localPlaybackJson(
                action,
                track ?: lastTrack,
                effectivePosition,
                playing,
                queue ?: lastQueue,
                queueTitle
            )
            publishRemote(action, track ?: lastTrack, effectivePosition, playing, queue ?: lastQueue, queueTitle)
            localTransport.broadcast(localMessage)
            return
        }

        val writer = ProtoWriter().string(1, action).varint(3, effectivePosition)
        if (hasServerClockOffset) writer.varint(11, serverNowMs())
        if (track != null) {
            writer.string(2, track.id)
            writer.bytes(4, encodeTrack(track))
        }
        queue?.forEach { writer.bytes(6, encodeTrack(it)) }
        if (!queueTitle.isNullOrBlank()) writer.string(7, queueTitle)
        if (replaceQueue) writer.varint(12, 1L)
        send("playback_action", writer.toByteArray())
    }

    private fun estimatedHostPosition(): Long {
        if (!lastHostPlaying) return lastHostPositionMs.coerceAtLeast(0L)
        val elapsed = (System.currentTimeMillis() - lastPlaybackUpdatedAt).coerceAtLeast(0L)
        val position = lastHostPositionMs + elapsed
        return lastTrack?.durationMs?.takeIf { it > 0L }?.let { position.coerceAtMost(it) } ?: position
    }

    private fun startPings() {
        stopPings()
        pingFuture = scheduler.scheduleAtFixedRate({ sendTimeSyncPing() }, 500L, 30_000L, TimeUnit.MILLISECONDS)
    }

    private fun stopPings() {
        pingFuture?.cancel(false)
        pingFuture = null
        pendingPingSamples.clear()
    }

    private fun sendTimeSyncPing() {
        if (!isInRoom) return
        val sequence = pingSequence.incrementAndGet()
        val sentAt = System.currentTimeMillis()
        val sentNanos = System.nanoTime()
        pendingPingSamples[sequence] = sentAt to sentNanos
        pendingPingSamples.entries.removeIf { (System.nanoTime() - it.value.second) / 1_000_000L > 60_000L }

        val writer = ProtoWriter().varint(1, sentAt).varint(2, sequence)
        val playback = remotePlayback
        val track = playback?.track ?: lastTrack
        if (role == "GUEST" && playback != null && track != null && hasServerClockOffset) {
            val elapsed = if (playback.isPlaying) {
                (System.currentTimeMillis() - playback.receivedAtMs).coerceAtLeast(0L)
            } else 0L
            val position = (playback.positionMs + elapsed).coerceAtLeast(0L)
                .let { if (track.durationMs > 0L) it.coerceAtMost(track.durationMs) else it }
            writer.varint(3, 1L)
                .string(4, track.id)
                .varint(5, position)
                .varint(6, serverNowMs())
                .varint(9, if (playback.isPlaying) 1L else 0L)
        }
        writer.varint(7, 1L).varint(8, stateHash(track, lastQueue))
        send("ping", writer.toByteArray())
    }

    private fun stateHash(track: DesktopSharedTrack?, queue: List<DesktopSharedTrack>): Long {
        val state = buildString {
            track?.let { append(it.id) }
            append('\n')
            queue.forEach { append(it.id).append('\n') }
        }
        return CRC32().apply { update(state.toByteArray(StandardCharsets.UTF_8)) }.value
    }

    private fun send(type: String, payload: ByteArray) {
        val current = socket
        if (current == null) {
            onUi {
                if (connectionState != "Reconnecting" && isInRoom) {
                    statusMessage = "Message could not be sent. Checking the room connection…"
                }
            }
            return
        }
        runCatching {
            current.sendBinary(ByteBuffer.wrap(encodeEnvelope(type, payload)), true)
        }.onFailure {
            onUi { statusMessage = "Message could not be sent. Reconnecting…" }
            current.abort()
        }
    }

    private fun handleEnvelope(data: ByteArray) {
        val fields = ProtoReader(data).fields()
        val type = fields.firstString(1) ?: return
        var payload = fields.firstBytes(2) ?: byteArrayOf()
        if (fields.firstVarint(3) == 1L && payload.isNotEmpty()) {
            payload = runCatching {
                GZIPInputStream(ByteArrayInputStream(payload)).use { it.readBytes() }
            }.getOrDefault(payload)
        }
        val message = ProtoReader(payload).fields()

        when (type) {
            "room_created" -> {
                val code = message.firstString(1) ?: return
                roomCode = code
                currentUserId = message.firstString(2)
                sessionToken = message.firstString(3)
                role = "HOST"
                joinPending = false
                reconnectAttempt = 0
                connectionState = "Connected"
                statusMessage = "Room created. Share this code with your friends."
                roomUsers.clear()
                roomUsers.add("You (host)")
                startPings()
            }
            "join_approved" -> {
                val code = message.firstString(1) ?: return
                roomCode = code
                currentUserId = message.firstString(2)
                sessionToken = message.firstString(3)
                role = "GUEST"
                joinPending = false
                reconnectAttempt = 0
                message.firstBytes(4)?.let { updateRoomStateSnapshot(it) }
                connectionState = "Connected"
                statusMessage = "You joined the listening room."
                startPings()
            }
            "reconnected" -> {
                val code = message.firstString(1) ?: return
                roomCode = code
                currentUserId = message.firstString(2) ?: currentUserId
                val host = message.firstVarint(4) == 1L
                role = if (host) "HOST" else "GUEST"
                message.firstBytes(3)?.let { updateRoomStateSnapshot(it) }
                reconnectHandshakePending = false
                reconnectAttempt = 0
                pendingHandshake = null
                connectionState = "Connected"
                statusMessage = "Connection restored. Your room is synchronized."
                if (host && lastTrack != null) {
                    sendPlayback("change_track", lastTrack, lastHostPositionMs, lastQueue, "Listen Together", true)
                    sendPlayback(if (lastHostPlaying) "play" else "pause", lastTrack, lastHostPositionMs)
                }
                startPings()
            }
            "pong" -> handlePong(message)
            "server_restarting" -> {
                connectionState = "Reconnecting"
                statusMessage = message.firstString(2) ?: "The room server is restarting. Reconnecting…"
            }
            "join_rejected" -> {
                val reason = message.firstString(1) ?: "The host declined the join request."
                leaveRoom(reason)
            }
            "join_request" -> {
                val id = message.firstString(1) ?: return
                val name = message.firstString(2) ?: "Listener"
                joinRequests.removeAll { it.userId == id }
                joinRequests.add(DesktopRoomJoinRequest(id, name))
                statusMessage = "$name wants to join your room."
            }
            "user_joined", "user_reconnected" -> {
                val name = message.firstString(2) ?: "Listener"
                if (roomUsers.none { it == name || it == "$name (host)" }) roomUsers.add(name)
                statusMessage = "$name joined the room."
            }
            "user_left", "user_disconnected" -> {
                val name = message.firstString(2) ?: "Listener"
                roomUsers.removeAll { it == name || it == "$name (host)" }
                statusMessage = "$name left the room."
            }
            "sync_playback" -> handlePlayback(message)
            "sync_state" -> updateRoomStateSnapshot(payload)
            "chat_message" -> {
                val id = message.firstString(1) ?: return
                val senderId = message.firstString(2) ?: return
                val text = message.firstString(4)?.trim()?.take(MAX_CHAT_LENGTH)?.takeIf { it.isNotBlank() } ?: return
                val chat = DesktopRoomChatMessage(
                    id = id,
                    senderId = senderId,
                    senderName = message.firstString(3)?.take(32)?.ifBlank { "Listener" } ?: "Listener",
                    text = text,
                    timestampMs = message.firstVarint(5) ?: System.currentTimeMillis()
                )
                if (chatMessages.none { it.id == chat.id }) {
                    chatMessages.add(chat)
                    while (chatMessages.size > MAX_CHAT_MESSAGES) chatMessages.removeAt(0)
                    if (chat.senderId != currentUserId) unreadChatCount = (unreadChatCount + 1).coerceAtMost(99)
                }
            }
            "host_changed" -> {
                val id = message.firstString(1)
                if (!id.isNullOrBlank()) role = if (id == currentUserId) "HOST" else "GUEST"
                statusMessage = "The room host changed."
            }
            "kicked" -> {
                val reason = message.firstString(1) ?: "You were removed from the room."
                leaveRoom(reason)
            }
            "error" -> {
                val code = message.firstString(1).orEmpty()
                val reason = message.firstString(2).orEmpty()
                val detail = listOf(code, reason).filter { it.isNotBlank() }.joinToString(": ")
                if (reconnectHandshakePending && code in setOf(
                        "session_not_found", "session_expired", "room_not_found",
                        "host_not_allowed", "missing_session_token"
                    )
                ) {
                    sessionToken = null
                    reconnectHandshakePending = false
                    leaveRoom("Automatic reconnect is no longer available. Join again. $detail")
                    connectionState = "Connection error"
                } else if (joinPending) {
                    leaveRoom(detail.ifBlank { "The room request was rejected." })
                } else {
                    statusMessage = detail.ifBlank { "The room server returned an error." }
                }
            }
        }
    }

    private fun updateRoomStateSnapshot(stateBytes: ByteArray) {
        val fields = ProtoReader(stateBytes).fields()
        val track = fields.firstBytes(4)?.let(::decodeTrack)
        val playing = fields.firstVarint(5) == 1L
        val position = fields.firstVarint(6) ?: 0L
        val updatedAt = fields.firstVarint(7) ?: 0L
        val queue = fields.allBytes(9).mapNotNull(::decodeTrack)
        val queueTitle = fields.firstString(11)
        if (track != null) lastTrack = track
        lastQueue = queue
        val compensated = compensatePosition(position, playing, updatedAt, track?.durationMs ?: 0L)
        publishRemote("sync_state", track ?: lastTrack, compensated, playing, queue, queueTitle)
        roomUsers.clear()
        fields.allBytes(3).forEach { userBytes ->
            val user = ProtoReader(userBytes).fields()
            val name = user.firstString(2).orEmpty()
            if (name.isNotBlank()) {
                val display = if (user.firstVarint(3) == 1L) "$name (host)" else name
                if (display !in roomUsers) roomUsers.add(display)
            }
        }
    }

    private fun handlePlayback(fields: List<ProtoField>) {
        val action = fields.firstString(1) ?: return
        val track = fields.firstBytes(4)?.let(::decodeTrack)
            ?: fields.firstString(2)?.let { id -> lastTrack?.takeIf { it.id == id } }
        if (track != null) lastTrack = track
        val rawPosition = fields.firstVarint(3) ?: 0L
        val queueWasSent = fields.any { it.number == 6 && it.wireType == 2 } ||
            fields.firstVarint(12) == 1L || action == "sync_queue"
        val queue = if (queueWasSent) fields.allBytes(6).mapNotNull(::decodeTrack) else null
        if (queue != null) lastQueue = queue
        val playing = when (action) {
            "play" -> true
            "pause", "change_track" -> false
            else -> remotePlayback?.isPlaying ?: false
        }
        val position = compensatePosition(
            rawPosition,
            playing,
            fields.firstVarint(9) ?: 0L,
            (track ?: lastTrack)?.durationMs ?: 0L
        )
        publishRemote(action, track ?: lastTrack, position, playing, queue ?: lastQueue, fields.firstString(7))
    }

    private fun localCurrentPlaybackSnapshot(): JsonObject? {
        val track = lastTrack ?: return null
        return localPlaybackJson(
            if (lastHostPlaying) "play" else "pause",
            track,
            estimatedHostPosition(),
            lastHostPlaying,
            lastQueue,
            "Listen Together"
        )
    }

    private fun localPlaybackJson(
        action: String,
        track: DesktopSharedTrack?,
        positionMs: Long,
        playing: Boolean,
        queue: List<DesktopSharedTrack>,
        queueTitle: String?
    ): JsonObject = JsonObject().apply {
        addProperty("type", "playback")
        addProperty("action", action)
        addProperty("positionMs", positionMs.coerceAtLeast(0L))
        addProperty("isPlaying", playing)
        track?.let { add("track", localTrackJson(it)) }
        add("queue", JsonArray().apply { queue.forEach { add(localTrackJson(it)) } })
        queueTitle?.takeIf { it.isNotBlank() }?.let { addProperty("queueTitle", it) }
    }

    private fun localTrackJson(track: DesktopSharedTrack): JsonObject = JsonObject().apply {
        addProperty("id", track.id)
        addProperty("title", track.title)
        addProperty("artist", track.artist)
        addProperty("album", track.album)
        addProperty("durationMs", track.durationMs)
        addProperty("thumbnail", track.thumbnail)
        track.localFileUrl?.let { addProperty("localFileUrl", it) }
        track.localFileName?.let { addProperty("localFileName", it) }
    }

    private fun parseLocalTrack(json: JsonObject?): DesktopSharedTrack? {
        if (json == null) return null
        val id = json.localString("id")?.takeIf { it.isNotBlank() } ?: return null
        return DesktopSharedTrack(
            id = id,
            title = json.localString("title").orEmpty(),
            artist = json.localString("artist").orEmpty(),
            album = json.localString("album").orEmpty(),
            durationMs = json.localLong("durationMs"),
            thumbnail = json.localString("thumbnail").orEmpty(),
            localFileUrl = json.localString("localFileUrl"),
            localFileName = json.localString("localFileName")
        )
    }

    private fun localChatJson(chat: DesktopRoomChatMessage): JsonObject = JsonObject().apply {
        addProperty("type", "chat_message")
        addProperty("id", chat.id)
        addProperty("senderId", chat.senderId)
        addProperty("senderName", chat.senderName)
        addProperty("text", chat.text)
        addProperty("timestampMs", chat.timestampMs)
    }

    private fun appendLocalChat(chat: DesktopRoomChatMessage, countAsUnread: Boolean) {
        if (chatMessages.any { it.id == chat.id }) return
        chatMessages.add(chat)
        while (chatMessages.size > MAX_CHAT_MESSAGES) chatMessages.removeAt(0)
        if (countAsUnread && chat.senderId != currentUserId) unreadChatCount = (unreadChatCount + 1).coerceAtMost(99)
    }

    private fun parseLocalChatMessage(message: JsonObject): DesktopRoomChatMessage? {
        val id = message.localString("id")?.takeIf { it.isNotBlank() } ?: return null
        val senderId = message.localString("senderId")?.takeIf { it.isNotBlank() } ?: return null
        val text = message.localString("text").orEmpty().trim().take(MAX_CHAT_LENGTH)
        if (text.isBlank()) return null
        return DesktopRoomChatMessage(
            id = id,
            senderId = senderId,
            senderName = message.localString("senderName")?.take(32)?.ifBlank { "Listener" } ?: "Listener",
            text = text,
            timestampMs = message.localLong("timestampMs").takeIf { it > 0L } ?: System.currentTimeMillis()
        )
    }

    private fun handleLocalPeerMessage(peerId: String, peerName: String, message: JsonObject) {
        when (message.localString("type")) {
            "chat_send" -> {
                val clean = message.localString("text").orEmpty().replace("\u0000", "").trim().take(MAX_CHAT_LENGTH)
                if (clean.isNotBlank()) {
                    val chat = DesktopRoomChatMessage(
                        id = java.util.UUID.randomUUID().toString(),
                        senderId = peerId,
                        senderName = peerName,
                        text = clean,
                        timestampMs = System.currentTimeMillis()
                    )
                    appendLocalChat(chat, countAsUnread = true)
                    localTransport.broadcast(localChatJson(chat))
                }
            }
            "playback_control" -> {
                val action = message.localString("action")
                if (action != "play" && action != "pause") return
                statusMessage = peerName + " requested " + action + "."
                onLocalPlaybackControl?.invoke(action == "play")
            }
        }
    }

    private fun handleLocalMessage(message: JsonObject) {
        when (message.localString("type")) {
            "playback" -> {
                val action = message.localString("action") ?: "pause"
                val track = parseLocalTrack(message.getAsJsonObject("track"))
                if (track != null) lastTrack = track
                val queue = message.getAsJsonArray("queue")?.mapNotNull { element ->
                    runCatching { parseLocalTrack(element.asJsonObject) }.getOrNull()
                } ?: lastQueue
                lastQueue = queue
                val playing = message.get("isPlaying")?.let { runCatching { it.asBoolean }.getOrNull() } ?: false
                val position = message.localLong("positionMs").coerceAtLeast(0L)
                lastHostPositionMs = position
                lastHostPlaying = playing
                lastPlaybackUpdatedAt = System.currentTimeMillis()
                publishRemote(
                    action,
                    track ?: lastTrack,
                    position,
                    playing,
                    queue,
                    message.localString("queueTitle")
                )
            }
            "chat_message" -> parseLocalChatMessage(message)?.let { chat ->
                appendLocalChat(chat, countAsUnread = chat.senderId != currentUserId)
            }
            "user_joined" -> {
                val name = message.localString("name")?.take(32)?.ifBlank { "Listener" } ?: "Listener"
                if (name !in roomUsers) roomUsers.add(name)
                statusMessage = "$name joined the local room."
            }
            "user_left" -> {
                val name = message.localString("name").orEmpty()
                roomUsers.removeAll { it == name }
                statusMessage = if (name.isBlank()) "A listener left the local room." else "$name left the local room."
            }
        }
    }

    private fun JsonObject.localString(key: String): String? =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asString }.getOrNull()

    private fun JsonObject.localLong(key: String): Long =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asLong }.getOrNull() ?: 0L

    private fun publishRemote(
        action: String,
        track: DesktopSharedTrack?,
        position: Long,
        playing: Boolean,
        queue: List<DesktopSharedTrack>,
        queueTitle: String?
    ) {
        lastTrack = track ?: lastTrack
        lastQueue = queue
        remoteSequence++
        remotePlayback = DesktopRemotePlaybackState(
            sequence = remoteSequence,
            action = action,
            track = track ?: lastTrack,
            positionMs = position.coerceAtLeast(0L),
            isPlaying = playing,
            queue = queue,
            queueTitle = queueTitle,
            receivedAtMs = System.currentTimeMillis()
        )
    }

    private fun compensatePosition(position: Long, playing: Boolean, serverTimestamp: Long, durationMs: Long): Long {
        if (!playing || !hasServerClockOffset || serverTimestamp <= 0L) return position.coerceAtLeast(0L)
        val transit = (serverNowMs() - serverTimestamp).coerceIn(0L, 8_000L)
        val adjusted = position.coerceAtLeast(0L) + transit
        return if (durationMs > 0L) adjusted.coerceAtMost(durationMs) else adjusted
    }

    private fun handlePong(fields: List<ProtoField>) {
        val sequence = fields.firstVarint(4) ?: return
        val sample = pendingPingSamples.remove(sequence) ?: return
        val serverReceive = fields.firstVarint(2) ?: return
        val serverSend = fields.firstVarint(3) ?: return
        val roundTrip = ((System.nanoTime() - sample.second) / 1_000_000L).coerceAtLeast(0L)
        if (roundTrip > 12_000L || serverReceive <= 0L || serverSend < serverReceive) return
        val midpoint = sample.first + roundTrip / 2L
        val serverMidpoint = serverReceive + (serverSend - serverReceive) / 2L
        val observedOffset = serverMidpoint - midpoint
        serverClockOffsetMs = if (hasServerClockOffset) (serverClockOffsetMs * 3L + observedOffset) / 4L else observedOffset
        hasServerClockOffset = true

        val driftValid = fields.firstVarint(5) == 1L
        val zigzag = fields.firstVarint(6) ?: 0L
        val drift = (zigzag ushr 1) xor -(zigzag and 1L)
        val mismatch = fields.firstVarint(7) == 1L
        if (mismatch || (driftValid && abs(drift) > 1_000L)) {
            val now = System.currentTimeMillis()
            if (now - lastSyncRequestAt >= 4_000L) {
                lastSyncRequestAt = now
                send("request_sync", byteArrayOf())
            }
        }
    }

    private fun serverNowMs(): Long = System.currentTimeMillis() + serverClockOffsetMs

    private fun encodeTrack(track: DesktopSharedTrack): ByteArray = ProtoWriter()
        .string(1, track.id)
        .string(2, track.title)
        .string(3, track.artist)
        .string(4, track.album)
        .varint(5, track.durationMs.coerceAtLeast(0L))
        .string(6, track.thumbnail)
        .toByteArray()

    private fun decodeTrack(bytes: ByteArray): DesktopSharedTrack? {
        val fields = ProtoReader(bytes).fields()
        val id = fields.firstString(1)?.takeIf { it.isNotBlank() } ?: return null
        return DesktopSharedTrack(
            id = id,
            title = fields.firstString(2).orEmpty(),
            artist = fields.firstString(3).orEmpty(),
            album = fields.firstString(4).orEmpty(),
            durationMs = fields.firstVarint(5) ?: 0L,
            thumbnail = fields.firstString(6).orEmpty()
        )
    }

    private fun encodeEnvelope(type: String, rawPayload: ByteArray): ByteArray {
        var payload = rawPayload
        var compressed = false
        if (payload.size > 100) {
            val zipped = ByteArrayOutputStream().use { output ->
                GZIPOutputStream(output).use { it.write(payload) }
                output.toByteArray()
            }
            if (zipped.size < payload.size) {
                payload = zipped
                compressed = true
            }
        }
        val writer = ProtoWriter().string(1, type).bytes(2, payload)
        if (compressed) writer.varint(3, 1L)
        return writer.toByteArray()
    }

    override fun close() {
        leaveRoom(updateMessage = false)
        localTransport.close()
        scheduler.shutdownNow()
        httpClient.shutdownNow()
    }

    private fun onUi(action: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeLater(action)
    }
}

private data class ProtoField(
    val number: Int,
    val wireType: Int,
    val numberValue: Long? = null,
    val byteValue: ByteArray? = null
)

private class ProtoReader(private val input: ByteArray) {
    private var index = 0

    fun fields(): List<ProtoField> {
        val result = ArrayList<ProtoField>()
        while (index < input.size) {
            val tag = readVarint().toInt()
            if (tag == 0) break
            val number = tag ushr 3
            val wire = tag and 7
            when (wire) {
                0 -> result.add(ProtoField(number, wire, numberValue = readVarint()))
                1 -> {
                    require(index + 8 <= input.size) { "Truncated protobuf fixed64 field" }
                    index += 8
                }
                2 -> {
                    val length = readVarint().toInt()
                    require(length >= 0 && index + length <= input.size) { "Invalid protobuf field length" }
                    result.add(ProtoField(number, wire, byteValue = input.copyOfRange(index, index + length)))
                    index += length
                }
                5 -> {
                    require(index + 4 <= input.size) { "Truncated protobuf fixed32 field" }
                    index += 4
                }
                else -> throw IllegalArgumentException("Unsupported protobuf wire type $wire")
            }
        }
        return result
    }

    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64 && index < input.size) {
            val value = input[index++].toInt() and 0xFF
            result = result or ((value and 0x7F).toLong() shl shift)
            if ((value and 0x80) == 0) return result
            shift += 7
        }
        throw IllegalArgumentException("Malformed protobuf varint")
    }
}

private class ProtoWriter {
    private val output = ByteArrayOutputStream()

    fun string(number: Int, value: String): ProtoWriter {
        if (value.isNotEmpty()) bytes(number, value.toByteArray(StandardCharsets.UTF_8))
        return this
    }

    fun bytes(number: Int, value: ByteArray): ProtoWriter {
        tag(number, 2)
        writeVarint(value.size.toLong())
        output.write(value)
        return this
    }

    fun varint(number: Int, value: Long): ProtoWriter {
        if (value == 0L) return this
        tag(number, 0)
        writeVarint(value)
        return this
    }

    fun toByteArray(): ByteArray = output.toByteArray()

    private fun tag(number: Int, wireType: Int) {
        writeVarint(((number shl 3) or wireType).toLong())
    }

    private fun writeVarint(value: Long) {
        var remaining = value
        while ((remaining and -128L) != 0L) {
            output.write(((remaining and 0x7F) or 0x80).toInt())
            remaining = remaining ushr 7
        }
        output.write(remaining.toInt())
    }
}

private fun List<ProtoField>.firstBytes(number: Int): ByteArray? =
    firstOrNull { it.number == number && it.wireType == 2 }?.byteValue

private fun List<ProtoField>.allBytes(number: Int): List<ByteArray> =
    filter { it.number == number && it.wireType == 2 }.mapNotNull { it.byteValue }

private fun List<ProtoField>.firstString(number: Int): String? =
    firstBytes(number)?.toString(StandardCharsets.UTF_8)

private fun List<ProtoField>.firstVarint(number: Int): Long? =
    firstOrNull { it.number == number && it.wireType == 0 }?.numberValue
