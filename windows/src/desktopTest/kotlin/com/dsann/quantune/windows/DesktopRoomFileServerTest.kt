package com.dsann.quantune.windows

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DesktopRoomFileServerTest {
    @Test
    fun acceptsExactPrivateIpv4RoomHost() {
        val uri = validateLocalRoomDownloadUrl(
            "http://192.168.1.20:43122/abcdefghijklmnopqrstuvwxyz123456/0123456789abcdef0123456789abcdef/song.mp3",
            "192.168.1.20"
        )
        assertEquals("192.168.1.20", uri.host)
        assertEquals(43122, uri.port)
    }

    @Test
    fun rejectsDifferentPrivateAndPublicHosts() {
        listOf("192.168.1.21", "8.8.8.8").forEach { host ->
            assertFailsWith<IllegalArgumentException> {
                validateLocalRoomDownloadUrl(
                    "http://$host:43122/abcdefghijklmnopqrstuvwxyz123456/0123456789abcdef0123456789abcdef/song.mp3",
                    "192.168.1.20"
                )
            }
        }
    }

    @Test
    fun rejectsLoopbackLinkLocalAndInvalidHosts() {
        listOf("127.0.0.1", "169.254.10.2", "1.2.3.4").forEach { host ->
            assertFailsWith<IllegalArgumentException> {
                validateLocalRoomDownloadUrl(
                    "http://$host:43122/abcdefghijklmnopqrstuvwxyz123456/0123456789abcdef0123456789abcdef/song.mp3",
                    "192.168.1.20"
                )
            }
        }
    }

    @Test
    fun rejectsHttpsUserInfoQueryFragmentAndWrongPath() {
        val tail = "192.168.1.20:43122/abcdefghijklmnopqrstuvwxyz123456/0123456789abcdef0123456789abcdef/song.mp3"
        listOf(
            "https://$tail",
            "http://user@$tail",
            "http://$tail?redirect=https://example.com",
            "http://$tail#fragment",
            "http://192.168.1.20:43122/other/token/song.mp3"
        ).forEach { url ->
            assertFailsWith<IllegalArgumentException> {
                validateLocalRoomDownloadUrl(url, "192.168.1.20")
            }
        }
    }
}
