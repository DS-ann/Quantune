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
}
