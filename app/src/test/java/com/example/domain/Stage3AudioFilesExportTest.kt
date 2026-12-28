package com.example.domain

import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Stage3AudioFilesExportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- Player: repeat / shuffle selection ---

    @Test
    fun `repeat one always replays current track`() {
        assertEquals(
            1,
            PlaybackQueuePolicy.nextIndex(1, 3, RepeatMode.ONE, shuffle = false)
        )
        assertEquals(
            1,
            PlaybackQueuePolicy.nextIndex(1, 3, RepeatMode.ONE, shuffle = true, playedIndices = setOf(0, 1, 2))
        )
    }

    @Test
    fun `sequential playback advances and stops at end when repeat off`() {
        assertEquals(1, PlaybackQueuePolicy.nextIndex(0, 3, RepeatMode.OFF, shuffle = false))
        assertNull(PlaybackQueuePolicy.nextIndex(2, 3, RepeatMode.OFF, shuffle = false))
        assertNull(PlaybackQueuePolicy.nextIndex(0, 1, RepeatMode.OFF, shuffle = false))
    }

    @Test
    fun `repeat all wraps to first track`() {
        assertEquals(0, PlaybackQueuePolicy.nextIndex(2, 3, RepeatMode.ALL, shuffle = false))
        assertEquals(0, PlaybackQueuePolicy.nextIndex(0, 1, RepeatMode.ALL, shuffle = false))
    }

    @Test
    fun `shuffle picks an unplayed track other than current`() {
        repeat(50) { seed ->
            val next = PlaybackQueuePolicy.nextIndex(
                currentIndex = 0,
                queueSize = 4,
                repeatMode = RepeatMode.OFF,
                shuffle = true,
                playedIndices = setOf(0, 2),
                random = Random(seed)
            )
            assertTrue(next == 1 || next == 3)
        }
    }

    @Test
    fun `shuffle stops after all played unless repeat all`() {
        assertNull(
            PlaybackQueuePolicy.nextIndex(
                2, 3, RepeatMode.OFF, shuffle = true, playedIndices = setOf(0, 1, 2)
            )
        )
        val next = PlaybackQueuePolicy.nextIndex(
            2, 3, RepeatMode.ALL, shuffle = true,
            playedIndices = setOf(0, 1, 2), random = Random(7)
        )
        assertTrue(next == 0 || next == 1)
    }

    @Test
    fun `empty or invalid queue has no next track`() {
        assertNull(PlaybackQueuePolicy.nextIndex(0, 0, RepeatMode.ALL, shuffle = false))
        assertNull(PlaybackQueuePolicy.nextIndex(5, 3, RepeatMode.ALL, shuffle = false))
    }

    // --- Player: prepareAsync generation guard ---

    @Test
    fun `generation guard rejects superseded and stopped tracks`() {
        val guard = GenerationGuard()
        val first = guard.next()
        assertTrue(guard.isCurrent(first))
        val second = guard.next() // user picked another track while first prepared
        assertFalse(guard.isCurrent(first))
        assertTrue(guard.isCurrent(second))
        guard.invalidate() // user stopped playback
        assertFalse(guard.isCurrent(second))
    }

    // --- Word export HTML escaping ---

    private fun song(
        title: String = "Test",
        genre: String = "Pop",
        mood: String = "Calm",
        language: String = "English",
        lyrics: String = "[Verse 1]\nhello world"
    ) = Song(
        title = title, genre = genre, mood = mood, language = language,
        promptText = "", tags = "", lyrics = lyrics, coverSeed = "1"
    )

    @Test
    fun `escapeHtml escapes markup characters`() {
        assertEquals(
            "&lt;script&gt;alert(&quot;x&quot;)&amp;&#39;y&#39;&lt;/script&gt;",
            LyricsExportManager.escapeHtml("<script>alert(\"x\")&'y'</script>")
        )
        assertEquals("plain text", LyricsExportManager.escapeHtml("plain text"))
    }

    @Test
    fun `word export escapes title lyrics and metadata`() {
        val html = LyricsExportManager.generateWordDocContent(
            song(
                title = "<b>Bold & \"Quoted\"</b>",
                genre = "Rock <Metal>",
                mood = "Dark & Moody",
                language = "En<glish",
                lyrics = "[Verse <1>]\nline with <script>alert(1)</script> & more"
            )
        )
        assertTrue(html.contains("&lt;b&gt;Bold &amp; &quot;Quoted&quot;&lt;/b&gt;"))
        assertTrue(html.contains("Rock &lt;Metal&gt;"))
        assertTrue(html.contains("Dark &amp; Moody"))
        assertTrue(html.contains("En&lt;glish"))
        assertTrue(html.contains("line with &lt;script&gt;alert(1)&lt;/script&gt; &amp; more"))
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("<b>Bold"))
    }

    // --- Import: size limit, validation, dedup, deletion ---

    @Test
    fun `import size limit rejects empty and oversized files`() {
        assertFalse(LocalAudioImporter.isImportSizeAllowed(0))
        assertTrue(LocalAudioImporter.isImportSizeAllowed(1))
        assertTrue(LocalAudioImporter.isImportSizeAllowed(LocalAudioImporter.MAX_IMPORT_BYTES))
        assertFalse(LocalAudioImporter.isImportSizeAllowed(LocalAudioImporter.MAX_IMPORT_BYTES + 1))
    }

    @Test
    fun `playable audio requires positive duration and audio mime`() {
        assertTrue(LocalAudioImporter.isPlayableAudioMetadata("audio/mpeg", 180_000))
        assertTrue(LocalAudioImporter.isPlayableAudioMetadata(null, 180_000))
        assertFalse(LocalAudioImporter.isPlayableAudioMetadata("audio/mpeg", 0))
        assertFalse(LocalAudioImporter.isPlayableAudioMetadata("video/mp4", 180_000))
        assertFalse(LocalAudioImporter.isPlayableAudioMetadata("application/pdf", 180_000))
    }

    @Test
    fun `copy enforces limit during streaming and hashes content`() {
        val temp = File(tempFolder.root, "copy.tmp")
        val hash = LocalAudioImporter.copyWithLimitAndHash(
            ByteArrayInputStream("hello audio".toByteArray()), temp, maxBytes = 1024
        )
        assertEquals(64, hash.length) // SHA-256 hex
        assertEquals("hello audio", temp.readText())

        val oversized = File(tempFolder.root, "big.tmp")
        assertThrows(LocalAudioImporter.ImportTooLargeException::class.java) {
            LocalAudioImporter.copyWithLimitAndHash(
                ByteArrayInputStream(ByteArray(2048)), oversized, maxBytes = 1024
            )
        }

        val empty = File(tempFolder.root, "empty.tmp")
        assertThrows(LocalAudioImporter.NotPlayableAudioException::class.java) {
            LocalAudioImporter.copyWithLimitAndHash(
                ByteArrayInputStream(ByteArray(0)), empty, maxBytes = 1024
            )
        }
    }

    @Test
    fun `identical imports deduplicate to one content-addressed file`() {
        val importedDir = tempFolder.newFolder("imported_audio")
        val bytes = "same song bytes".toByteArray()

        val temp1 = File(importedDir, ".import_1.tmp")
        val hash1 = LocalAudioImporter.copyWithLimitAndHash(ByteArrayInputStream(bytes), temp1)
        val (dest1, reused1) = LocalAudioImporter.moveToContentAddressedDestination(
            temp1, importedDir, hash1, "mp3"
        )
        assertFalse(reused1)
        assertEquals("local_$hash1.mp3", dest1.name)
        assertTrue(dest1.exists())

        val temp2 = File(importedDir, ".import_2.tmp")
        val hash2 = LocalAudioImporter.copyWithLimitAndHash(ByteArrayInputStream(bytes), temp2)
        assertEquals(hash1, hash2)
        val (dest2, reused2) = LocalAudioImporter.moveToContentAddressedDestination(
            temp2, importedDir, hash2, "mp3"
        )
        assertTrue(reused2)
        assertEquals(dest1, dest2)
        assertFalse(temp2.exists())
        assertEquals(1, importedDir.listFiles()!!.size)
    }

    @Test
    fun `delete imported file only when unreferenced and inside imported dir`() {
        val filesDir = tempFolder.newFolder("files")
        val importedDir = File(filesDir, "imported_audio").apply { mkdirs() }
        val audio = File(importedDir, "local_abc.mp3").apply { writeText("audio") }
        val stored = "imported_audio/local_abc.mp3"

        // Another (deduplicated) song still references it: keep the file.
        assertFalse(
            LocalAudioImporter.deleteImportedFileIfUnreferenced(filesDir, stored, otherReferenceCount = 1)
        )
        assertTrue(audio.exists())

        // Remote URLs and files outside imported_audio are never deleted.
        assertFalse(
            LocalAudioImporter.deleteImportedFileIfUnreferenced(
                filesDir, "https://example.com/song.mp3", otherReferenceCount = 0
            )
        )
        val outside = File(filesDir, "keep.mp3").apply { writeText("keep") }
        assertFalse(
            LocalAudioImporter.deleteImportedFileIfUnreferenced(filesDir, "keep.mp3", otherReferenceCount = 0)
        )
        assertTrue(outside.exists())

        // Last reference gone: file is removed.
        assertTrue(
            LocalAudioImporter.deleteImportedFileIfUnreferenced(filesDir, stored, otherReferenceCount = 0)
        )
        assertFalse(audio.exists())
    }

    // --- Video export cancellation ---

    @Test
    fun `video export honours cancellation before encoding starts`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cancelledJob = Job().apply { cancel() }
        assertThrows(CancellationException::class.java) {
            runBlocking {
                withContext(cancelledJob) {
                    LyricVideoExporter.exportLyricVideo(
                        context = context,
                        songTitle = "Test",
                        lyrics = "hello",
                        wordTimings = emptyList(),
                        coverImagePath = null,
                        audioUri = null,
                        resolution = VideoResolution.RES_1080P,
                        aspectRatio = VideoAspectRatio.PORTRAIT_9_16,
                        onProgress = { _, _ -> }
                    )
                }
            }
        }
    }
}
