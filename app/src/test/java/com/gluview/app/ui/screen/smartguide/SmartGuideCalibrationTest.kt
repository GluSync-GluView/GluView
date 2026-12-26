package com.gluview.app.ui.screen.smartguide

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.gluview.app.data.accuchek.AccuChekBleManager.CalibrationOutcome
import com.gluview.app.data.accuchek.SmartGuideCalibrator
import com.gluview.app.data.accuchek.cgm.Socp
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.ui.components.glucose.fingerstickMgDl
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.GlucoseUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** A ponta de dedo vai ao SmartGuide na unidade certa, uma vez, e o resultado é o que o sensor disse. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class SmartGuideCalibrationTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val compose = createComposeRule()
    private lateinit var store: ReadingStore
    private val status = SibionicsStatusHolder()
    private val sent = CopyOnWriteArrayList<Int>()
    private val told = CopyOnWriteArrayList<CalibrationOutcome>()
    private val answer = CompletableDeferred<CalibrationOutcome>()
    private lateinit var calibrator: SmartGuideCalibrator
    private var closed by mutableIntStateOf(0)

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        runBlocking { store.prefs.saveAccuChekStartMs(System.currentTimeMillis() - 1000 * 60_000L) }
        calibrator = SmartGuideCalibrator({ mgdl, _, _ -> sent += mgdl; answer.await() }, { outcome, _ -> told += outcome }, store.prefs, status)
    }
    @After fun tearDown() = store.close()

    private fun open(unit: GlucoseUnit) {
        runBlocking { store.prefs.saveGlucoseUnit(unit.name) }
        val vm = SmartGuideCalibrationViewModel(calibrator, store.prefs, status)
        compose.setContent { GluViewTheme { if (closed == 0) SmartGuideCalibrationSteps({ closed++ }, vm) { body, confirm, dismiss -> Column { body(); confirm(); dismiss() } } } }
        compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun type(text: String) = compose.onNode(hasSetTextAction()).performTextInput(text)

    @Test fun `seis virgula cinco em mmol vai como 117, depois de conferido nas duas unidades`() {
        open(GlucoseUnit.MMOL_L)
        type("6,5")
        compose.onNodeWithText("Continuar").assertIsEnabled().performClick()
        compose.onNodeWithText("6,5 mmol/L (117 mg/dL)", substring = true).assertExists()
        assertTrue("nada sai antes de a pessoa conferir", sent.isEmpty())
        compose.onNodeWithText("Enviar ao sensor").performClick()
        waitUntil("mandar ao sensor") { sent.toList() == listOf(117) }
        answer.complete(CalibrationOutcome.Accepted)
        compose.waitUntil(5_000) { closed == 1 }
        assertEquals(listOf(CalibrationOutcome.Accepted), told.toList())
    }

    @Test fun `seis virgula cinco em mg por dL e recusado`() {
        open(GlucoseUnit.MG_DL)
        type("6,5")
        compose.onNodeWithText("Continuar").assertIsNotEnabled()
        compose.onNodeWithText("Digite um valor entre 40 e 400 mg/dL").assertExists()
    }

    @Test fun `a unidade vale para a faixa aceita`() {
        assertEquals(117, fingerstickMgDl("6.5", GlucoseUnit.MMOL_L))
        assertEquals(117, fingerstickMgDl("117", GlucoseUnit.MG_DL))
        assertNull(fingerstickMgDl("117", GlucoseUnit.MMOL_L))
        assertNull(fingerstickMgDl("6,5,1", GlucoseUnit.MMOL_L))
        assertEquals(listOf(40, 400), listOf("2,2", "22,2").map { fingerstickMgDl(it, GlucoseUnit.MMOL_L) })
    }

    @Test fun `sem o registro do sensor a calibracao fica sem confirmacao e nao conta como aceita`() {
        assertEquals(CalibrationOutcome.Unconfirmed, Socp.calibrationOutcome(null))
        calibrator.calibrate(117); answer.complete(CalibrationOutcome.Unconfirmed)
        waitUntil("avisar") { told.toList() == listOf(CalibrationOutcome.Unconfirmed) }
        assertEquals(0L, status.status.value.lastCalibrationAcceptedMs)
    }

    @Test fun `janela fechada no meio - a calibracao aceita e registrada, e nao da para mandar outra por cima`() {
        open(GlucoseUnit.MG_DL)
        type("117")
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Enviar ao sensor").performClick()
        waitUntil("mandar ao sensor") { sent.size == 1 }
        compose.onNodeWithText("Fechar").performClick()
        assertEquals(1, closed)
        assertNull(calibrator.calibrate(90))
        answer.complete(CalibrationOutcome.Accepted)
        waitUntil("registrar a aceitação") { status.status.value.lastCalibrationAcceptedMs > 0 }
        waitUntil("avisar") { told.size == 1 }
        assertEquals(listOf(117), sent.toList())
    }
}
