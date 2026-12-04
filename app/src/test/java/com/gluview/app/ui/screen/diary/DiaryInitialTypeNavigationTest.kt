package com.gluview.app.ui.screen.diary

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.gluview.app.data.diary.DiaryType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Registrar refeição" da Home: Home → diário (tipo refeição) → o diário abre a "Nova refeição" em
 * outra tela. Ao voltar (ou salvar, que também volta), o diário reaparece e NÃO pode reabrir a
 * refeição. Regressão do laço achado no emulador em 03/12/2026: com remember, a marca zerava quando o
 * diário voltava da pilha e não havia como sair da "Nova refeição".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DiaryInitialTypeNavigationTest {

    @get:Rule val compose = createComposeRule()

    private var mealOpened = 0

    @Composable
    private fun AppLike() {
        val nav = rememberNavController()
        NavHost(nav, startDestination = "home") {
            composable("home") {
                Column {
                    Text("TELA_HOME")
                    Button(onClick = { nav.navigate("diary?type=meal") }) { Text("Registrar refeição") }
                }
            }
            composable("diary?type={type}", arguments = listOf(navArgument("type") {
                type = NavType.StringType; nullable = true; defaultValue = null
            })) { entry ->
                val initialType = entry.arguments?.getString("type")?.let { k -> DiaryType.entries.firstOrNull { it.key == k } }
                HandleInitialTypeOnce(initialType) { t -> if (t == DiaryType.MEAL) { mealOpened++; nav.navigate("meal") } }
                Column {
                    Text("TELA_DIARIO")
                    Button(onClick = { nav.popBackStack() }) { Text("Sair do diário") }
                }
            }
            composable("meal") {
                Column {
                    Text("TELA_REFEICAO")
                    Button(onClick = { nav.popBackStack() }) { Text("Voltar") }
                }
            }
        }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun voltarDaRefeicao_ficaNoDiario_naoReabre() {
        compose.setContent { AppLike() }
        compose.onNodeWithText("Registrar refeição").performClick()
        compose.waitForIdle()
        assertTrue("a refeição abre direto", shows("TELA_REFEICAO"))

        compose.onNodeWithText("Voltar").performClick()
        compose.waitForIdle()
        assertTrue("volta para o diário", shows("TELA_DIARIO"))
        assertTrue("e não reabre a refeição", !shows("TELA_REFEICAO"))
        assertEquals(1, mealOpened)
    }

    @Test fun registrarDeNovoPelaHome_abreDeNovo() {
        compose.setContent { AppLike() }
        compose.onNodeWithText("Registrar refeição").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Voltar").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sair do diário").performClick()
        compose.waitForIdle()
        assertTrue("saiu para a Home", shows("TELA_HOME"))

        // Uma entrada NOVA no diário (outro toque na Home) abre a refeição de novo.
        compose.onNodeWithText("Registrar refeição").performClick()
        compose.waitForIdle()
        assertTrue(shows("TELA_REFEICAO"))
        assertEquals(2, mealOpened)
    }
}
