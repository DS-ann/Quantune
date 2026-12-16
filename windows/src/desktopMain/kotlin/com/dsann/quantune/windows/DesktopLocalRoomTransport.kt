package com.dsann.quantune.windows

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

data class DesktopDiscoveredLocalRoom(
    val serviceName: String,
    val hostAddress: String,
    val port: Int,
    val pin: String = ""
) {
    val endpoint: String get() = "$hostAddress:$port"
}

/**
 * Direct LAN transport for Listen Together. It uses a six-digit host PIN,
 * per-peer approval and DNS-SD (mDNS) discovery. It does not need a relay server.
 */
internal class DesktopLocalRoomTransport : AutoCloseable {
    companion object {
        internal const val SERVICE_TYPE = "_dsmusic-listen._tcp.local."
        private const val MAX_LINE_CHARS = 128 * 1024
        private const val MAX_ROOM_PEERS = 12
        private const val SOCKET_READ_TIMEOUT_MS = 120_000
    }

    private data class Peer(
        val id: String,
        val name: String,
        val socket: Socket,
        val reader: BufferedReader,
        val writer: BufferedWriter,
        @Volatile var approved: Boolean = false
    )

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "Quantune local room").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    private val peers = ConcurrentHashMap<String, Peer>()
    private val pendingPeers = ConcurrentHashMap<String, Peer>()
    private val discovered = ConcurrentHashMap<String, DesktopDiscoveredLocalRoom>()
    private val peerAttempts = ConcurrentHashMap<String, java.util.ArrayDeque<Long>>()
    private val peerSlots = Semaphore(MAX_ROOM_PEERS)
    private val connectionSlots = Semaphore(MAX_ROOM_PEERS + 8)

    @Volatile private var server: ServerSocket? = null
    @Volatile private var client: Socket? = null
    @Volatile private var clientWriter: BufferedWriter? = null
    @Volatile private var clientReader: BufferedReader? = null
    @Volatile private var jmdns: JmDNS? = null
    @Volatile private var registration: ServiceInfo? = null
    @Volatile private var discoveryListener: ServiceListener? = null
    @Volatile private var expectedPin: String? = null
    @Volatile private var localHostName: String = "Host"
    @Volatile private var localRole: String = "NONE"

    var onJoinRequest: ((id: String, name: String) -> Unit)? = null
    var onPeerMessage: ((id: String, name: String, message: JsonObject) -> Unit)? = null
    var onClientMessage: ((JsonObject) -> Unit)? = null
    var onClientApproved: ((pin: String, hostName: String, userId: String, users: List<String>, initialState: JsonObject?, chatHistory: List<JsonObject>) -> Unit)? = null
    var onClientDisconnected: (() -> Unit)? = null
    var onDiscoveryChanged: ((List<DesktopDiscoveredLocalRoom>) -> Unit)? = null
    var onDiscoveryStatus: ((String) -> Unit)? = null

    fun host(username: String): DesktopDiscoveredLocalRoom {
        stop()
        val name = username.trim().take(32).ifBlank { "Listener" }
        val pin = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        val listen = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        expectedPin = pin
        localHostName = name
        localRole = "HOST"
        server = listen
        running.set(true)

        val hostAddress = findLocalIpv4Address() ?: "127.0.0.1"
        val info = DesktopDiscoveredLocalRoom("Quantune $pin", hostAddress, listen.localPort, pin)
        executor.execute {
            try {
                val service = ensureJmDns().also { dns ->
                    val properties = mapOf("protocol" to "1")
                    val serviceInfo = ServiceInfo.create(
                        SERVICE_TYPE,
                        "Quantune ${pin.takeLast(4)}",
                        listen.localPort,
                        0,
                        0,
                        properties
                    )
                    registration = serviceInfo
                    dns.registerService(serviceInfo)
                }
            } catch (_: Exception) { }
        }

        executor.execute {
            while (running.get() && !listen.isClosed) {
                val socket = try {
                    listen.accept()
                } catch (_: Exception) {
                    break
                }
                if (!connectionSlots.tryAcquire()) {
                    runCatching { socket.close() }
                    continue
                }
                try {
                    executor.execute {
                        try {
                            acceptPeer(socket, name)
                        } finally {
                            connectionSlots.release()
                        }
                    }
                } catch (_: Exception) {
                    connectionSlots.release()
                    runCatching { socket.close() }
                }
            }
        }
        return info
    }

    private fun allowPeerAttempt(socket: Socket): Boolean {
        val address = socket.inetAddress?.hostAddress ?: "unknown"
        val attempts = peerAttempts.computeIfAbsent(address) { java.util.ArrayDeque() }
        val now = System.currentTimeMillis()
        synchronized(attempts) {
            while (attempts.peekFirst()?.let { now - it > 60_000L } == true) {
                attempts.removeFirst()
            }
            if (attempts.size >= 10) return false
            attempts.addLast(now)
            return true
        }
    }

    private fun acceptPeer(socket: Socket, hostName: String) {
        var acquiredPeerSlot = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 15_000
            if (!allowPeerAttempt(socket)) {
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                write(writer, JsonObject().apply {
                    addProperty("type", "rejected")
                    addProperty("message", "Too many join attempts from this device. Try again later.")
                })
                return
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val line = readBoundedProtocolLine(reader, MAX_LINE_CHARS) ?: return
            val join = JsonParser.parseString(line).asJsonObject
            val pin = expectedPin
            if (!running.get() || localRole != "HOST" || pin.isNullOrBlank() ||
                join.string("type") != "join" || join.string("pin") != pin
            ) {
                write(writer, JsonObject().apply {
                    addProperty("type", "rejected")
                    addProperty("message", "The room PIN is incorrect or the host is no longer available.")
                })
                return
            }
            if (!peerSlots.tryAcquire()) {
                write(writer, JsonObject().apply {
                    addProperty("type", "rejected")
                    addProperty("message", "This room is full. Try again later.")
                })
                return
            }
            acquiredPeerSlot = true
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            val peerId = UUID.randomUUID().toString()
            val peerName = join.string("name").orEmpty().trim().take(32).ifBlank { "Listener" }
            val peer = Peer(peerId, peerName, socket, reader, writer)
            pendingPeers[peerId] = peer
            onJoinRequest?.invoke(peerId, peerName)

            while (running.get() && !socket.isClosed) {
                val next = readBoundedProtocolLine(reader, MAX_LINE_CHARS) ?: break
                val message = runCatching { JsonParser.parseString(next).asJsonObject }.getOrNull() ?: continue
                when (message.string("type")) {
                    "leave" -> break
                    else -> if (peer.approved) onPeerMessage?.invoke(peer.id, peer.name, message)
                }
            }
        } catch (_: Exception) {
        } finally {
            val peer = (pendingPeers.values + peers.values).firstOrNull { it.socket === socket }
            if (peer != null) {
                pendingPeers.remove(peer.id)
                peers.remove(peer.id)
                if (peer.approved && running.get()) {
                    broadcast(JsonObject().apply {
                        addProperty("type", "user_left")
                        addProperty("name", peer.name)
                    })
                }
            }
            runCatching { socket.close() }
            if (acquiredPeerSlot) peerSlots.release()
        }
    }

    fun approve(
        peerId: String,
        users: List<String>,
        state: JsonObject?,
        chatHistory: List<JsonObject> = emptyList()
    ) {
        val peer = pendingPeers.remove(peerId) ?: return
        peer.approved = true
        peers[peerId] = peer
        write(
            peer.writer,
            buildLocalRoomApprovalMessage(
                pin = expectedPin.orEmpty(),
                hostName = localHostName,
                userId = peer.id,
                users = users,
                state = state,
                chatHistory = chatHistory
            )
        )
        broadcast(JsonObject().apply {
            addProperty("type", "user_joined")
            addProperty("name", peer.name)
        }, exceptId = peer.id)
    }

    fun reject(peerId: String, reason: String) {
        val peer = pendingPeers.remove(peerId) ?: return
        write(peer.writer, JsonObject().apply {
            addProperty("type", "rejected")
            addProperty("message", reason.take(200))
        })
        runCatching { peer.socket.close() }
    }

    fun join(room: DesktopDiscoveredLocalRoom, username: String) {
        stop()
        val name = username.trim().take(32).ifBlank { "Listener" }
        val socket = Socket()
        client = socket
        localRole = "GUEST"
        expectedPin = room.pin
        running.set(true)
        executor.execute {
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(room.hostAddress, room.port), 10_000)
                socket.soTimeout = SOCKET_READ_TIMEOUT_MS
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                clientReader = reader
                clientWriter = writer
                write(writer, JsonObject().apply {
                    addProperty("type", "join")
                    addProperty("id", UUID.randomUUID().toString())
                    addProperty("name", name)
                    addProperty("pin", room.pin)
                })
                var approved = false
                while (running.get() && !socket.isClosed) {
                    val line = readBoundedProtocolLine(reader, MAX_LINE_CHARS) ?: break
                    val message = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: continue
                    when (message.string("type")) {
                        "approved" -> {
                            approved = true
                            val usersJson = message.getAsJsonArray("users")
                            val users = usersJson?.mapNotNull { runCatching { it.asString }.getOrNull() }.orEmpty()
                            val chatHistory = message.getAsJsonArray("chatHistory")
                                ?.mapNotNull { runCatching { it.asJsonObject }.getOrNull() }
                                .orEmpty()
                            onClientApproved?.invoke(
                                message.string("pin") ?: room.pin,
                                message.string("hostName") ?: "Host",
                                message.string("userId") ?: "",
                                users,
                                message.getAsJsonObject("state"),
                                chatHistory
                            )
                        }
                        "rejected" -> {
                            onClientMessage?.invoke(message)
                            break
                        }
                        else -> if (approved) onClientMessage?.invoke(message)
                    }
                }
            } catch (error: Exception) {
                onClientMessage?.invoke(JsonObject().apply {
                    addProperty("type", "connection_error")
                    addProperty("message", error.message ?: "Could not connect to the local room.")
                })
            } finally {
                if (client === socket) {
                    client = null
                    clientWriter = null
                    clientReader = null
                    if (running.get()) onClientDisconnected?.invoke()
                }
                runCatching { socket.close() }
            }
        }
    }

    fun sendGuest(message: JsonObject) {
        clientWriter?.let { write(it, message) }
    }

    fun sendPeer(peerId: String, message: JsonObject) {
        peers[peerId]?.let { write(it.writer, message) }
    }

    fun broadcast(message: JsonObject, exceptId: String? = null) {
        peers.values.filterNot { it.id == exceptId }.forEach { write(it.writer, message) }
    }

    fun discover() {
        stopDiscoveryOnly()
        discovered.clear()
        onDiscoveryChanged?.invoke(emptyList())
        onDiscoveryStatus?.invoke("Searching this Wi-Fi network for Quantune rooms…")
        executor.execute {
            try {
                val dns = ensureJmDns()
                val listener = object : ServiceListener {
                    override fun serviceAdded(event: ServiceEvent) {
                        dns.requestServiceInfo(event.type, event.name, 2_500)
                    }
                    override fun serviceRemoved(event: ServiceEvent) {
                        discovered.remove(event.name)
                        publishDiscovered()
                    }
                    override fun serviceResolved(event: ServiceEvent) {
                        val info = event.info
                        val address = info.inet4Addresses.firstOrNull()?.hostAddress ?: return
                        val room = DesktopDiscoveredLocalRoom(info.name, address, info.port)
                        discovered[info.name] = room
                        publishDiscovered()
                    }
                }
                discoveryListener = listener
                dns.addServiceListener(SERVICE_TYPE, listener)
                onDiscoveryStatus?.invoke("Looking for rooms advertised by nearby Quantune devices…")
            } catch (error: Exception) {
                onDiscoveryStatus?.invoke(error.message ?: "Nearby room discovery could not start.")
            }
        }
    }

    private fun publishDiscovered() {
        val result = discovered.values.sortedBy { it.serviceName.lowercase() }
        onDiscoveryChanged?.invoke(result)
        onDiscoveryStatus?.invoke(if (result.isEmpty()) {
            "No nearby rooms found yet. Check that both PCs use the same Wi-Fi or hotspot."
        } else {
            "Found ${result.size} nearby room(s)."
        })
    }

    private fun ensureJmDns(): JmDNS {
        jmdns?.let { return it }
        return synchronized(this) {
            jmdns ?: JmDNS.create().also { jmdns = it }
        }
    }

    private fun stopDiscoveryOnly() {
        val listener = discoveryListener
        discoveryListener = null
        val dns = jmdns
        if (listener != null && dns != null) runCatching { dns.removeServiceListener(SERVICE_TYPE, listener) }
        discovered.clear()
    }

    fun stopDiscovery() {
        stopDiscoveryOnly()
        onDiscoveryChanged?.invoke(emptyList())
        onDiscoveryStatus?.invoke("Nearby room discovery stopped.")
    }

    fun stop() {
        running.set(false)
        localRole = "NONE"
        runCatching { server?.close() }
        server = null
        runCatching { clientWriter?.let { write(it, JsonObject().apply { addProperty("type", "leave") }) } }
        runCatching { client?.close() }
        client = null
        clientWriter = null
        clientReader = null
        peers.values.forEach { runCatching { it.socket.close() } }
        pendingPeers.values.forEach { runCatching { it.socket.close() } }
        peers.clear()
        pendingPeers.clear()
        peerAttempts.clear()
        stopDiscoveryOnly()
        val dns = jmdns
        val info = registration
        registration = null
        jmdns = null
        if (dns != null) {
            if (info != null) runCatching { dns.unregisterService(info) }
            runCatching { dns.close() }
        }
        expectedPin = null
    }

    private fun write(writer: BufferedWriter, json: JsonObject) {
        synchronized(writer) {
            runCatching {
                writer.write(json.toString())
                writer.newLine()
                writer.flush()
            }
        }
    }

    private fun findLocalIpv4Address(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address && !address.isLoopbackAddress &&
                    !address.isLinkLocalAddress && address.isSiteLocalAddress
                ) return@runCatching address.hostAddress
            }
        }
        null
    }.getOrNull()

    override fun close() {
        stop()
        executor.shutdownNow()
    }

    private fun JsonObject.string(key: String): String? =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asString }.getOrNull()
}

/** Reads a single protocol line without allowing an unbounded remote String allocation. */
internal fun readBoundedProtocolLine(
    reader: BufferedReader,
    maxCharacters: Int = 128 * 1024
): String? {
    require(maxCharacters > 0) { "The protocol line limit must be positive." }
    val line = StringBuilder(minOf(maxCharacters, 256))
    while (true) {
        val next = reader.read()
        if (next == -1) return if (line.isEmpty()) null else line.toString()
        if (next == '\n'.code) return line.toString().removeSuffix("\r")
        if (line.length >= maxCharacters) {
            throw IOException("A local-room message exceeded the $maxCharacters character limit.")
        }
        line.append(next.toChar())
    }
}


/** JSON approval envelope shared with the Android direct-LAN room implementation. */
internal fun buildLocalRoomApprovalMessage(
    pin: String,
    hostName: String,
    userId: String,
    users: List<String>,
    state: JsonObject?,
    chatHistory: List<JsonObject>
): JsonObject = JsonObject().apply {
    addProperty("type", "approved")
    addProperty("pin", pin)
    addProperty("hostName", hostName)
    addProperty("userId", userId)
    add("users", com.google.gson.JsonArray().apply { users.forEach { add(it) } })
    add("chatHistory", com.google.gson.JsonArray().apply { chatHistory.forEach { add(it.deepCopy()) } })
    state?.let { add("state", it.deepCopy()) }
}
