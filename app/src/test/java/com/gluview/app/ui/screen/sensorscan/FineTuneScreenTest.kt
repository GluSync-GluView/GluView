package com.gluview.app.ui.screen.sensorscan

import android.app.Application
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.gluview.app.R
import com.gluview.app.data.sibionics.FactoryReading
import com.gluview.app.data.sibionics.FineTuneProposal
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/** Card e confirmação do ajuste fino: hora da leitura, unidade da pessoa, motivo da recusa e o antes e depois. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class FineTuneScreenTest {
    @get:Rule val compose = createComposeRule()
    private val at = LocalDateTime.of(2026, 12, 20, 14, 32).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val configured = SensorScanUiState(savedMac = "C8:2A:7F:10:44:9B", savedCustomerId = "1A2B3C4D", lastRawMmol = 6.0, lastRawAtMs = at, calFactor = 1.0)

    @Test fun `em mmol, seis virgula cinco vai como 117 e a hora da leitura aparece`() {
        val sent = mutableListOf<Int>()
        compose.setContent { GluViewTheme { SensorScannerContent(configured.copy(unit = GlucoseUnit.MMOL_L), SensorScanActions(onCalibrate = { sent += it })) } }
        compose.onNodeWithText("14:32", substring = true).performScrollTo()
        compose.onNodeWithText("Ajustar").performScrollTo().assertIsNotEnabled()
        compose.onNode(hasSetTextAction() and hasText("Glicemia do dedo")).performScrollTo().performTextInput("6,5")
        compose.onNodeWithText("Ajustar").performScrollTo().performClick()
        assertEquals(listOf(117), sent)
    }

    @Test fun `o motivo da recusa e o ajuste antigo fora do limite aparecem no card`() {
        compose.setContent { GluViewTheme { SensorScannerContent(configured.copy(calFactor = 2.0, fineTuneRefusal = UiText.Res(R.string.cal_rej_nosensor)), SensorScanActions()) } }
        compose.onNodeWithText("Recusado: não há leitura do sensor nos últimos 10 min.").performScrollTo()
        compose.onNodeWithText("fora do limite seguro", substring = true).performScrollTo()
    }

    @Test fun `a confirmacao mostra 55, 70 e 180 antes e depois`() {
        var ok = 0
        compose.setContent { GluViewTheme { FineTuneDialog(FineTuneProposal(120, FactoryReading(at, 100.0, 3000), 1.0, 1.2), GlucoseUnit.MG_DL, TimeFormat.H24, { ok++ }, {}) } }
        for (line in listOf("55 → 66 mg/dL", "70 → 84 mg/dL", "180 → 216 mg/dL", "120 mg/dL (6,7 mmol/L)", "14:32"))
            compose.onNodeWithText(line, substring = true).assertExists()
        compose.onNodeWithText("Ajustar").performClick()
        assertEquals(1, ok)
    }
}
