package com.dsann.quantune.windows

import java.util.prefs.Preferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DesktopAppearanceLookStoreTest {
    private fun testPreferences(): Preferences =
        Preferences.userRoot().node("quantune-tests/looks-" + java.util.UUID.randomUUID())

    @Test
    fun savesListsAppliesAndDeletesAppearanceSnapshot() {
        val prefs = testPreferences()
        try {
            prefs.put("theme_mode", "dark")
            prefs.put("appearance_preset", "Ocean")
            prefs.put("player_artwork_shape", "Circle")
            prefs.put("librarySortOrder", "TITLE")
            val store = DesktopAppearanceLookStore(prefs)
            val saved = store.save("  Night   ocean  ")

            prefs.put("theme_mode", "light")
            prefs.put("appearance_preset", "Rose")
            prefs.put("player_artwork_shape", "Square")
            prefs.put("librarySortOrder", "ARTIST")

            assertEquals("Night ocean", store.list().single().name)
            assertTrue(store.apply(saved.id) >= 3)
            assertEquals("dark", prefs.get("theme_mode", null))
            assertEquals("Ocean", prefs.get("appearance_preset", null))
            assertEquals("Circle", prefs.get("player_artwork_shape", null))
            assertEquals("ARTIST", prefs.get("librarySortOrder", null))
            assertTrue(store.delete(saved.id))
            assertTrue(store.list().isEmpty())
            assertFalse(store.delete(saved.id))
        } finally {
            prefs.removeNode()
        }
    }

    @Test
    fun savedLooksHaveIndependentSnapshots() {
        val prefs = testPreferences()
        try {
            val store = DesktopAppearanceLookStore(prefs)
            prefs.put("appearance_preset", "Violet")
            val violet = store.save("Violet")
            prefs.put("appearance_preset", "Emerald")
            val emerald = store.save("Emerald")
            assertNotEquals(violet.id, emerald.id)

            prefs.put("appearance_preset", "Rose")
            store.apply(violet.id)
            assertEquals("Violet", prefs.get("appearance_preset", null))
            store.apply(emerald.id)
            assertEquals("Emerald", prefs.get("appearance_preset", null))
        } finally {
            prefs.removeNode()
        }
    }
}
