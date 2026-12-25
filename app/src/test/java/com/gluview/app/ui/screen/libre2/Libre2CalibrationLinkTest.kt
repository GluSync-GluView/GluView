package com.gluview.app.ui.screen.libre2

import android.app.Application
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.gluview.app.ui.theme.GluViewTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tela do Libre 2: o sensor brasileiro leva à calibração que vale; o europeu continua com a do Juggluco. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class Libre2CalibrationLinkTest {
    @get:Rule val compose = createComposeRule()
    private var opened = 0

    private fun open(state: Libre2ActivationUiState) = compose.setContent {
        GluViewTheme {
            Libre2ActivationContent(state, usable = true, onBack = {}, onStartNfc = {}, onStopNfc = {},
                onOpenCalibration = { opened++ }, onForget = {})
        }
    }

    @Test fun `o brasileiro abre a calibracao geral e nao pede a ponta de dedo aqui`() {
        open(Libre2ActivationUiState(savedSerial = "0M00A1B2C3D"))
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Calibração e suavização").performScrollTo().performClick()
        assertEquals(1, opened)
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
