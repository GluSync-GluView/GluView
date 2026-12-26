package com.gluview.app.ui.screen.home

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import com.gluview.app.ui.screen.caregiver.FollowedPatientContent
import com.gluview.app.ui.screen.caregiver.FollowedPatientUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Quem acompanha: leitura de 3 h atrás não aparece como a glicemia de agora, nem com seta. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-h900dp")
class FollowedStaleReadingTest {
    @get:Rule val compose = createComposeRule()
    private val now = System.currentTimeMillis()

    /** Tudo o que o cartão da glicemia diz ao leitor de tela. */
    private fun spoken(content: @Composable () -> Unit): String {
        compose.setContent(content)
        return compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).fetchSemanticsNodes()
            .joinToString(" | ") { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString() }
    }
    private fun home(ageMin: Int) = spoken {
        FollowerHomeContent(FollowerHomeUiState(loading = false, patientId = "p", patientName = "Ana", sgv = 62, arrow = "↓", delta = -9,
            lastUpdatedMs = now - ageMin * 60_000L), 0, {}, {}, {}, {})
    }
    private fun detail(ageMin: Int) = spoken {
        FollowedPatientContent("Ana", FollowedPatientUiState(loading = false, sgv = 62, arrow = "↓", delta = -9, measuredAtMs = now - ageMin * 60_000L), onBack = {})
    }
    private fun assertOld(t: String) { assertTrue(t, t.contains("sem sinal", ignoreCase = true)); assertFalse(t, t.contains("caindo", ignoreCase = true)) }
    private fun assertCurrent(t: String) { assertTrue(t, t.contains("62")); assertFalse(t, t.contains("sem sinal", ignoreCase = true)) }

    @Test fun `inicio de quem acompanha, 3 horas`() = assertOld(home(180))
    @Test fun `inicio de quem acompanha, 2 minutos`() = assertCurrent(home(2))
    @Test fun `detalhe do acompanhado, 3 horas`() = assertOld(detail(180))
    @Test fun `detalhe do acompanhado, 2 minutos`() = assertCurrent(detail(2))
}
