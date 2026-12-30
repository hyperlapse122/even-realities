package dev.h82.evenrealities.example

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class FirmwarePanelUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun offlineSelectionCannotStartUnconfirmedFirmwareUpdate() {
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { FirmwarePanel(null) } }
        compose.onNodeWithText("Right").assertIsSelected()
        compose.onNodeWithText("Left").performClick().assertIsSelected()
        compose.onNodeWithText("Update selected lens").assertIsNotEnabled()
        compose.onNodeWithText("Cancel transfer").assertIsNotEnabled()
    }
}
