package com.example.domain

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Stage 1: stored audio/cover references are relative to filesDir so a
 * backup restored on another device still resolves, and legacy absolute
 * paths from another profile are repaired.
 */
class AppPathsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `path inside filesDir is stored relative`() {
        val filesDir = tmp.newFolder("files")
        val cover = File(File(filesDir, "covers").apply { mkdirs() }, "cover_neon_1.png")
        assertEquals("covers/cover_neon_1.png", AppPaths.relativeToFilesDir(filesDir, cover))
    }

    @Test
    fun `relative path resolves under current filesDir`() {
        val filesDir = tmp.newFolder("files")
        val resolved = AppPaths.resolve(filesDir, "imported_audio/local_1_track.mp3")
        assertEquals(File(filesDir, "imported_audio/local_1_track.mp3"), resolved)
    }

    @Test
    fun `legacy absolute path from another profile is repaired`() {
        val filesDir = tmp.newFolder("files")
        val audioDir = File(filesDir, "imported_audio").apply { mkdirs() }
        val restored = File(audioDir, "local_1_track.mp3").apply { writeText("x") }
        val legacy = "/data/user/10/com.example/files/imported_audio/local_1_track.mp3"
        assertEquals(restored, AppPaths.resolve(filesDir, legacy))
    }

    @Test
    fun `existing absolute path is kept as is`() {
        val filesDir = tmp.newFolder("files")
        val outside = tmp.newFile("outside.mp3")
        assertEquals(outside, AppPaths.resolve(filesDir, outside.absolutePath))
    }
}
