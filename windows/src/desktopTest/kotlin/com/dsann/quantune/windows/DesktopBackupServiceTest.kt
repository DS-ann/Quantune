package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import java.util.prefs.Preferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopBackupServiceTest {
    private fun testPreferences(): Preferences =
        Preferences.userRoot().node("quantune-tests/backup-" + java.util.UUID.randomUUID())

    @Test
    fun exportsAndRestoresSettingsAndNestedPlaylistData() {
        val original = testPreferences()
        val restored = testPreferences()
        val root = Files.createTempDirectory("quantune-backup-roundtrip").toFile()
        try {
            original.put("theme_mode", "dark")
            original.putFloat("ui_font_scale", 1.12f)
            original.put("library.count", "1")
            original.put("library.0", "C:\\Music\\song.mp3")
            original.node("playlists").node("mix-1").put("name", "Night Drive")
            original.node("playlists").node("mix-1").put("trackPaths", "youtube:abcdefghijk")
            original.putInt("history.count", 2)
            original.put("history.0", "youtube:abcdefghijk")
            original.put("history.1", "C:\\Music\\old.mp3")

            val archive = File(root, "quantune.qbackup")
            DesktopBackupService.export(archive, includeHistory = true, preferences = original)
            val report = DesktopBackupService.restore(archive, preferences = restored)

            assertEquals("dark", restored.get("theme_mode", null))
            assertEquals(1.12f, restored.getFloat("ui_font_scale", 0f), 0.001f)
            assertEquals("Night Drive", restored.node("playlists").node("mix-1").get("name", null))
            assertEquals(2, restored.getInt("history.count", 0))
            assertTrue(report.historyIncluded)
        } finally {
            original.removeNode()
            restored.removeNode()
            root.deleteRecursively()
        }
    }

    @Test
    fun excludesHistoryWhenUserDisablesIt() {
        val original = testPreferences()
        val restored = testPreferences()
        val root = Files.createTempDirectory("quantune-backup-no-history").toFile()
        try {
            original.put("theme_mode", "light")
            original.putInt("history.count", 1)
            original.put("history.0", "youtube:abcdefghijk")
            val archive = File(root, "quantune.qbackup")
            DesktopBackupService.export(archive, includeHistory = false, preferences = original)
            DesktopBackupService.restore(archive, restored)
            assertEquals("light", restored.get("theme_mode", null))
            assertEquals(0, restored.getInt("history.count", 0))
        } finally {
            original.removeNode()
            restored.removeNode()
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnsafeOrUnexpectedArchiveEntriesWithoutMutatingPreferences() {
        val restored = testPreferences()
        val root = Files.createTempDirectory("quantune-backup-invalid").toFile()
        try {
            restored.put("theme_mode", "preserve")
            val archive = File(root, "bad.qbackup")
            java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("../outside.txt"))
                zip.write("bad".toByteArray())
                zip.closeEntry()
            }
            assertFalse(runCatching { DesktopBackupService.restore(archive, restored) }.isSuccess)
            assertEquals("preserve", restored.get("theme_mode", null))
        } finally {
            restored.removeNode()
            root.deleteRecursively()
        }
    }
}
