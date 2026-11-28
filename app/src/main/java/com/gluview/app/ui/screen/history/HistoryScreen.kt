package com.gluview.app.ui.screen.history

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gluview.app.R
import com.gluview.app.ui.components.FollowedSubjectBanner
import com.gluview.app.ui.components.kit.AppTopBar
import com.gluview.app.ui.components.rememberFollowedSubject
import com.gluview.app.ui.screen.chart.ChartScreen
import com.gluview.app.ui.screen.dailypattern.DailyPatternScreen
import com.gluview.app.ui.screen.tir.TirScreen
import kotlinx.coroutines.launch

private val TAB_KEYS = listOf("chart", "calendar", "tir", "pattern")

/**
 * Histórico unificado — antes eram 3 telas separadas (Gráfico/TIR/Padrão), cada uma com sua
 * própria navegação de volta; comparar visão geral com padrão por dia exigia sair e entrar
 * de novo em cada uma. Agora é uma Scaffold só com abas — Gráfico/TIR/Padrão viram conteúdo
 * de HorizontalPager, sem Scaffold própria (ver ChartScreen/TirScreen/DailyPatternScreen).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    initialTab: String,
    onBack: (() -> Unit)? = null,
    // Conteúdo de cada aba. O padrão liga cada uma ao seu ViewModel; o harness visual passa as
    // versões stateless (ChartContent/TirContent/DailyPatternContent) com dados fixos.
    chartTab:   @Composable () -> Unit = { ChartScreen() },
    tirTab:     @Composable () -> Unit = { TirScreen() },
    patternTab: @Composable () -> Unit = { DailyPatternScreen() },
    // Plano 24, P3 — calendário; [openChart] leva o gráfico ao dia tocado (mesmo ChartViewModel da aba).
    calendarTab: @Composable (openChart: () -> Unit) -> Unit = { open ->
        val chartVm: com.gluview.app.ui.screen.chart.ChartViewModel = androidx.hilt.navigation.compose.hiltViewModel()
        com.gluview.app.ui.screen.calendar.CalendarScreen(onOpenChart = { d -> chartVm.onDateSelected(d); open() })
    },
    // Modo seguidor: nome do paciente cujos dados aparecem (null = os do próprio usuário).
    subjectName: String? = rememberFollowedSubject()
) {
    val startPage = TAB_KEYS.indexOf(initialTab).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = startPage) { TAB_KEYS.size }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            // Aba principal da barra inferior: sem seta (o voltar do sistema continua).
            AppTopBar(title = stringResource(R.string.history_title), onBack = onBack)
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            subjectName?.let { FollowedSubjectBanner(it) }
            SecondaryTabRow(selectedTabIndex = pagerState.currentPage) {
                val labels = listOf(
                    stringResource(R.string.home_shortcut_chart),
                    stringResource(R.string.calendar_title),
                    stringResource(R.string.home_shortcut_tir),
                    stringResource(R.string.home_shortcut_pattern)
                )
                labels.forEachIndexed { i, label ->
                    // Com 4 abas, o padding de 16dp do Tab(text=) cortava "Calendário" (S23 FE, 28/11/2026):
                    // aqui o rótulo usa quase toda a largura da aba e nunca quebra em 2 linhas.
                    Tab(
                        selected = pagerState.currentPage == i,
                        onClick  = { scope.launch { pagerState.animateScrollToPage(i) } },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
            }
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                when (TAB_KEYS[page]) {
                    "chart"    -> chartTab()
                    "calendar" -> calendarTab { scope.launch { pagerState.animateScrollToPage(0) } }
                    "tir"      -> tirTab()
                    "pattern" -> patternTab()
                }
            }
        }
    }
}
