package com.dsann.quantune.windows

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopLyricsServiceTest {
    @Test
    fun parsesAndSortsMultipleLrcTimestampsWithFractionalPrecision() {
        val lines = DesktopLyricsService().parseLrc(
            """
            [ti:Night Drive]
            [ar:Sample Artist]
            [00:02.50][00:01.25]Repeated lyric
            [01:03.007]Three-digit fraction
            [00:04]Whole second
            [00:99]Invalid seconds
            [00:05.0]
            """.trimIndent()
        )

        assertEquals(listOf(1_250L, 2_500L, 4_000L, 63_007L), lines.map { it.startTimeMs })
        assertEquals(
            listOf("Repeated lyric", "Repeated lyric", "Whole second", "Three-digit fraction"),
            lines.map { it.content }
        )
        assertTrue(lines.all { !it.isWordByWord && it.words.isEmpty() })
    }

    @Test
    fun ignoresMetadataAndMalformedLines() {
        val lines = DesktopLyricsService().parseLrc(
            """
            [ti:Title]
            [ar:Artist]
            not a lyric timestamp
            [00:01]   
            [00:aa]Broken timestamp
            """.trimIndent()
        )
        assertTrue(lines.isEmpty())
    }
}
