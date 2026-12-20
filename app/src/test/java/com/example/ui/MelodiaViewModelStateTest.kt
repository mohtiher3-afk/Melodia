package com.example.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.LyricDraft
import com.example.data.model.Song
import com.example.ui.viewmodel.MelodiaViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stage 1: switching songs must not leak the previous song's bound state.
 * A stale activeDraftId makes autosave overwrite the previous draft.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MelodiaViewModelStateTest {

    private fun viewModel(): MelodiaViewModel =
        MelodiaViewModel(ApplicationProvider.getApplicationContext<Application>())

    private fun draft(id: Long) = LyricDraft(
        id = id,
        title = "Draft $id",
        genre = "Pop",
        mood = "Calm",
        language = "English",
        userTopic = "night",
        lyrics = "[Verse]\nline",
        promptText = "prompt",
        tags = "night"
    )

    private fun song() = Song(
        id = 99,
        title = "Library Song",
        genre = "Rock",
        mood = "Bold",
        language = "English",
        promptText = "prompt",
        tags = "road",
        lyrics = "[Chorus]\nline",
        coverSeed = "seed"
    )

    @Test
    fun `loading a library song clears the previous draft id`() {
        val vm = viewModel()
        vm.restoreDraft(draft(7))
        assertEquals(7L, vm.studioState.value.activeDraftId)

        vm.loadSongIntoStudio(song())

        assertNull(
            "activeDraftId from the restored draft must not survive loading a song",
            vm.studioState.value.activeDraftId
        )
        assertNull(vm.studioState.value.karaokeLyrics)
        assertNull(vm.studioState.value.localAudioMetadata)
        assertEquals("Library Song", vm.studioState.value.currentDraft?.title)
    }

    @Test
    fun `restoring a draft sets its own id and clears audio state`() {
        val vm = viewModel()
        vm.loadSongIntoStudio(song())
        vm.restoreDraft(draft(3))

        assertEquals(3L, vm.studioState.value.activeDraftId)
        assertNull(vm.studioState.value.localAudioMetadata)
        assertEquals(false, vm.studioState.value.isLocalAudioActive)
    }
}
