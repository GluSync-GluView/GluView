package com.gluview.app.ui.navigation

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Barra inferior + NavHost montados como no AppNavigation (a barra só existe nas abas principais,
 * então nasce com a rota "home"): toda troca de aba, inclusive a volta para Início, tem que chegar
 * à tela da aba. Regressão do bug de 04/10, em que Início não saía de nenhuma outra aba.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class BottomBarNavigationTest {

    @get:Rule val compose = createComposeRule()

    @Composable
    private fun AppLikeTabs(aapsTabEnabled: Boolean = true) {
        val nav = rememberNavController()
        val backEntry by nav.currentBackStackEntryAsState()
        val currentRoute = backEntry?.destination?.route
        // Como no app: a barra só existe nas abas principais, então ela nasce já com a rota "home".
        val mainRoutes = setOf(Screen.Home.route, Screen.SettingsSensor.route, Screen.Aaps.route, Screen.Chart.route, Screen.Settings.route)
        Scaffold(bottomBar = {
            if (currentRoute in mainRoutes) {
                MainBottomBar(currentRoute = currentRoute, isFollowerOnly = false, aapsTabEnabled = aapsTabEnabled, onNavigate = { nav.navigateToTab(it) })
            }
        }) { p ->
            NavHost(nav, startDestination = Screen.Home.route, modifier = Modifier.padding(p)) {
                // "RESUMO" = a linha "7 dias · média…" da Home, que abre o Histórico na aba TIR.
                composable(Screen.Home.route) {
                    Column { Text("TELA_HOME"); Button(onClick = { nav.navigateToSummary() }) { Text("RESUMO") } }
                }
                composable(Screen.SettingsSensor.route) { Text("TELA_SENSOR") }
                composable(Screen.Chart.route, arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "chart" })) { e -> Text("TELA_HISTORICO_" + e.arguments?.getString("tab")) }
                composable(Screen.Aaps.route) { Text("TELA_AAPS") }
                composable(Screen.Settings.route) { Text("TELA_AJUSTES") }
            }
        }
    }

    private val tela = mapOf("Início" to "TELA_HOME", "Sensor" to "TELA_SENSOR", "Histórico" to "TELA_HISTORICO_", "RESUMO" to "TELA_HISTORICO_tir",
        "AAPS" to "TELA_AAPS", "Ajustes" to "TELA_AJUSTES")

    /** Toca as abas na ordem e confere, a cada toque, que a tela da aba apareceu. */
    private fun walk(vararg tabs: String) {
        val log = StringBuilder()
        for (t in tabs) {
            compose.onNodeWithText(t).performClick()
            compose.waitForIdle()
            val ok = compose.onAllNodesWithText(tela.getValue(t), substring = true).fetchSemanticsNodes().isNotEmpty()
            log.append("$t:${if (ok) "ok" else "FALHOU"} ")
            if (!ok) throw AssertionError("sequência ${tabs.joinToString(">")} → $log")
        }
    }

    @Test fun sensorDepoisInicio() { compose.setContent { AppLikeTabs() }; walk("Sensor", "Início") }
    @Test fun sensorHistoricoInicio() { compose.setContent { AppLikeTabs() }; walk("Sensor", "Histórico", "Início") }
    @Test fun historicoSensorInicio() { compose.setContent { AppLikeTabs() }; walk("Histórico", "Sensor", "Início") }
    @Test fun idaEVoltaDuasVezes() { compose.setContent { AppLikeTabs() }; walk("Sensor", "Início", "Sensor", "Início") }
    @Test fun todasAsAbas() {
        compose.setContent { AppLikeTabs() }
        walk("Sensor", "Histórico", "AAPS", "Ajustes", "Início", "Ajustes", "Sensor", "Início", "Histórico", "Início")
    }

    // A aba AAPS só existe com a integração com o AndroidAPS ligada em Ajustes (sem flag nem aprovação).
    @Test fun semIntegracaoNaoTemAbaAaps() {
        compose.setContent { AppLikeTabs(aapsTabEnabled = false) }
        compose.waitForIdle()
        if (compose.onAllNodesWithText("AAPS").fetchSemanticsNodes().isNotEmpty()) throw AssertionError("aba AAPS sem a integração")
        walk("Sensor", "Histórico", "Ajustes", "Início")
    }

    // Bug de 04/12: tocar no resumo de 7 dias da Home e depois em Início não voltava para a Home.
    @Test fun resumoDepoisInicio() { compose.setContent { AppLikeTabs() }; walk("RESUMO", "Início") }
    @Test fun historicoInicioResumoInicio() { compose.setContent { AppLikeTabs() }; walk("Histórico", "Início", "RESUMO", "Início") }
    @Test fun resumoInicioDuasVezes() { compose.setContent { AppLikeTabs() }; walk("RESUMO", "Início", "RESUMO", "Início") }
    @Test fun resumoOutraAbaInicio() { compose.setContent { AppLikeTabs() }; walk("RESUMO", "Sensor", "Início", "Histórico", "Início") }
}
