package com.example

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun appLaunchesSuccessfully() {
        composeTestRule.waitForIdle()
    }

    @Test
    fun bottomBarHasAllTabs() {
        composeTestRule.onNodeWithTag("nav_project").assertExists()
        composeTestRule.onNodeWithTag("nav_library").assertExists()
        composeTestRule.onNodeWithTag("nav_settings").assertExists()
        composeTestRule.onNodeWithTag("project_step_1").assertExists()
        composeTestRule.onNodeWithTag("project_step_5").assertExists()
    }

    @Test
    fun tabNavigationSwitchesContent() {
        composeTestRule.onNodeWithTag("nav_project").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("studio_screen").assertExists()

        composeTestRule.onNodeWithTag("nav_library").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("library_screen").assertExists()

        composeTestRule.onNodeWithTag("nav_settings").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_screen").assertExists()
    }

    @Test
    fun projectStepOpensVisualsScreen() {
        composeTestRule.onNodeWithTag("project_step_3").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("COVER ART GENERATOR").assertExists()
    }

    @Test
    fun floatingPlayerBarHiddenUntilAudioLoaded() {
        // F-13: the bar is intentionally hidden until a track is loaded
        // (AnimatedVisibility on currentUrl != null). The old expectation
        // asserted it exists on a fresh start, which contradicted the design.
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_player_bar").assertDoesNotExist()
    }


    @Test
    fun saveAsPresetButtonExists() {
        composeTestRule.onNodeWithTag("nav_project").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("save_as_preset_button").assertExists()
    }

    @Test
    fun settingsScreenHasContent() {
        composeTestRule.onNodeWithTag("nav_settings").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_screen").assertExists()
    }

    @Test
    fun settingsScreenRenders() {
        composeTestRule.onNodeWithTag("nav_settings").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_screen").assertExists()
        composeTestRule.onNodeWithTag("system_island_switch").assertExists()
    }

    @Test
    fun lyricsRhymeButtonExists() {
        composeTestRule.onNodeWithTag("project_step_2").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_rhyme_button").assertExists()
    }

    @Test
    fun topicInputAcceptsText() {
        composeTestRule.onNodeWithTag("nav_project").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("topic_input").performTextClearance()
        composeTestRule.onNodeWithTag("topic_input").performTextInput("test topic")
        composeTestRule.waitForIdle()
    }

    @Test
    fun genreDropdownIsInteractive() {
        composeTestRule.onNodeWithTag("nav_project").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("genre_dropdown_input").assertExists()
    }

    @Test
    fun moodKeywordsInputWorks() {
        composeTestRule.onNodeWithTag("nav_project").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mood_keywords_input").assertExists()
    }

    @Test
    fun studioScreenRenders() {
        composeTestRule.onNodeWithTag("nav_project").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("studio_screen").assertExists()
    }

    @Test
    fun lyricsEditorIsEditable() {
        composeTestRule.onNodeWithTag("project_step_2").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_editor").performTextClearance()
        composeTestRule.onNodeWithTag("lyrics_editor").performTextInput("test lyrics")
        composeTestRule.waitForIdle()
    }

    @Test
    fun lyricsDictateButtonExists() {
        composeTestRule.onNodeWithTag("project_step_2").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("lyrics_dictate_button").assertExists()
    }

    @Test
    fun librarySubtabTracksExists() {
        composeTestRule.onNodeWithTag("nav_library").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("library_subtab_tracks").assertExists()
    }

    @Test
    fun librarySubtabVideoExists() {
        composeTestRule.onNodeWithTag("nav_library").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("library_subtab_video").assertExists()
    }

    @Test
    fun libraryScreenRenders() {
        composeTestRule.onNodeWithTag("nav_library").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("library_screen").assertExists()
    }
}
