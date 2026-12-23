package com.gluview.app.visualaudit

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import com.gluview.app.alert.AlarmIssue
import com.gluview.app.bedside.BedsideConfig
import com.gluview.app.bedside.BedsideSource
import com.gluview.app.bedside.LinkHealth
import com.gluview.app.data.followsource.FollowEntry
import com.gluview.app.data.followsource.FollowKind
import com.gluview.app.data.followsource.FollowResult
import com.gluview.app.data.followsource.FollowSettings
import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.ui.screen.alertsettings.AlarmHealthSection
import com.gluview.app.ui.screen.bedside.BedsideContent
import com.gluview.app.ui.screen.bedside.BedsideUiState
import com.gluview.app.ui.screen.home.PatientHomeContent
import com.gluview.app.ui.screen.settings.BedsideSettingsContent
import com.gluview.app.ui.screen.settings.BedsideSystemState
import com.gluview.app.ui.screen.settings.DirectSourceUi
import com.gluview.app.ui.screen.wearables.WatchOwnAlarmsUi
import com.gluview.app.ui.screen.wearables.WearableAlertsActions
import com.gluview.app.ui.screen.wearables.WearableAlertsContent
import com.gluview.app.ui.screen.wearables.WearableAlertsUi
import com.gluview.app.ui.screen.wearables.WearableFamilyUi
import com.gluview.app.util.GraphReading
import com.gluview.app.util.TimeFormat
import com.gluview.app.wearables.hub.WearableFamily
import com.gluview.wearables.core.WearableAlertSettings
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Telas do plano de cobrir lacunas: saúde dos alarmes, avisos do próprio relógio e fonte direta da
 * cabeceira. Só roda com `-Pgluview.visualaudit.screens=true`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AlarmesECabeceiraCaptureTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var harness: ScreenHarness
    private val now = GlucoseFixtures.FIXED_NOW
    private val tall = Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "alto", heightDp = 5200)) }

    @Before fun setUp() {
        assumeTrue("capturas de tela desligadas", System.getProperty("gluview.visualaudit.screens") == "true")
        harness = ScreenHarness(compose, System.getProperty("gluview.visualaudit.run")?.takeIf { it.isNotBlank() } ?: "lacunas")
    }

    private fun shoot(name: String, variants: List<Variant> = tall, content: @Composable (Variant) -> Unit) {
        for (v in variants) harness.capture("lacunas", name, v, Chrome.NONE) { content(v) }
    }

    @Composable private fun Body(content: @Composable () -> Unit) =
        Surface(color = MaterialTheme.colorScheme.background) { Column(Modifier.padding(16.dp)) { content() } }

    @Test fun saudeDosAlarmes() {
        shoot("saude-todos") { Body { AlarmHealthSection(AlarmIssue.entries, testRunning = true, {}, {}) } }
        shoot("saude-ok", Matrix.REDUCED) { Body { AlarmHealthSection(emptyList(), testRunning = false, {}, {}) } }
        harness.writeReport("lacunas-saude")
    }

    @Test fun avisoNaHome() {
        val base = Scenarios.homeScenarios.getValue("normal_sensor")
        for (v in Matrix.REDUCED) harness.capture("lacunas", "home-urgente-sem-alerta", v, Chrome.PATIENT_HOME, waitForChart = true) {
            PatientHomeContent(base(v.dark).copy(alarmIssue = AlarmIssue.URGENT_LOW_OFF), {}, {}, {}, {}, {})
        }
        harness.writeReport("lacunas-home")
    }

    @Test fun relogioAvisaSozinho() {
        val wearOs = listOf(WearableFamilyUi(WearableFamily.WEAR_OS, WearableAlertSettings(true, emptyMap()), configured = true))
        val actions = WearableAlertsActions({}, { _, _ -> }, { _, _, _ -> }, {}, { _, _, _ -> }, {})
        shoot("relogio-nuvem") { WearableAlertsContent(WearableAlertsUi(wearOs, 30, WatchOwnAlarmsUi(noSignal = true, lowHigh = true, cloud = true)), actions) }
        shoot("relogio-so-local") { WearableAlertsContent(WearableAlertsUi(wearOs, 30, WatchOwnAlarmsUi(noSignal = true, lowHigh = false, cloud = false)), actions) }
        harness.writeReport("lacunas-relogio")
    }

    @Test fun fonteDireta() {
        val saved = FollowSettings(FollowKind.JUGGLUCO, "http://192.168.0.20:17580", OwnNsAuth.SECRET, "x", "Ana")
        fun settings(name: String, ui: DirectSourceUi, config: BedsideConfig) = shoot(name) {
            BedsideSettingsContent(config, PatientProfile(), emptyList(), BedsideSystemState(), {}, {}, {}, {}, {}, direct = ui, directOpen = true)
        }
        settings("fonte-vazia", DirectSourceUi(nowMs = now), BedsideConfig())
        settings("fonte-ok", DirectSourceUi(saved, result = FollowResult.Ok(listOf(FollowEntry(now - 120_000L, 112.0, "Flat"))), nowMs = now),
            BedsideConfig(source = BedsideConfig.SOURCE_DIRECT, returnAfterRestart = true))
        settings("fonte-recusada", DirectSourceUi(saved, result = FollowResult.Denied, nowMs = now), BedsideConfig(source = BedsideConfig.SOURCE_DIRECT))
        shoot("cabeceira-direta", Matrix.REDUCED) {
            BedsideContent(BedsideUiState(loaded = true, nowMs = now, valueMgDl = 112.0, arrow = "→", delta = 2, readingAtMs = now - 120_000L,
                zone = GlucoseZone.NORMAL, history = (35 downTo 0).map { GraphReading(now - 120_000L - it * 300_000L, 112f + it) },
                thresholds = GlucoseThresholds(), timeFormat = TimeFormat.H24, source = BedsideSource.DIRECT, sourceDetail = "Juggluco", patientName = "Ana",
                link = LinkHealth.OK, lastContactMs = now - 60_000L, charging = true, batteryPct = 82), {}, {}, {}, {},
                controlsInitiallyVisible = false, moveAgainstBurnIn = false)
        }
        harness.writeReport("lacunas-fonte")
    }
}
