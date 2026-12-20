package com.example.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stage 1: tasks and playback share one island slot but must not erase each
 * other, and a failed task must leave the Running state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IslandControllerTest {

    @After
    fun tearDown() {
        IslandController.reset()
    }

    @Test
    fun `failed task leaves running state`() {
        IslandController.start("Generating")
        assertEquals(IslandStatus.Running, IslandController.state.value.status)
        IslandController.fail("Failed")
        assertEquals(IslandStatus.Failed, IslandController.state.value.status)
    }

    @Test
    fun `playback does not override a running task`() {
        IslandController.start("Generating")
        IslandController.showPlayback("My Track")
        assertEquals(IslandStatus.Running, IslandController.state.value.status)
        assertEquals("Generating", IslandController.state.value.title)
    }

    @Test
    fun `hiding playback does not hide a running task`() {
        IslandController.showPlayback("My Track")
        assertEquals(IslandStatus.Playing, IslandController.state.value.status)
        IslandController.start("Generating")
        IslandController.hidePlayback()
        assertEquals(IslandStatus.Running, IslandController.state.value.status)
    }
}
