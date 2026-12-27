package com.gluview.app.ui.screen.integrations

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.gluview.app.data.aaps.clientcontrol.AapsClientService.SendResult
import com.gluview.app.data.aaps.clientcontrol.AapsOutbox
import com.gluview.app.data.aaps.clientcontrol.AapsSendCoordinator.State
import com.gluview.app.data.diary.DaySummary
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.ui.screen.diary.DiaryContent
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** O que a pessoa lê e pode responder em cada passo do envio ao AndroidAPS, e a marca no diário. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w400dp-h1600dp")
class AapsSendDialogTest {
    @get:Rule val compose = createComposeRule()
    private val insulin = EventLogEntity(id = 1, type = "insulin", subtype = "rapid", value = 1.25,
        occurredAt = System.currentTimeMillis() - 24 * 3_600_000L)

    private fun has(text: String, n: Int = 1) { compose.onAllNodesWithText(text, substring = true).assertCountEquals(n) }

    @Test fun `cada passo tem as respostas certas`() {
        var state by mutableStateOf<State>(State.Ask(insulin, more = 1))
        val taps = mutableListOf<String>()
        compose.setContent {
            GluViewTheme { AapsSendDialog(state, { taps += "enviar" }, { taps += "não" }, { taps += "ok" }, { taps += "lá=$it" }, { taps += "fechar" }) }
        }
        has("1,25"); has("Ontem"); has("falta mais 1 registro")
        listOf("Enviar", "Não enviar", "Depois").forEach { compose.onNodeWithText(it).performClick() }
        compose.runOnIdle { state = State.Check(insulin) }
        listOf("Está lá", "Não está").forEach { compose.onNodeWithText(it).performClick() }
        assertEquals(listOf("enviar", "não", "fechar", "lá=true", "lá=false"), taps)
        compose.runOnIdle { state = State.Finished(insulin, SendResult.NoAnswer) }; has("continua na fila")
        compose.runOnIdle { state = State.Finished(insulin, SendResult.NoAnswer, maybeThere = true) }; has("Ele pode ter registrado")
        compose.runOnIdle { state = State.Finished(insulin, SendResult.Refused("motivo")) }; has("(motivo)")
    }

    @Test fun `o diario marca o que falta enviar e o que falta conferir`() {
        val rows = listOf(insulin, insulin.copy(id = 2, value = 3.0), insulin.copy(id = 3, value = 4.0))
        var opened = 0
        compose.setContent {
            GluViewTheme {
                DiaryContent(LocalDate.now(), rows, DaySummary.of(rows), GlucoseUnit.MG_DL, TimeFormat.H24, false, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    { _, _ -> }, aapsOutbox = AapsOutbox(pending = listOf(1), unsure = listOf(2)), onAapsOutbox = { opened++ })
            }
        }
        has("2 registros esperam a sua decisão"); has("Falta enviar ao AndroidAPS"); has("Confira no AndroidAPS")
        compose.onNodeWithText("Decidir agora").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }
}
