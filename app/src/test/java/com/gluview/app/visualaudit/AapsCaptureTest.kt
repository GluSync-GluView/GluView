package com.gluview.app.visualaudit

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import com.gluview.app.data.aaps.AapsLiveStatus
import com.gluview.app.data.aaps.AapsTreatments
import com.gluview.app.data.diary.DaySummary
import com.gluview.app.nightscout.CareAges
import com.gluview.app.ui.screen.aaps.AapsContent
import com.gluview.app.ui.screen.aaps.AapsUiState
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.ui.screen.diary.DiaryContent
import com.gluview.app.ui.screen.home.PatientHomeContent
import com.gluview.app.ui.screen.integrations.AapsFeed
import com.gluview.app.ui.screen.integrations.AapsSettingContent
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.TimeZone

/** Plano 25, L1 — integração com o AndroidAPS. Só com -Pgluview.visualaudit.screens=true. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AapsCaptureTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val run = System.getProperty("gluview.visualaudit.run")?.takeIf { it.isNotBlank() } ?: "local"
    private lateinit var harness: ScreenHarness
    private lateinit var savedZone: TimeZone
    private val now = GlucoseFixtures.FIXED_NOW

    @Before fun setUp() {
        assumeTrue("capturas de tela desligadas", System.getProperty("gluview.visualaudit.screens") == "true")
        savedZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(GlucoseFixtures.ZONE))
        harness = ScreenHarness(compose, run)
    }

    @After fun tearDown() {
        if (::harness.isInitialized) harness.writeReport("aaps")
        if (::savedZone.isInitialized) TimeZone.setDefault(savedZone)
    }

    // Curvas de 3 h (37 pontos de 5 em 5 min) partindo dos 132 mg/dL de agora.
    private val iob = (0..36).map { 132 - it * 22 / 36 }
    private val cob = (0..36).map { 132 + (if (it < 12) it * 4 else 48 - (it - 12) * 2).coerceAtLeast(-10) }
    private val zt = (0..36).map { (132 - it * 2).coerceAtLeast(80) }
    private val uam = (0..36).map { 132 + it }
    private val status = AapsLiveStatus.parse(mapOf(
        "glucoseMgdl" to 132.0, "glucoseTimeStamp" to now - 60_000L,
        "iob" to 1.25, "basalIob" to 0.25, "cob" to 18.0,
        "suggestedTimeStamp" to now - 60_000L, "suggested" to """{"eventualBG":110,"reason":"COB 18","predBGs":{"IOB":$iob,"COB":$cob,"ZT":$zt,"UAM":$uam}}""",
        "basalTimeStamp" to now - 60_000L, "baseBasal" to 0.8, "profile" to "Padrão",
        "tempBasalStart" to now - 10 * 60_000L, "tempBasalDurationInMinutes" to 30L, "tempBasalPercent" to 150,
        "pumpReservoir" to 112.5, "pumpBattery" to 60, "pumpStatus" to "Normal"
    ), now)!!

    private fun shoot(name: String, chrome: Chrome = Chrome.NONE, chart: Boolean = false, content: @Composable (Variant) -> Unit) {
        for (v in Matrix.REDUCED) harness.capture("aaps", name, v, chrome, waitForChart = chart) { content(v) }
    }

    @Test fun home() {
        val base = Scenarios.homeScenarios.getValue("normal_sensor")
        shoot("home-com-aaps", Chrome.PATIENT_HOME, chart = true) { v ->
            PatientHomeContent(base(v.dark).copy(diaryToday = DaySummary(), aapsStatus = status), {}, {}, {}, {}, {})
        }
        shoot("home-aaps-antigo", Chrome.PATIENT_HOME, chart = true) { v ->
            PatientHomeContent(base(v.dark).copy(diaryToday = DaySummary(), aapsStatus = status.copy(atMs = now - 25 * 60_000L)), {}, {}, {}, {}, {})
        }
    }

    // Aba AAPS: estado, doses, trocas da bomba e o passo a passo (aberto sem estado, fechado com estado).
    @Test fun aba() {
        val ages = CareAges(sensorSince = now - 10 * 86_400_000L, cannulaSince = now - 80 * 3_600_000L,
            insulinSince = now - 50 * 3_600_000L, batterySince = null)
        val ok = AapsUiState(loading = false, status = status, feed = AapsFeed.OK, ages = ages, aapsPackage = "info.nightscout.androidaps",
            pairingAvailable = true, pairedRole = "MealAssistant", paired = true)
        shoot("aba-ok") { _ -> AapsContent(ok, now, onOpenAaps = {}, onDiary = {}, onSettings = {}, onRecord = {}) }
        shoot("aba-antigo-sem-pareamento") { _ ->
            AapsContent(ok.copy(status = status.copy(atMs = now - 25 * 60_000L), paired = false, pairedRole = null), now,
                onOpenAaps = {}, onDiary = {}, onSettings = {}, onRecord = {})
        }
        shoot("aba-sem-estado-sem-aaps") { _ ->
            AapsContent(AapsUiState(loading = false, ages = CareAges(null, null, null, null), pairingAvailable = true), now,
                onOpenAaps = null, onDiary = {}, onSettings = {}, onRecord = {})
        }
    }

    @Test fun ajuste() {
        shoot("ajuste-desligado") { _ ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                AapsSettingContent(enabled = false, installed = true, status = null, feed = AapsFeed.UNKNOWN, now = now, onEnabled = {})
            }
        }
        shoot("ajuste-ok") { _ ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                // Como no release (L1.10 desligada): o passo 4 diz que o diário ainda não vai ao AAPS.
                AapsSettingContent(enabled = true, installed = true, status = status, feed = AapsFeed.OK, now = now, onEnabled = {},
                    pairingAvailable = false)
            }
        }
        shoot("ajuste-atrasado-sem-aaps") { _ ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                AapsSettingContent(enabled = true, installed = false, status = status.copy(glucoseAtMs = now - 20 * 60_000L),
                    feed = AapsFeed.BEHIND, now = now, onEnabled = {})
            }
        }
    }

    @Test fun diario() {
        val day = Instant.ofEpochMilli(now).atZone(GlucoseFixtures.ZONE).toLocalDate()
        val t = now - 2 * 3_600_000L
        val fromAaps = AapsTreatments.parse("""[{"insulin":4.5,"isSMB":false,"type":"NORMAL","isValid":true,"date":$t},
            {"carbs":45,"isValid":true,"date":${t - 60_000L}}]""").map { AapsTreatments.toEntry(it, "", now).copy(sgvAtEvent = 128.0) }
        val mine = EventLogEntity(occurredAt = now - 5 * 3_600_000L, type = "meal", value = 30.0, sgvAtEvent = 110.0)
        val entries = (fromAaps + mine).sortedByDescending { it.occurredAt }
        shoot("diario-com-aaps") { v ->
            DiaryContent(
                day = day, entries = entries, summary = DaySummary.of(entries),
                unit = if (v.lang == "en") GlucoseUnit.MMOL_L else GlucoseUnit.MG_DL,
                timeFormat = if (v.lang == "en") TimeFormat.H12 else TimeFormat.H24, cloudOn = true,
                onBack = {}, onPrevDay = {}, onNextDay = {}, onToday = {}, onAdd = {}, onOpen = {}, onDelete = {},
                onCatalog = {}, onReminders = {}, onExport = { _, _ -> }, nowMs = now
            )
        }
    }
}
