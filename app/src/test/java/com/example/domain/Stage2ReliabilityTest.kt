package com.example.domain

import com.example.data.model.Song
import com.example.network.KaraokeLyrics
import com.example.network.WordTiming
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Stage2ReliabilityTest {

    @Test
    fun `json extractor accepts fences and surrounding prose`() {
        assertEquals(
            """{"a":1}""",
            JsonExtractor.extractObject("Here is the result:\n```json\n{\"a\":1}\n```\nHope that helps")
        )
    }

    @Test
    fun `json extractor ignores braces inside strings`() {
        assertEquals(
            """{"lyrics":"sing } now {","title":"x"}""",
            JsonExtractor.extractObject("""pre {"lyrics":"sing } now {","title":"x"} post""")
        )
    }

    @Test
    fun `json extractor returns null for truncated response`() {
        assertNull(JsonExtractor.extractObject("""{"title":"x","lyrics":"never ends"""))
        assertNull(JsonExtractor.extractObject("no json here"))
    }

    @Test
    fun `lyrics before first section tag are kept`() {
        val sections = MusicEngine.parseLyricsIntoSections(
            "opening line\nsecond line\n[Verse 1]\nverse line"
        )
        assertEquals(2, sections.size)
        assertTrue(sections[0].text.contains("opening line"))
        assertEquals("Verse 1", sections[1].name)
    }

    private fun song(lyrics: String) = Song(
        title = "Test", genre = "Pop", mood = "Calm", language = "English",
        promptText = "", tags = "", lyrics = lyrics, coverSeed = "1"
    )

    @Test
    fun `lrc without word timings is labelled estimated`() {
        val lrc = LyricsExportManager.generateLrcContent(
            song("[Verse 1]\nhello world\nagain now")
        )
        assertTrue(lrc.contains("estimated timings"))
    }

    @Test
    fun `lrc uses real word timings for line starts`() {
        val karaoke = KaraokeLyrics(
            lyrics = "[Verse 1]\nhello world\nagain now",
            wordTimings = listOf(
                WordTiming("hello", 5_000, 5_400),
                WordTiming("world", 5_400, 5_900),
                WordTiming("again", 9_250, 9_600),
                WordTiming("now", 9_600, 10_000)
            )
        )
        val lrc = LyricsExportManager.generateLrcContent(
            song("[Verse 1]\nhello world\nagain now"), karaoke
        )
        assertTrue(lrc.contains("[00:05.00]hello world"))
        assertTrue(lrc.contains("[00:09.25]again now"))
        assertTrue(!lrc.contains("estimated"))
    }

    @Test
    fun `sentiment heuristic is labelled estimate and sums to 100`() = runTest {
        // Unknown provider id: factory throws, analyzer must fall back to
        // the labelled heuristic instead of crashing or faking a model result.
        val result = SentimentAnalyzer.analyzeLyrics(
            "hope and light, hope again, fire fire fire",
            providerId = "no_such_provider"
        )
        assertTrue(result.isEstimate)
        assertEquals(
            100,
            result.joyScore + result.energyScore + result.melancholyScore + result.nostalgiaScore
        )
    }

    @Test
    fun `rhymes return null instead of fabricated list when provider unknown`() = runTest {
        assertNull(RhymeAnalyzer.findRhymes("قلبي", providerId = "no_such_provider"))
    }
}
