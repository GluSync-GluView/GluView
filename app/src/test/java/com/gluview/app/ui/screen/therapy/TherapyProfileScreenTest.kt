package com.gluview.app.ui.screen.therapy

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.GlucoseUnit
import com.gluview.therapy.Block
import com.gluview.therapy.Schedule
import com.gluview.therapy.TherapyProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tela de verdade, com teclas de verdade: digitar, salvar e conferir o que foi guardado. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class TherapyProfileScreenTest {
    @get:Rule val compose = createComposeRule()
    private var profile by mutableStateOf(TherapyProfile())
    private var savedMsg by mutableStateOf(false)
    private var stored: TherapyProfile? = null

    private fun open(p: TherapyProfile, unit: GlucoseUnit, isNew: Boolean = false) {
        profile = p
        compose.setContent {
            GluViewTheme {
                TherapyProfileContent(profile, unit, savedMsg, onBack = {}, onChange = { profile = it; savedMsg = false }, onSave = { stored = profile; savedMsg = true }, isNew = isNew)
            }
        }
    }

    /** Campos "Valor" na ordem da tela: sensibilidade, relação carbo, alvo de baixo, alvo de cima. */
    private fun value(i: Int) = compose.onAllNodes(hasSetTextAction() and hasText("Valor"))[i]
    private fun save() = compose.onNodeWithText("Salvar perfil").performScrollTo()
    private fun type(i: Int, text: String) {
        value(i).performScrollTo().performTextClearance()
        text.forEach { value(i).performTextInput(it.toString()); compose.waitForIdle() }
        value(i).assertTextContains(text)
    }

    @Test fun `mmol - 2,5 digitado tecla por tecla guarda 45 mg por dL por unidade`() {
        open(TherapyProfile(), GlucoseUnit.MMOL_L)
        type(0, "2,5"); save().performClick()
        assertEquals(45.0, stored!!.isf.at(0), 0.0)
        value(0).assertTextContains("2,5")
        compose.onNodeWithText("Perfil salvo.").assertExists()
    }

    @Test fun `mmol - ponto no lugar da virgula, e os alvos`() {
        open(TherapyProfile(), GlucoseUnit.MMOL_L)
        type(0, "3.1"); type(2, "5.5"); type(3, "6,7"); save().performClick()
        assertEquals(listOf(55.8, 99.0, 120.6), listOf(stored!!.isf, stored!!.targetLow, stored!!.targetHigh).map { Math.round(it.at(0) * 10) / 10.0 })
        assertEquals("a relação carbo não foi tocada", 10.0, stored!!.ic.at(0), 0.0)
    }

    @Test fun `mg por dL - inteiros, e relacao carbo com meio grama`() {
        open(TherapyProfile(), GlucoseUnit.MG_DL)
        type(0, "38"); type(1, "7,5"); type(2, "95"); type(3, "125"); save().performClick()
        assertEquals(listOf(38.0, 7.5, 95.0, 125.0), listOf(stored!!.isf, stored!!.ic, stored!!.targetLow, stored!!.targetHigh).map { it.at(0) })
    }

    @Test fun `campo vazio ou pela metade nao deixa salvar`() {
        open(TherapyProfile(), GlucoseUnit.MMOL_L)
        value(0).performScrollTo().performTextClearance(); save().assertIsNotEnabled()
        value(0).performScrollTo().performTextInput("2,"); save().assertIsNotEnabled()
        compose.onNodeWithText("Corrija para poder salvar", substring = true).assertExists()
        value(0).performScrollTo().performTextInput("5"); save().assertIsEnabled().performClick()
        assertEquals(45.0, stored!!.isf.at(0), 0.0)
    }

    @Test fun `horario novo com outro valor`() {
        open(TherapyProfile(), GlucoseUnit.MMOL_L)
        compose.onAllNodesWithText("+ Horário")[0].performScrollTo().performClick()
        type(1, "2,2")
        val time = compose.onAllNodes(hasSetTextAction() and hasText("03:00"))[0].performScrollTo()
        time.performTextClearance(); save().assertIsNotEnabled()
        val emptyTime = compose.onAllNodes(hasSetTextAction() and hasText("A partir de"))[0].performScrollTo()
        "06:00".forEach { emptyTime.performTextInput(it.toString()) }
        save().performClick()
        assertEquals(listOf(0, 360), stored!!.isf.blocks.map { it.startMin })
        assertEquals("o primeiro continua exato", 50.0, stored!!.isf.at(0), 0.0)
        assertEquals(39.6, stored!!.isf.at(400), 1e-9)
        compose.onNodeWithText("✕").performScrollTo().performClick()
        save().performClick(); assertEquals(Schedule.single(50.0), stored!!.isf)
    }

    @Test fun `perfil salvo some assim que algo muda`() {
        open(TherapyProfile(), GlucoseUnit.MG_DL)
        save().performClick(); compose.onNodeWithText("Perfil salvo.").assertExists()
        type(0, "45"); compose.onNodeWithText("Perfil salvo.").assertDoesNotExist()
        value(0).performScrollTo().performTextClearance(); compose.onNodeWithText("Perfil salvo.").assertDoesNotExist()
    }

    @Test fun `abrir e salvar sem tocar em nada guarda o mesmo perfil`() {
        val p = TherapyProfile(isf = Schedule(listOf(Block(0, 47.0), Block(420, 38.5))), ic = Schedule.single(7.5))
        open(p, GlucoseUnit.MMOL_L)
        save().performClick(); assertEquals(p, stored)
    }

    @Test fun `perfil novo abre em branco e so salva com tudo preenchido pela pessoa`() {
        open(TherapyProfile(), GlucoseUnit.MG_DL, isNew = true)
        listOf("50", "10", "100", "120", "10,0 U").forEach { compose.onAllNodesWithText(it).assertCountEquals(0) }
        save().assertIsNotEnabled()
        compose.onNodeWithText("Preencha sensibilidade", substring = true).assertExists()
        type(0, "150"); type(1, "30"); type(2, "110"); type(3, "130")
        save().assertIsNotEnabled() // falta o bolus máximo
        compose.onNode(hasContentDescription("Bolus máximo")).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        save().assertIsEnabled().performClick()
        assertEquals(listOf(150.0, 30.0, 110.0, 130.0), listOf(stored!!.isf, stored!!.ic, stored!!.targetLow, stored!!.targetHigh).map { it.at(0) })
        assertEquals(4.0, stored!!.maxBolus, 0.0)
    }

    @Test fun `fora do limite de seguranca nao salva`() {
        open(TherapyProfile(), GlucoseUnit.MG_DL)
        type(0, "1"); save().assertIsNotEnabled()
        type(0, "50"); type(2, "130"); save().assertIsNotEnabled() // alvo de baixo acima do de cima
        type(2, "110"); save().assertIsEnabled()
        assertTrue(profile.problems().isEmpty())
    }
}
