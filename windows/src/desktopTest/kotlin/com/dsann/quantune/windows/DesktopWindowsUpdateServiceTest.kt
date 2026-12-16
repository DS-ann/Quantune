package com.dsann.quantune.windows

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class DesktopWindowsUpdateServiceTest {
    private val bundleDigest = "0123456789abcdef".repeat(4)

    @Test
    fun ignoresAndroidReleasesAndPrereleasesAndFindsNewestWindowsInstallerBundle() {
        val payload = """
            [
              {"tag_name":"v2.7.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/v2.7.0","draft":false,"prerelease":false},
              {"tag_name":"windows-v0.3.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.3.0","draft":false,"prerelease":true},
              {"tag_name":"windows-v0.2.9","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.2.9","draft":false,"prerelease":false,
               "assets":[
                 {"name":"Quantune-Windows-0.2.9-Installers.zip","browser_download_url":"https://github.com/DS-ann/Quantune/releases/download/windows-v0.2.9/Quantune-Windows-0.2.9-Installers.zip","digest":"sha256:$bundleDigest"}
               ]},
              {"tag_name":"windows-v0.3.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.3.0","draft":false,"prerelease":false,
               "assets":[
                 {"name":"Quantune-Windows-0.3.0-Installers.zip","browser_download_url":"https://github.com/DS-ann/Quantune/releases/download/windows-v0.3.0/Quantune-Windows-0.3.0-Installers.zip","digest":"sha256:$bundleDigest"}
               ]}
            ]
        """.trimIndent()

        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.2.0")
        assertTrue(result.updateAvailable)
        assertEquals("0.3.0", result.latestVersion)
        assertEquals("https://github.com/DS-ann/Quantune/releases/tag/windows-v0.3.0", result.releaseUrl)
        assertEquals("Quantune-Windows-0.3.0-Installers.zip", result.installerAssetName)
        assertEquals(
            "https://github.com/DS-ann/Quantune/releases/download/windows-v0.3.0/Quantune-Windows-0.3.0-Installers.zip",
            result.installerUrl
        )
        assertEquals(bundleDigest, result.installerSha256)
    }

    @Test
    fun treatsCurrentVersionAsUpToDate() {
        val payload = """
            [{
              "tag_name":"windows-v0.2.0",
              "html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.2.0",
              "draft":false,
              "prerelease":false,
              "assets":[
                {"name":"Quantune-Windows-0.2.0-Installers.zip","browser_download_url":"https://github.com/DS-ann/Quantune/releases/download/windows-v0.2.0/Quantune-Windows-0.2.0-Installers.zip","digest":"sha256:$bundleDigest"}
              ]
            }]
        """.trimIndent()
        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.2.0")
        assertFalse(result.updateAvailable)
        assertTrue(result.message.contains("up to date"))
    }

    @Test
    fun reportsWhenNoWindowsInstallerBundleHasBeenPublished() {
        val result = DesktopWindowsUpdateService.parseReleaseList("[]", "0.2.0")
        assertFalse(result.updateAvailable)
        assertNull(result.latestVersion)
        assertTrue(result.message.contains("No stable Windows installer bundle"))
    }

    @Test
    fun ignoresMalformedOrUntrustedReleaseLinks() {
        val payload = """
            [
              {"tag_name":"windows-v9.0.0","html_url":"https://example.invalid/releases/windows-v9.0.0","draft":false,"prerelease":false,
               "assets":[{"name":"Quantune-Windows-9.0.0-Installers.zip","browser_download_url":"https://example.invalid/Quantune-Windows-9.0.0-Installers.zip","digest":"sha256:$bundleDigest"}]},
              {"tag_name":"windows-v9.0","html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v9.0","draft":false,"prerelease":false}
            ]
        """.trimIndent()
        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.2.0")
        assertNull(result.latestVersion)
        assertFalse(result.updateAvailable)
    }

    @Test
    fun ignoresReleasesWithoutGitHubSha256Digest() {
        val payload = """
            [{
              "tag_name":"windows-v0.4.0",
              "html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.4.0",
              "draft":false,
              "prerelease":false,
              "assets":[
                {"name":"Quantune-Windows-0.4.0-Installers.zip","browser_download_url":"https://github.com/DS-ann/Quantune/releases/download/windows-v0.4.0/Quantune-Windows-0.4.0-Installers.zip"}
              ]
            }]
        """.trimIndent()
        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.3.0")
        assertNull(result.latestVersion)
        assertFalse(result.updateAvailable)
    }

    @Test
    fun rejectsReleaseAssetUrlsOutsideTheOfficialDownloadPath() {
        val payload = """
            [{
              "tag_name":"windows-v0.4.0",
              "html_url":"https://github.com/DS-ann/Quantune/releases/tag/windows-v0.4.0",
              "draft":false,
              "prerelease":false,
              "assets":[
                {"name":"Quantune-Windows-0.4.0-Installers.zip","browser_download_url":"https://example.invalid/Quantune-Windows-0.4.0-Installers.zip","digest":"sha256:$bundleDigest"}
              ]
            }]
        """.trimIndent()
        val result = DesktopWindowsUpdateService.parseReleaseList(payload, "0.3.0")
        assertNull(result.latestVersion)
        assertFalse(result.updateAvailable)
    }

    @Test
    fun extractsExactlyTheVersionedExeAndMsiAndReturnsTheMsiForUpdate() {
        val root = Files.createTempDirectory("quantune-installer-bundle-test-").toFile()
        try {
            val version = "0.8.1"
            val archive = File(root, "installer.zip")
            val exeName = "Quantune-Windows-$version.exe"
            val msiName = "Quantune-Windows-$version.msi"
            writeZip(archive, mapOf(exeName to byteArrayOf(1, 2, 3), msiName to byteArrayOf(4, 5, 6)))

            val destination = File(root, "Downloads")
            val returned = DesktopWindowsUpdateService.extractInstallerBundle(archive, version, destination)

            assertEquals(msiName, returned.name)
            assertEquals(byteArrayOf(1, 2, 3).toList(), File(destination, exeName).readBytes().toList())
            assertEquals(byteArrayOf(4, 5, 6).toList(), returned.readBytes().toList())
            assertEquals(setOf(exeName, msiName), destination.listFiles()?.map { it.name }?.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnexpectedZipEntriesAndPathTraversal() {
        val root = Files.createTempDirectory("quantune-installer-zip-security-test-").toFile()
        try {
            val version = "0.8.1"
            val exeName = "Quantune-Windows-$version.exe"
            val msiName = "Quantune-Windows-$version.msi"

            val unexpected = File(root, "unexpected.zip")
            writeZip(unexpected, mapOf(exeName to byteArrayOf(1), msiName to byteArrayOf(2), "notes.txt" to byteArrayOf(3)))
            assertFailsWith<IllegalArgumentException> {
                DesktopWindowsUpdateService.extractInstallerBundle(unexpected, version, File(root, "out1"))
            }

            val traversal = File(root, "traversal.zip")
            writeZip(traversal, linkedMapOf("../Quantune-Windows-$version.exe" to byteArrayOf(1), msiName to byteArrayOf(2)))
            assertFailsWith<IllegalArgumentException> {
                DesktopWindowsUpdateService.extractInstallerBundle(traversal, version, File(root, "out2"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsBundlesMissingEitherInstaller() {
        val root = Files.createTempDirectory("quantune-installer-missing-test-").toFile()
        try {
            val version = "0.8.1"
            val archive = File(root, "missing.zip")
            writeZip(archive, mapOf("Quantune-Windows-$version.msi" to byteArrayOf(1, 2)))
            assertFailsWith<IllegalArgumentException> {
                DesktopWindowsUpdateService.extractInstallerBundle(archive, version, File(root, "out"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun writeZip(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
}
