package com.gluview.app.ui.screen.diary

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import com.gluview.app.data.diary.DaySummary
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.InsulinKind
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.InsulinEntity
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Registrar insulina com basal e rápida cadastradas. A folha abria com a basal marcada: o bolus salvo assim sumia
 * da insulina ativa, e a calculadora sugeria outra dose por cima.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class InsulinEntryTest {
    @get:Rule val compose = createComposeRule()

    private val basal = InsulinEntity(name = "Tresiba", kind = "basal")
    private val rapid = InsulinEntity(name = "Humalog", kind = "rapid")
    private var saved: EventLogEntity? = null

    private fun open(initial: EventLogEntity, insulins: List<InsulinEntity> = listOf(basal, rapid)) = compose.setContent {
        GluViewTheme {
            DiaryEntrySheet(initial, insulins, emptyList(), GlucoseUnit.MG_DL, TimeFormat.H24,
                onDismiss = {}, onSave = { saved = it }, onManageCatalog = {})
        }
    }

    private fun units(text: String) = compose.onNode(hasSetTextAction() and hasText("Unidades", substring = true)).performTextInput(text)
    /** O toque por coordenada não alcança a folha, que abre numa janela própria. */
    private fun SemanticsNodeInteraction.tap() = performSemanticsAction(SemanticsActions.OnClick)
    private fun save() = compose.onNodeWithText("Salvar").performScrollTo()

    @Test fun `registro novo abre sem insulina marcada e nao salva sem a escolha`() {
        open(newEntry(DiaryType.INSULIN))
        listOf("Tresiba · Basal", "Humalog · Rápida", "Rápida", "Basal", "Mista").forEach { compose.onNodeWithText(it).assertIsNotSelected() }
        units("6")
        save().assertIsNotEnabled()
        assertNull(saved)

        compose.onNodeWithText("Humalog · Rápida").performScrollTo().tap()
        save().assertIsEnabled().tap()
        assertEquals(listOf("rapid", "Humalog", 6.0), saved!!.let { listOf(it.subtype, it.itemName, it.value) })
        assertEquals("entra como rápida nas contas", 6.0, DaySummary.of(listOf(saved!!)).rapidU, 0.0)
    }

    @Test fun `sem insulina cadastrada tambem exige o tipo`() {
        open(newEntry(DiaryType.INSULIN), emptyList())
        units("4")
        save().assertIsNotEnabled()
        compose.onNodeWithText("Basal").performScrollTo().tap()
        save().tap()
        assertEquals(InsulinKind.BASAL.key, saved!!.subtype)
    }

    @Test fun `com a insulina do lembrete a folha abre com ela, e trocar o tipo solta o nome`() {
        open(newEntry(DiaryType.INSULIN, rapid))
        compose.onNodeWithText("Humalog · Rápida").assertIsSelected()
        units("5")
        save().assertIsEnabled()
        compose.onNodeWithText("Basal").performScrollTo().tap()
        compose.onNodeWithText("Humalog · Rápida").assertIsNotSelected()
        save().tap()
        assertEquals("não vira uma Humalog basal", listOf("basal", ""), saved!!.let { listOf(it.subtype, it.itemName) })
    }

    @Test fun `registro antigo sem tipo continua valendo como rapida`() {
        open(EventLogEntity(id = 7, type = "insulin", value = 3.0), emptyList())
        compose.onNodeWithText("Rápida").assertIsSelected()
        save().assertIsEnabled()
    }
}
