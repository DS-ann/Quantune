package com.dsann.music.ui.player

import com.dsann.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizedKaraokeSweepTest {

    @Test
    fun overlappingRapWordTimingDoesNotBlockLaterVisualWords() {
        val spans = buildKaraokeWordSpans(
            text = "one two three",
            words = listOf(
                // The provider reports an overlong first word that overlaps the next
                // two syllables. The visual sweep must still follow their onsets.
                LyricWord("one", 1_000L, 900L, 0..2),
                LyricWord("two", 1_100L, 500L, 4..6),
                LyricWord("three", 1_250L, 100L, 8..12)
            )
        )

        assertEquals(1.5f, calculateSungTextOffset(spans, 1_050L), 0.001f)
        assertEquals(4f, calculateSungTextOffset(spans, 1_100L), 0.001f)
        assertEquals(5.5f, calculateSungTextOffset(spans, 1_175L), 0.001f)
        assertEquals(13f, calculateSungTextOffset(spans, 1_350L), 0.001f)
    }

    @Test
    fun keepsTimedSyllablesInsideAnUnspacedWordAsSeparateRanges() {
        val spans = buildKaraokeWordSpans(
            text = "unbreakable",
            words = listOf(
                LyricWord("un", 1_000L, 100L, 0..1),
                LyricWord("break", 1_100L, 200L, 2..6),
                LyricWord("able", 1_300L, 200L, 7..10)
            )
        )

        assertEquals(3, spans.size)
        assertEquals(2, spans[0].endOffsetExclusive)
        assertEquals(7, spans[1].endOffsetExclusive)
        assertEquals(11, spans[2].endOffsetExclusive)
        assertEquals(4.5f, calculateSungTextOffset(spans, 1_200L), 0.001f)
        assertEquals(9f, calculateSungTextOffset(spans, 1_400L), 0.001f)
        assertEquals(11f, calculateSungTextOffset(spans, 1_500L), 0.001f)
    }

    @Test
    fun parenthesizedSmallTextUsesItsOriginalCharacterOffset() {
        val displayText = "(adlib one two) "
        val originalLine = "Main $displayText"
        val bracketStart = originalLine.indexOf('(')
        val spans = buildKaraokeWordSpans(
            text = displayText,
            wordOffset = bracketStart,
            words = listOf(
                LyricWord("adlib", 1_000L, 150L, 6..10),
                LyricWord("one", 1_150L, 150L, 12..14),
                LyricWord("two", 1_300L, 150L, 16..18)
            )
        )

        assertEquals(3, spans.size)
        assertEquals(1, spans.first().startOffset)
        assertEquals(displayText.length - 1, spans.last().endOffsetExclusive)
        assertEquals(
            (displayText.length - 1).toFloat(),
            calculateSungTextOffset(spans, 1_450L),
            0.001f
        )
    }

    @Test
    fun wordSweepTracksProviderTimeLinearlyThroughTheFinalWord() {
        val spans = buildKaraokeWordSpans(
            text = "Hello",
            words = listOf(LyricWord("Hello", 1_000L, 500L, 0..4))
        )

        assertEquals(0f, calculateSungTextOffset(spans, 1_000L), 0.001f)
        assertEquals(0.5f, calculateSungTextOffset(spans, 1_050L), 0.001f)
        assertEquals(2.5f, calculateSungTextOffset(spans, 1_250L), 0.001f)
        assertEquals(4.5f, calculateSungTextOffset(spans, 1_450L), 0.001f)
        assertEquals(5f, calculateSungTextOffset(spans, 1_500L), 0.001f)
    }

    @Test
    fun completesFinalGlyphBeforeFastNextLineHandoffEvenWhenWordDurationOverlaps() {
        val spans = buildKaraokeWordSpans(
            text = "lastword!",
            words = listOf(LyricWord("lastword", 1_000L, 900L, 0..7))
        )

        // The next line owns the visual handoff at 1,300ms although the provider
        // reports this final word ending at 1,900ms. Finish before the handoff.
        assertEquals(9f, calculateSungTextOffset(spans, 1_220L, 1_300L), 0.001f)
        assertEquals(9f, calculateSungTextOffset(spans, 1_300L, 1_300L), 0.001f)
    }

    @Test
    fun completesFinalGlyphBeforeRoundedPlaybackTimestampReachesWordEnd() {
        val spans = buildKaraokeWordSpans(
            text = "Finish!",
            words = listOf(LyricWord("Finish", 1_000L, 500L, 0..5))
        )

        // A 500ms word gets a 41ms completion window. This covers sampled clocks
        // that jump over the exact end timestamp before the next lyric row is drawn.
        assertEquals(7f, calculateSungTextOffset(spans, 1_459L), 0.001f)
    }

    @Test
    fun calculatesFractionalCharacterFrontierAcrossWords() {
        val spans = buildKaraokeWordSpans(
            text = "Hello world",
            words = listOf(
                LyricWord("Hello", 1_000L, 500L, 0..4),
                LyricWord("world", 1_600L, 500L, 6..10)
            )
        )

        assertEquals(0f, calculateSungTextOffset(spans, 999L), 0.001f)
        assertEquals(2.5f, calculateSungTextOffset(spans, 1_250L), 0.001f)
        assertEquals(5f, calculateSungTextOffset(spans, 1_500L), 0.001f)
        assertEquals(8.5f, calculateSungTextOffset(spans, 1_850L), 0.001f)
        assertEquals(11f, calculateSungTextOffset(spans, 2_100L), 0.001f)
    }

    @Test
    fun completesAnUnderReportedFinalWordAndItsPunctuation() {
        val spans = buildKaraokeWordSpans(
            text = "Hello world!",
            words = listOf(
                LyricWord("Hello", 1_000L, 500L, 0..4),
                // Simulate a provider whose final range stops one glyph early.
                LyricWord("worl", 1_600L, 500L, 6..9)
            )
        )

        assertEquals(12, spans.last().endOffsetExclusive)
        assertEquals(12f, calculateSungTextOffset(spans, 2_100L), 0.001f)
    }

    @Test
    fun resolvesMissingProviderRangesByRememberingWordOffsets() {
        val spans = buildKaraokeWordSpans(
            text = "Hello world",
            words = listOf(
                LyricWord("Hello", 1_000L, 500L),
                LyricWord("world", 1_500L, 500L)
            )
        )

        assertEquals(2, spans.size)
        assertEquals(0, spans[0].startOffset)
        assertEquals(5, spans[0].endOffsetExclusive)
        assertEquals(6, spans[1].startOffset)
        assertEquals(11, spans[1].endOffsetExclusive)
        assertEquals(11f, calculateSungTextOffset(spans, 2_000L), 0.001f)
    }

    @Test
    fun offsetsBracketTextRangesToItsLocalLayout() {
        val spans = buildKaraokeWordSpans(
            text = "voice",
            words = listOf(LyricWord("voice", 2_000L, 400L, 8..12)),
            wordOffset = 8
        )

        assertEquals(1, spans.size)
        assertEquals(0, spans.single().startOffset)
        assertEquals(5, spans.single().endOffsetExclusive)
        assertEquals(2.5f, calculateSungTextOffset(spans, 2_200L), 0.001f)
    }

    @Test
    fun completesFinalWordBeforeDisplayOnlyTrailingSpace() {
        val displayText = "We keep singing "
        val spans = buildKaraokeWordSpans(
            text = displayText,
            words = listOf(
                LyricWord("We", 1_000L, 200L, 0..1),
                LyricWord("keep", 1_250L, 300L, 3..6),
                LyricWord("singing", 1_600L, 400L, 8..14)
            )
        )

        assertEquals(15, spans.last().endOffsetExclusive)
        assertEquals(15f, calculateSungTextOffset(spans, 2_000L), 0.001f)
    }

    @Test
    fun completesSupplementaryUnicodeFinalGlyph() {
        val displayText = "Sing 🚀 "
        val spans = buildKaraokeWordSpans(
            text = displayText,
            words = listOf(
                LyricWord("Sing", 1_000L, 300L, 0..3),
                LyricWord("🚀", 1_400L, 400L, 5..6)
            )
        )

        assertEquals(displayText.indexOfLast { !it.isWhitespace() } + 1, spans.last().endOffsetExclusive)
        assertEquals(7f, calculateSungTextOffset(spans, 1_800L), 0.001f)
    }

    @Test
    fun ignoresWordsWithoutVisibleTextRanges() {
        val spans = buildKaraokeWordSpans(
            text = "",
            words = listOf(LyricWord("word", 1_000L, 500L))
        )

        assertTrue(spans.isEmpty())
        assertEquals(0f, calculateSungTextOffset(spans, 1_500L), 0.001f)
    }
    @Test
    fun rejectsDefaultOneCharacterRangeWhenItPointsAtAnotherWord() {
        val spans = buildKaraokeWordSpans(
            text = "I am ready",
            words = listOf(
                LyricWord("I", 1_000L, 200L),
                LyricWord("am", 1_250L, 250L),
                LyricWord("ready", 1_600L, 500L, 0..0)
            )
        )

        assertEquals(3, spans.size)
        assertEquals(0, spans[0].startOffset)
        assertEquals(2, spans[1].startOffset)
        assertEquals(5, spans[2].startOffset)
        assertEquals(10f, calculateSungTextOffset(spans, 2_100L), 0.001f)
    }

    @Test
    fun rejectsExplicitRangeThatDoesNotMatchItsWordText() {
        val spans = buildKaraokeWordSpans(
            text = "Sing this song",
            words = listOf(
                LyricWord("Sing", 1_000L, 300L, 0..3),
                LyricWord("this", 1_400L, 300L, 5..8),
                LyricWord("song", 1_800L, 300L, 5..8)
            )
        )

        assertEquals(3, spans.size)
        assertEquals(10, spans[2].startOffset)
        assertEquals(14, spans[2].endOffsetExclusive)
    }

    @Test
    fun doesNotInventAHighlightForUnmatchedProviderText() {
        val spans = buildKaraokeWordSpans(
            text = "The displayed lyric",
            words = listOf(LyricWord("unrelated", 1_000L, 500L))
        )

        assertTrue(spans.isEmpty())
        assertEquals(0f, calculateSungTextOffset(spans, 2_000L), 0.001f)
    }

    @Test
    fun resolvesFinalWordWhenProviderPunctuationDiffersFromDisplayedText() {
        val spans = buildKaraokeWordSpans(
            text = "we don't stop!",
            words = listOf(
                LyricWord("we", 1_000L, 200L),
                LyricWord("dont", 1_250L, 400L)
            )
        )

        assertEquals(2, spans.size)
        assertEquals(3, spans[1].startOffset)
        assertEquals(8, spans[1].endOffsetExclusive)
        assertEquals(8f, calculateSungTextOffset(spans, 1_650L), 0.001f)
    }

    @Test
    fun supportsCaseDifferencesWhenResolvingMissingRanges() {
        val spans = buildKaraokeWordSpans(
            text = "HELLO WORLD",
            words = listOf(
                LyricWord("hello", 1_000L, 300L),
                LyricWord("world", 1_400L, 300L)
            )
        )

        assertEquals(2, spans.size)
        assertEquals(0, spans[0].startOffset)
        assertEquals(6, spans[1].startOffset)
    }

}
