package com.dsann.quantune.windows

import com.google.gson.JsonObject
import java.io.BufferedReader
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLocalRoomTransportTest {
    @Test
    fun readsMultipleLinesAndNormalizesCrLf() {
        val reader = BufferedReader(StringReader("join\r\nchat\n"))
        assertEquals("join", readBoundedProtocolLine(reader, 8))
        assertEquals("chat", readBoundedProtocolLine(reader, 8))
        assertNull(readBoundedProtocolLine(reader, 8))
    }

    @Test
    fun acceptsLineExactlyAtConfiguredLimit() {
        val reader = BufferedReader(StringReader("123456\n"))
        assertEquals("123456", readBoundedProtocolLine(reader, 6))
    }

    @Test
    fun rejectsOversizedLine() {
        val reader = BufferedReader(StringReader("1234567\n"))
        assertFailsWith<IOException> { readBoundedProtocolLine(reader, 6) }
    }

    @Test
    fun returnsFinalLineWhenPeerClosesWithoutNewline() {
        val reader = BufferedReader(StringReader("final-message"))
        assertEquals("final-message", readBoundedProtocolLine(reader, 20))
        assertNull(readBoundedProtocolLine(reader, 20))
    }
    @Test
    fun advertisesTheAndroidCompatibleDnsSdServiceType() {
        assertEquals("_dsmusic-listen._tcp.local.", DesktopLocalRoomTransport.SERVICE_TYPE)
    }

    @Test
    fun approvalEnvelopeIncludesAndroidExpectedIdentityStateAndChatHistory() {
        val state = JsonObject().apply {
            addProperty("type", "playback")
            addProperty("action", "play")
            addProperty("positionMs", 4200L)
            addProperty("isPlaying", true)
        }
        val historyEntry = JsonObject().apply {
            addProperty("type", "chat_message")
            addProperty("id", "chat-1")
            addProperty("senderId", "host-1")
            addProperty("senderName", "Host")
            addProperty("text", "Welcome")
            addProperty("timestampMs", 1234L)
        }
        val approval = buildLocalRoomApprovalMessage(
            pin = "123456",
            hostName = "Host",
            userId = "guest-1",
            users = listOf("Host (host)", "Guest"),
            state = state,
            chatHistory = listOf(historyEntry)
        )
        assertEquals("approved", approval.get("type").asString)
        assertEquals("123456", approval.get("pin").asString)
        assertEquals("Host", approval.get("hostName").asString)
        assertEquals("guest-1", approval.get("userId").asString)
        assertEquals(2, approval.getAsJsonArray("users").size())
        assertEquals(1, approval.getAsJsonArray("chatHistory").size())
        assertEquals("chat-1", approval.getAsJsonArray("chatHistory")[0].asJsonObject.get("id").asString)
        assertEquals("play", approval.getAsJsonObject("state").get("action").asString)
    }

    @Test
    fun localRoomLoopbackHandshakeTransfersApprovalHistoryAndPlaybackMessages() {
        val host = DesktopLocalRoomTransport()
        val guest = DesktopLocalRoomTransport()
        val approved = CountDownLatch(1)
        val guestChatSent = CountDownLatch(1)
        val guestPlaybackReceived = CountDownLatch(1)
        val approvedPayload = AtomicReference<JsonObject?>()
        val hostPeerMessage = AtomicReference<JsonObject?>()
        val guestPlayback = AtomicReference<JsonObject?>()

        val initialState = JsonObject().apply {
            addProperty("type", "playback")
            addProperty("action", "play")
            addProperty("positionMs", 7_500L)
            addProperty("isPlaying", true)
            add("track", JsonObject().apply {
                addProperty("id", "track-1")
                addProperty("title", "Test track")
            })
        }
        val history = JsonObject().apply {
            addProperty("type", "chat_message")
            addProperty("id", "history-1")
            addProperty("senderId", "host")
            addProperty("senderName", "Host")
            addProperty("text", "Welcome to the room")
            addProperty("timestampMs", 1234L)
        }

        host.onJoinRequest = { peerId, peerName ->
            host.approve(peerId, listOf("Host (host)", peerName), initialState, listOf(history))
        }
        host.onPeerMessage = { _, _, message ->
            hostPeerMessage.set(message)
            if (message.stringForTest("type") == "chat_send") guestChatSent.countDown()
        }
        guest.onClientApproved = { pin, hostName, userId, users, state, chatHistory ->
            approvedPayload.set(JsonObject().apply {
                addProperty("pin", pin)
                addProperty("hostName", hostName)
                addProperty("userId", userId)
                add("users", com.google.gson.JsonArray().apply { users.forEach { add(it) } })
                state?.let { add("state", it) }
                add("chatHistory", com.google.gson.JsonArray().apply { chatHistory.forEach { add(it) } })
            })
            approved.countDown()
        }
        guest.onClientMessage = { message ->
            guestPlayback.set(message)
            if (message.stringForTest("type") == "playback") guestPlaybackReceived.countDown()
        }

        try {
            val room = host.host("Host").copy(hostAddress = "127.0.0.1")
            guest.join(room, "Guest")

            assertTrue(approved.await(8, TimeUnit.SECONDS), "Guest did not receive host approval.")
            val approval = approvedPayload.get()
            assertEquals(room.pin, approval?.get("pin")?.asString)
            assertEquals("Host", approval?.get("hostName")?.asString)
            assertEquals("play", approval?.getAsJsonObject("state")?.get("action")?.asString)
            assertEquals("history-1", approval?.getAsJsonArray("chatHistory")?.get(0)?.asJsonObject?.get("id")?.asString)
            assertEquals(2, approval?.getAsJsonArray("users")?.size())

            guest.sendGuest(JsonObject().apply {
                addProperty("type", "chat_send")
                addProperty("text", "Hello host")
            })
            assertTrue(guestChatSent.await(5, TimeUnit.SECONDS), "Host did not receive the guest chat message.")
            assertEquals("Hello host", hostPeerMessage.get()?.get("text")?.asString)

            host.broadcast(JsonObject().apply {
                addProperty("type", "playback")
                addProperty("action", "pause")
                addProperty("positionMs", 8000L)
                addProperty("isPlaying", false)
            })
            assertTrue(guestPlaybackReceived.await(5, TimeUnit.SECONDS), "Guest did not receive host playback state.")
            assertEquals("pause", guestPlayback.get()?.get("action")?.asString)
        } finally {
            guest.close()
            host.close()
        }
    }

    private fun JsonObject.stringForTest(key: String): String? =
        runCatching { get(key)?.takeIf { !it.isJsonNull }?.asString }.getOrNull()

}
