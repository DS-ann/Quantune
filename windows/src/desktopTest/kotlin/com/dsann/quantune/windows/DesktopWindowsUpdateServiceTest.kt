package com.dsann.quantune.windows

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopWindowsUpdateServiceTest {
    @Test
    fun ignoresAndroidReleasesAndPrereleasesAndFindsNewestWindowsRelease() {
        val payload = """
            [
              {"tag_name":"v2.7.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/v2.7.0","draft":false,"prerelease":false},
              {"tag_name":"windows-v0.3.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.3.0","draft":false,"prerelease":true},
              {"tag_name":"windows-v0.2.9","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.2.9","draft":false,"prerelease":false},
              {"tag_name":"windows-v0.3.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.3.0","draft":false,"prerelease":false}
            ]
        """.trimIndent()

        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.2.0")
        assertTrue(result.updateAvailable)
        assertEquals("0.3.0", result.latestVersion)
        assertEquals("https://github.com/DS-ann/Quantune/releases/tag/windows-v0.3.0", result.releaseUrl)
    }

    @Test
    fun treatsCurrentVersionAsUpToDate() {
        val payload = """
            [{"tag_name":"windows-v0.2.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.2.0","draft":false,"prerelease":false}]
        """.trimIndent()
        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.2.0")
        assertFalse(result.updateAvailable)
        assertTrue(result.message.contains("up to date"))
    }

    @Test
    fun reportsWhenNoWindowsReleaseHasBeenPublished() {
        val result = DesktopWindowsUpdateService.parseReleaseList("[]", "0.2.0")
        assertFalse(result.updateAvailable)
        assertNull(result.latestVersion)
        assertTrue(result.message.contains("No stable Windows release"))
    }

    @Test
    fun ignoresMalformedOrUntrustedReleaseLinks() {
        val payload = """
            [
              {"tag_name":"windows-v9.0.0","html_url":"https://example.invalid/releases/windows-v9.0.0","draft":false,"prerelease":false},
              {"tag_name":"windows-v9.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v9.0","draft":false,"prerelease":false}
            ]
        """.trimIndent()
        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.2.0")
        assertNull(result.latestVersion)
        assertFalse(result.updateAvailable)
    }
}
