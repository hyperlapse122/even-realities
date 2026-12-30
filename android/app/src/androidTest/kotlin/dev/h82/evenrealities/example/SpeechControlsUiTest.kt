package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class SpeechControlsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun transcriptionDemoIsExplicitAndDoesNotStartOffline() {
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { GlassAppControls("/apps/transcribe", null, null) } }
        compose.onNodeWithText("Use local demo").performClick()
        compose.onNodeWithText("Local demo text; no speech was recognized.").assertExists()
        compose.onNodeWithText("This is a transcription demo.").assertExists()
        compose.onNodeWithText("Start").assertIsNotEnabled()
    }

    @Test fun conversationDemoIsLabeledAndDoesNotStartOffline() {
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { GlassAppControls("/apps/conversate", null, null) } }
        compose.onNodeWithText("Use local demo").performClick()
        compose.onNodeWithText("Local demo text and summary; no speech was recognized.").assertExists()
        compose.onNodeWithText("This is a conversation demo.").assertExists()
        compose.onNodeWithText("Start").assertIsNotEnabled()
    }
}
