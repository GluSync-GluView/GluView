package com.gluview.app.ui.screen.libre2

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.gluview.app.ui.theme.GluViewTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tela do Libre 2: o brasileiro não oferece ponta de dedo (seria sempre recusada); o europeu continua com a do Juggluco. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class Libre2CalibrationLinkTest {
    @get:Rule val compose = createComposeRule()

    private fun open(state: Libre2ActivationUiState) = compose.setContent {
        GluViewTheme {
            Libre2ActivationContent(state, usable = true, onBack = {}, onStartNfc = {}, onStopNfc = {},
                onForget = {})
        }
    }

    @Test fun `o brasileiro nao oferece uma calibracao que seria recusada`() {
        open(Libre2ActivationUiState(savedSerial = "0M00A1B2C3D"))
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Calibração e suavização").assertDoesNotExist()
    }

    @Test fun `sem sensor salvo nao ha o que calibrar`() {
        open(Libre2ActivationUiState())
        compose.onNodeWithText("Calibração e suavização").assertDoesNotExist()
    }

    @Test fun `o europeu continua com a calibracao dele`() {
        open(Libre2ActivationUiState(savedSerial = "0M00A1B2C3D", isEuSensor = true))
        compose.onNodeWithText("Calibração e suavização").assertDoesNotExist()
    }
}
