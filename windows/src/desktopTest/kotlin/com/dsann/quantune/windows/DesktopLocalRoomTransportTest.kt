package com.dsann.quantune.windows

import java.io.BufferedReader
import java.io.IOException
import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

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

}
