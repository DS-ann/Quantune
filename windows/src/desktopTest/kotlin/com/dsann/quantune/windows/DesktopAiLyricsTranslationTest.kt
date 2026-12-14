package com.dsann.quantune.windows

import com.dsann.music.data.lyrics.LyricLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopAiLyricsTranslationTest {
    @Test
    fun parsesProviderJsonAndPreservesBlankLines() {
        val parsed = DesktopAiLyricsTranslationService.parseTranslatedLines(
            """{"lines":["প্রথম লাইন","","তৃতীয় লাইন"]}""",
            3
        )
        assertEquals(listOf("প্রথম লাইন", "", "তৃতীয় লাইন"), parsed)
    }

    @Test
    fun extractsJsonFromMarkdownAndPadsMissingLines() {
        val parsed = DesktopAiLyricsTranslationService.parseTranslatedLines(
            "Here is the result:\n\u0060\u0060\u0060json\n{\"lines\":[\"One\",\"Two\"]}\n\u0060\u0060\u0060",
            3
        )
        assertEquals(listOf("One", "Two", ""), parsed)
    }

    @Test
    fun mapsTranslatedTextWithoutChangingSynchronizationTimes() {
        val source = listOf(
            LyricLine(startTimeMs = 1_250L, content = "Hello"),
            LyricLine(startTimeMs = 5_400L, content = "World")
        )
        val translated = DesktopAiLyricsTranslationService.mapToSyncedLines(
            source,
            "নমস্কার\nপৃথিবী"
        )
        assertEquals(listOf(1_250L, 5_400L), translated.map { it.startTimeMs })
        assertEquals(listOf("নমস্কার", "পৃথিবী"), translated.map { it.content })
        assertTrue(translated.none { it.isWordByWord || it.words.isNotEmpty() })
    }

    @Test
    fun mapsKnownDeepLLanguageNames() {
        assertEquals("BN", DesktopAiLyricsTranslationService.deepLLanguageCode("Bengali"))
        assertEquals("HI", DesktopAiLyricsTranslationService.deepLLanguageCode("Hindi"))
        assertEquals("EN-GB", DesktopAiLyricsTranslationService.deepLLanguageCode("English (UK)"))
    }
}
