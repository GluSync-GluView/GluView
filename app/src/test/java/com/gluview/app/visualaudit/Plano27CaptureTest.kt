package com.gluview.app.visualaudit

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import com.gluview.app.data.diary.DaySummary
import com.gluview.app.data.notificationsource.InstalledSensorApp
import com.gluview.app.data.notificationsource.NotificationAppCatalog.Family
import com.gluview.app.data.sensor.SetupState
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.bedside.BedsideAlarm
import com.gluview.app.bedside.BedsideConfig
import com.gluview.app.bedside.BedsideSource
import com.gluview.app.bedside.LinkHealth
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.ui.screen.bedside.BedsideContent
import com.gluview.app.data.ownnightscout.OwnNightscoutSync
import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.data.ownnightscout.OwnNsNetIssue
import com.gluview.app.data.ownnightscout.OwnNsPayload
import com.gluview.app.data.ownnightscout.OwnNsStatus
import com.gluview.app.ui.screen.integrations.ExternalIntegrationUiState
import com.gluview.app.ui.screen.integrations.IntegrationsContent
import com.gluview.app.ui.screen.integrations.OwnNightscoutContent
import com.gluview.app.ui.screen.integrations.OwnNightscoutEntry
import com.gluview.app.ui.screen.integrations.OwnNightscoutUi
import com.gluview.app.ui.screen.integrations.OwnNsUrlProblem
import com.gluview.app.ui.screen.bedside.BedsideUiState
import com.gluview.app.ui.screen.settings.BedsideMirrorOption
import com.gluview.app.ui.screen.settings.BedsideSettingsContent
import com.gluview.app.ui.screen.settings.BedsideSystemState
import com.gluview.app.util.TimeFormat
import com.gluview.app.domain.insights.GlucosePoint
import com.gluview.app.domain.insights.PeriodComparison
import com.gluview.app.domain.insights.SummaryPeriod
import com.gluview.app.domain.insights.WeekOverlay
import com.gluview.app.ui.components.chart.ChartAppearance
import com.gluview.app.ui.screen.dailypattern.DailyPatternContent
import com.gluview.app.ui.screen.dailypattern.PatternMode
import com.gluview.app.ui.screen.dailypattern.PatternPeriod
import com.gluview.app.ui.screen.dailypattern.WeekUiState
import com.gluview.app.ui.screen.home.PatientHomeContent
import com.gluview.app.ui.screen.sensorsetup.AppBridgeUi
import com.gluview.app.ui.screen.sensorsetup.SensorSetupContent
import com.gluview.app.ui.screen.sensorsetup.buildSensorOptions
import com.gluview.app.ui.screen.settings.SensorActions
import com.gluview.app.ui.screen.settings.SensorContent
import com.gluview.app.ui.screen.settings.SensorUi
import com.gluview.app.ui.screen.demo.DemoBanner
import com.gluview.app.ui.screen.summary.HomeInsightsContent
import com.gluview.app.ui.screen.summary.PeriodSummaryContent
import com.gluview.app.ui.screen.summary.SummaryUiState
import com.gluview.app.ui.screen.summary.VariabilityInfoSheet
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.GraphReading
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek
import java.time.Instant
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin

/**
 * Plano 27, Bloco C — extras de variabilidade no resumo, folha "O que é isso?" e sobreposição
 * semanal. Só com -Pgluview.visualaudit.screens=true.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class Plano27CaptureTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val run = System.getProperty("gluview.visualaudit.run")?.takeIf { it.isNotBlank() } ?: "local"
    private lateinit var harness: ScreenHarness
    private lateinit var savedZone: TimeZone

    @Before fun setUp() {
        assumeTrue("capturas de tela desligadas", System.getProperty("gluview.visualaudit.screens") == "true")
        savedZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(GlucoseFixtures.ZONE))
        harness = ScreenHarness(compose, run)
    }

    @After fun tearDown() {
        if (::harness.isInitialized) harness.writeReport("plano27")
        if (::savedZone.isInitialized) TimeZone.setDefault(savedZone)
    }

    private fun shoot(name: String, content: @Composable (Variant) -> Unit) {
        for (v in Matrix.REDUCED) harness.capture("plano27", name, v, Chrome.NONE) { content(v) }
    }

    private val zone = GlucoseFixtures.ZONE
    private val now = GlucoseFixtures.FIXED_NOW
    private val day = 86_400_000L
    private fun unit(v: Variant) = if (v.lang == "en") GlucoseUnit.MMOL_L else GlucoseUnit.MG_DL

    /** Mesma curva do plano 24: refeições, um dia ruim por semana, hipo de madrugada às vezes. */
    private val points: List<GlucosePoint> = (0 until 40 * 288).mapNotNull { i ->
        val t = now - 40 * day + i * 300_000L
        val local = Instant.ofEpochMilli(t).atZone(zone)
        val minute = local.hour * 60 + local.minute
        val dayIdx = i / 288
        if (dayIdx % 11 == 5 && minute in 600..900) return@mapNotNull null // buraco no sensor
        var v = 115 + 15 * sin(minute / 1440.0 * 2 * PI) + ((i * 7919) % 21 - 10)
        for (meal in listOf(420, 750, 1170)) {
            val d = minute - meal
            if (d in 0..180) v += (if (dayIdx % 7 == 3) 150 else 85) * sin(d / 180.0 * PI)
        }
        if (dayIdx % 6 == 1 && minute in 120..160) v = 58.0
        GlucosePoint(t, v)
    }

    @Test fun resumo() {
        val s7 = PeriodComparison.compare(SummaryPeriod.D7, points, 70.0, 180.0, now, zone)
        check(s7.extras != null) { "cenário deveria ter extras" }
        shoot("resumo-extras") { v ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                PeriodSummaryContent(SummaryUiState(SummaryPeriod.D7, s7, loading = false, unit = unit(v), visible = true), {})
            }
        }
        // Metade das leituras: cobertura < 70% → "dados insuficientes".
        val sparse = points.filterIndexed { i, _ -> i % 2 == 0 }
        val low = PeriodComparison.compare(SummaryPeriod.D7, sparse, 70.0, 180.0, now, zone)
        shoot("resumo-insuficiente") { v ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                PeriodSummaryContent(SummaryUiState(SummaryPeriod.D7, low, loading = false, unit = unit(v), visible = true), {})
            }
        }
        shoot("folha-o-que-e") { _ -> VariabilityInfoSheet() }
    }

    /** Linhas da Home (perfil + 7 dias) e a faixa da demonstração: escaparam do harness até a A8 (auditoria 28). */
    @Test fun inicioEDemonstracao() {
        val s7 = PeriodComparison.compare(SummaryPeriod.D7, points, 70.0, 180.0, now, zone)
        shoot("inicio-7-dias") { v ->
            // Surface como o da Home: a linha dos 7 dias herda dele a cor do texto (sem ele sai preta no tema escuro).
            Surface(color = MaterialTheme.colorScheme.background) {
                Column(Modifier.padding(16.dp)) {
                    HomeInsightsContent(SummaryUiState(SummaryPeriod.D7, s7, loading = false, unit = unit(v), visible = true),
                        prompt = true, onOpenProfile = {}, onOpenSummary = {}, onDismissPrompt = {})
                }
            }
        }
        shoot("faixa-demonstracao") { _ -> DemoBanner() }
    }

    @Test fun semana() {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val weekStart = WeekOverlay.weekStartOf(today).minusWeeks(1)
        val overlay = WeekOverlay.build(points, weekStart, zone, 180.0)
        val base = WeekUiState(weekStart = weekStart, overlay = overlay, isCurrentWeek = false)
        shoot("semana") { v ->
            DailyPatternContent(
                period = PatternPeriod.D7, points = emptyList(), isLoading = false, error = null,
                appearance = ChartAppearance(dark = v.dark), onPeriodSelected = {},
                mode = PatternMode.WEEK, week = base.copy(unit = unit(v))
            )
        }
        shoot("semana-destaque") { v ->
            DailyPatternContent(
                period = PatternPeriod.D7, points = emptyList(), isLoading = false, error = null,
                appearance = ChartAppearance(dark = v.dark), onPeriodSelected = {},
                mode = PatternMode.WEEK, week = base.copy(unit = unit(v), selected = weekStart.plusDays(3))
            )
        }
        shoot("semana-filtro") { v ->
            DailyPatternContent(
                period = PatternPeriod.D7, points = emptyList(), isLoading = false, error = null,
                appearance = ChartAppearance(dark = v.dark), onPeriodSelected = {},
                mode = PatternMode.WEEK,
                week = base.copy(unit = unit(v), onlyEvents = true, visibleDays = DayOfWeek.entries.toSet() - DayOfWeek.SUNDAY)
            )
        }
    }
    // ── Bloco A: leitor de notificações e broadcast do xDrip+/Juggluco ──
    @Test fun notificacao() {
        val options = buildSensorOptions(DataSourceType.SIBIONICS_CHINES.id, null) { true }
        val apps = listOf(
            InstalledSensorApp("com.dexcom.g7", "Dexcom G7", Family.DEXCOM),
            InstalledSensorApp("com.freestylelibre3.app", "FreeStyle Libre 3", Family.LIBRE),
            InstalledSensorApp("com.camdiab.fx_alert.mmoll", "CamAPS FX", Family.CAMAPS)
        )
        fun setup(state: SetupState, bridge: AppBridgeUi = AppBridgeUi()) = @Composable { _: Variant ->
            SensorSetupContent(state, options, {}, {}, {}, {}, {}, {}, {}, appBridge = bridge, ownPackage = "com.gluview.app")
        }
        // Perfis altos: a lista de apps e o Concluir ficam abaixo da dobra e também são auditados.
        val tall = Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "alto", heightDp = 2000)) }
        fun shootTall(name: String, content: @Composable (Variant) -> Unit) {
            for (v in tall) harness.capture("plano27", name, v, Chrome.NONE) { content(v) }
        }
        val notif = SetupState.AppSource(DataSourceType.NOTIFICATION_APP)
        // A lista de sensores é longa: a seção "Pelo app oficial" fica no fim.
        for (v in Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "muitoalto", heightDp = 4200)) }) {
            harness.capture("plano27", "app-escolher", v, Chrome.NONE) { setup(SetupState.ChoosingSensor)(v) }
        }
        shootTall("app-sem-acesso", setup(notif, AppBridgeUi(accessGranted = false, apps = apps, loaded = true)))
        shootTall("app-pronto-concluir", setup(notif, AppBridgeUi(accessGranted = true, apps = apps, selected = "com.dexcom.g7", loaded = true)))
        shootTall("app-nenhum-instalado", setup(notif, AppBridgeUi(accessGranted = true, apps = emptyList(), loaded = true)))
        shootTall("app-broadcast", setup(SetupState.AppSource(DataSourceType.XDRIP_BROADCAST_IN)))
        shoot("app-pronto", setup(SetupState.Ready(DataSourceType.NOTIFICATION_APP, 0)))
        shootTall("app-ajustes-sem-acesso") { _ ->
            SensorContent(
                SensorUi("NOTIFICATION_APP", true, 14, 20, "ALL", appBridgeLabel = "Dexcom G7", appBridgeAccessMissing = true),
                SensorActions({}, {}, {}, {}, {}, {}, {}), onBack = null
            )
        }
        shootTall("app-ajustes-broadcast") { _ ->
            SensorContent(SensorUi("XDRIP_BROADCAST_IN", true, 14, 20, "ALL"), SensorActions({}, {}, {}, {}, {}, {}, {}), onBack = null)
        }
        // Fonte por notificação não usa Bluetooth: Home sem ícone BT nem "Conectado" (isSensorSource = usesBluetooth).
        val home = Scenarios.homeScenarios.getValue("fonte_glusync")
        for (v in Matrix.REDUCED) harness.capture("plano27", "app-home-sem-acesso", v, Chrome.PATIENT_HOME, waitForChart = true) {
            PatientHomeContent(home(v.dark).copy(diaryToday = DaySummary(), appBridgeAccessMissing = true), {}, {}, {}, {}, {})
        }
    }
    // ── Bloco E: Nightscout próprio ──
    @Test fun nightscoutProprio() {
        // Perfil alto: a situação fica abaixo da dobra e também é auditada.
        val tall = Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "alto", heightDp = 2600)) }
        fun shot(name: String, ui: OwnNightscoutUi) {
            for (v in tall) harness.capture("plano27", name, v, Chrome.NONE) {
                OwnNightscoutContent(ui, {}, {}, {}, {}, {}, {}, {}, {}, {}, nowMs = now)
            }
        }
        shot("ns-vazio", OwnNightscoutUi())
        shot("ns-ok", OwnNightscoutUi(
            enabled = true, url = "https://meu-nightscout.herokuapp.com", hasSavedCredential = true,
            test = OwnNightscoutSync.TestResult.Ok(OwnNsPayload.ServerInfo("Nightscout da Ana", "15.0.2"), OwnNsPayload.Access.WRITE),
            status = OwnNsStatus(lastOkMs = now - 3 * 60_000L), pending = OwnNightscoutSync.Pending(0, 0)))
        shot("ns-erros", OwnNightscoutUi(
            enabled = true, url = "http://192.168.0.10:1337", auth = OwnNsAuth.TOKEN, urlProblem = OwnNsUrlProblem.NOT_HTTPS,
            missingCredential = true, test = OwnNightscoutSync.TestResult.Denied,
            status = OwnNsStatus(lastOkMs = now - 2 * 3_600_000L, lastError = "auth", lastErrorMs = now - 4 * 60_000L),
            pending = OwnNightscoutSync.Pending(24, 3), loopWarning = true, fromCloud = true))
        shot("ns-glusync", OwnNightscoutUi(
            enabled = true, url = "https://glusync.onrender.com", hasSavedCredential = true, isGluSync = true,
            test = OwnNightscoutSync.TestResult.Unreachable(OwnNsNetIssue.HOST),
            status = OwnNsStatus(lastError = "http 502", lastErrorMs = now - 60_000L), pending = OwnNightscoutSync.Pending(1, 0)))
        shot("ns-somente-leitura", OwnNightscoutUi(
            enabled = false, url = "https://ns.exemplo.com", auth = OwnNsAuth.TOKEN, hasSavedCredential = true,
            test = OwnNightscoutSync.TestResult.Ok(OwnNsPayload.ServerInfo("nightscout", "14.2.6"), OwnNsPayload.Access.READ_ONLY),
            pending = OwnNightscoutSync.Pending(1, 1)))
        // Integrações: a porta de entrada nova, acima do AndroidAPS.
        for (v in tall) harness.capture("plano27", "ns-integracoes", v, Chrome.NONE) {
            IntegrationsContent(ExternalIntegrationUiState(loading = false), false, {}, {}, {}, {}, {}, {}, nowMs = now,
                extra = { OwnNightscoutEntry {} })
        }
    }

    // ── Bloco D: modo cabeceira ──
    @Test fun cabeceira() {
        // 3 h que terminam na leitura mostrada (subida até ~180 no meio e volta).
        fun hist(end: Float, endAt: Long = now - 2 * 60_000L) = (35 downTo 0).map { i ->
            GraphReading(endAt - i * 5 * 60_000L, end + 70f * sin(PI * i / 35.0).toFloat())
        }
        val history = hist(112f)
        val base = BedsideUiState(
            loaded = true, nowMs = now, valueMgDl = 112.0, arrow = "→", delta = 2, readingAtMs = now - 2 * 60_000L,
            zone = GlucoseZone.NORMAL, history = history, thresholds = GlucoseThresholds(),
            timeFormat = TimeFormat.H24, source = BedsideSource.FOLLOWER, patientName = "Ana", link = LinkHealth.OK,
            lastContactMs = now - 60_000L, charging = true, batteryPct = 82
        )
        fun shot(name: String, variants: List<Variant> = Matrix.REDUCED, controls: Boolean = false, state: (Variant) -> BedsideUiState) {
            for (v in variants) harness.capture("plano27", name, v, Chrome.NONE) {
                BedsideContent(state(v), {}, {}, {}, {}, controlsInitiallyVisible = controls, moveAgainstBurnIn = false)
            }
        }
        shot("cab-dia") { v -> base.copy(unit = unit(v)) }
        shot("cab-noite") { v -> base.copy(unit = unit(v), night = true) }
        shot("cab-noite-vermelho") { v ->
            base.copy(unit = unit(v), night = true, red = true, history = hist(66f), valueMgDl = 66.0, arrow = "↘", delta = -3, zone = GlucoseZone.LOW,
                alarm = BedsideAlarm.LOW, ringing = false, silencedUntilMs = now + 15 * 60_000L)
        }
        shot("cab-alarme-hipo") { v ->
            base.copy(unit = unit(v), night = true, history = hist(52f), valueMgDl = 52.0, arrow = "↓", delta = -6, zone = GlucoseZone.URGENT_LOW,
                alarm = BedsideAlarm.URGENT_LOW, ringing = true)
        }
        shot("cab-alarme-sem-conexao") { v ->
            base.copy(unit = unit(v), night = true, source = BedsideSource.MIRROR, link = LinkHealth.DOWN,
                readingAtMs = now - 26 * 60_000L, history = hist(112f, now - 26 * 60_000L), alarm = BedsideAlarm.NO_LINK,
                ringing = true)
        }
        shot("cab-sem-leitura") { v ->
            base.copy(unit = unit(v), readingAtMs = now - 26 * 60_000L, history = hist(112f, now - 26 * 60_000L),
                alarm = BedsideAlarm.NO_DATA, ringing = false,
                silencedUntilMs = now + 30 * 60_000L, charging = false, batteryPct = 41, serviceStopped = true)
        }
        shot("cab-esperando") { v ->
            base.copy(unit = unit(v), valueMgDl = null, readingAtMs = 0L, zone = null, history = emptyList(),
                source = BedsideSource.SENSOR, link = LinkHealth.NA)
        }
        shot("cab-botoes", controls = true) { v -> base.copy(unit = unit(v)) }
        val landscape = Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "deitado",
            widthDp = it.profile.heightDp, heightDp = it.profile.widthDp)) }
        shot("cab-paisagem", landscape) { v -> base.copy(unit = unit(v), night = true) }
        shot("cab-paisagem-alarme", landscape) { v ->
            base.copy(unit = unit(v), night = true, charging = false, batteryPct = 64, alarm = BedsideAlarm.CHARGER_OFF, ringing = true)
        }

        // Ajustes › Modo cabeceira (perfil alto: tudo abaixo da dobra também é auditado).
        val tall = Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "alto", heightDp = 2600)) }
        for (v in tall) harness.capture("plano27", "cab-ajustes", v, Chrome.NONE) {
            BedsideSettingsContent(BedsideConfig(), PatientProfile(), emptyList(), BedsideSystemState(), {}, {}, {}, {}, {})
        }
        for (v in tall) harness.capture("plano27", "cab-ajustes-avisos", v, Chrome.NONE) {
            BedsideSettingsContent(
                BedsideConfig(nightFromProfile = false, autoOpenOnCharge = true, redAtNight = true, source = "a1b2"),
                PatientProfile(), listOf(BedsideMirrorOption("a1b2", "Ana")),
                BedsideSystemState(canDrawOverlays = false, batteryExempt = false), {}, {}, {}, {}, {}
            )
        }
    }
}
