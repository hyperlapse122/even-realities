package dev.h82.evenrealities.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class ConsolePanelUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectingRingChangesDefaultAndOfflineSendStaysDisabled() {
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { ConsolePanel(null) } }
        compose.onNodeWithText("RIGHT").assertIsSelected()
        compose.onNodeWithText("R1").performClick().assertIsSelected()
        compose.onNodeWithText("bae80012-4f05-4503-8e65-3af1f7329d1f").assertExists()
        compose.onNodeWithText("Send").assertIsNotEnabled()
    }
}
