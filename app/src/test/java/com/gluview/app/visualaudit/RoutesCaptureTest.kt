package com.gluview.app.visualaudit

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.gluview.app.data.datastore.HealthConnectToggles
import com.gluview.app.data.diary.FoodItem
import com.gluview.app.data.diary.MealItem
import com.gluview.app.data.health.HealthConnectStatus
import com.gluview.app.data.local.entity.FoodEntity
import com.gluview.app.data.local.entity.InsulinEntity
import com.gluview.app.data.local.entity.MealFavoriteEntity
import com.gluview.app.data.local.entity.MedicationEntity
import com.gluview.app.data.local.entity.ReminderEntity
import com.gluview.app.data.local.entity.ReminderLogEntity
import com.gluview.app.data.remote.dto.CaregiverLinkViewDto
import com.gluview.app.data.update.UpdateInstaller
import com.gluview.app.data.update.UpdatePreferences
import com.gluview.app.mirror.FollowedView
import com.gluview.app.mirror.MirrorServerStatus
import com.gluview.app.mirror.MirrorSettings
import com.gluview.app.mirror.SharedFollower
import com.gluview.app.nightscout.AapsStatus
import com.gluview.app.nightscout.CareAges
import com.gluview.app.overlay.FloatingConfig
import com.gluview.app.therapy.CalAddResult
import com.gluview.app.therapy.StoredCalPair
import com.gluview.app.therapy.TherapySnapshot
import com.gluview.app.ui.screen.caregiver.CaregiverContent
import com.gluview.app.ui.screen.caregiver.CaregiverItem
import com.gluview.app.ui.screen.caregiver.CaregiverUiState
import com.gluview.app.ui.screen.diary.DiaryCatalogActions
import com.gluview.app.ui.screen.diary.DiaryCatalogContent
import com.gluview.app.ui.screen.diary.MealDraft
import com.gluview.app.ui.screen.diary.MealEditorActions
import com.gluview.app.ui.screen.diary.MealEditorContent
import com.gluview.app.ui.screen.health.HealthConnectContent
import com.gluview.app.ui.screen.mirror.MirrorActions
import com.gluview.app.ui.screen.mirror.MirrorContent
import com.gluview.app.ui.screen.nightscout.NightscoutHubContent
import com.gluview.app.ui.screen.nightscout.NightscoutReportsContent
import com.gluview.app.ui.screen.reminders.RemindersContent
import com.gluview.app.ui.screen.settings.FloatingSettingsContent
import com.gluview.app.ui.screen.settings.HomeSettingsContent
import com.gluview.app.ui.screen.therapy.BolusContent
import com.gluview.app.ui.screen.therapy.CalUi
import com.gluview.app.ui.screen.therapy.CalibrationContent
import com.gluview.app.ui.screen.therapy.TherapyProfileContent
import com.gluview.app.ui.screen.updates.CheckMessage
import com.gluview.app.ui.screen.updates.UpdatesActions
import com.gluview.app.ui.screen.updates.UpdatesContent
import com.gluview.app.ui.screen.updates.UpdatesUi
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.UiText
import com.gluview.mirror.LinkStatus
import com.gluview.mirror.LocalHttpServer
import com.gluview.mirror.MirrorCandidate
import com.gluview.mirror.MirrorReading
import com.gluview.mirror.MirrorThresholds
import com.gluview.therapy.Block
import com.gluview.therapy.CalPair
import com.gluview.therapy.CalRejection
import com.gluview.therapy.Calibration
import com.gluview.therapy.Carbs
import com.gluview.therapy.CurrentGlucose
import com.gluview.therapy.Dose
import com.gluview.therapy.InsulinPreset
import com.gluview.therapy.RLimits
import com.gluview.therapy.RPoint
import com.gluview.therapy.Schedule
import com.gluview.therapy.SmoothingMethod
import com.gluview.therapy.TherapyProfile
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
import kotlin.math.PI
import kotlin.math.sin

/**
 * Auditoria 28, A7 — as 14 rotas que ainda não tinham captura (calibração, bolus, perfil terapêutico,
 * Health Connect, espelho, lembretes, refeição, cadastros do diário, Nightscout, cuidador, atualizações,
 * Início e janela flutuante). Só com -Pgluview.visualaudit.screens=true.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class RoutesCaptureTest {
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
        if (::harness.isInitialized) harness.writeReport("rotas")
        if (::savedZone.isInitialized) TimeZone.setDefault(savedZone)
    }

    private val now = GlucoseFixtures.FIXED_NOW
    private val min = 60_000L
    private val hour = 3_600_000L
    private val day = 86_400_000L
    private fun unit(v: Variant) = if (v.lang == "en") GlucoseUnit.MMOL_L else GlucoseUnit.MG_DL

    private fun shoot(name: String, content: @Composable (Variant) -> Unit) {
        for (v in Matrix.REDUCED) harness.capture("rotas", name, v, Chrome.NONE) { content(v) }
    }

    /** Telas compridas: o perfil alto põe o fim da página na foto (e na auditoria). */
    private fun shootTall(name: String, content: @Composable (Variant) -> Unit) {
        val tall = Matrix.REDUCED.map { it.copy(profile = it.profile.copy(name = it.profile.name + "alto", heightDp = 2600)) }
        for (v in tall) harness.capture("rotas", name, v, Chrome.NONE) { content(v) }
    }

    // ── Calibração ──
    @Test fun calibracao() {
        val sensor = "3MH00ABCDEF"
        val pairs = listOf(
            CalPair(now - 26 * hour, 142.0, 128.0),
            CalPair(now - 14 * hour, 88.0, 97.0),
            CalPair(now - 2 * hour, 201.0, 186.0)
        ).map { StoredCalPair(sensor, it) }
        val fit = Calibration.fit(pairs.map { it.pair }, now)
        val active = (fit as Calibration.Fit.Ok).calibration
        fun content(v: Variant, enabled: Boolean, ui: CalUi, last: CalAddResult?) =
            @Composable { CalibrationContent(enabled, SmoothingMethod.KALMAN, unit(v), ui, last, {}, {}, {}, {}, {}, {}) }
        shoot("calibracao-desligada") { v -> content(v, false, CalUi(null, emptyList(), null), null)() }
        shoot("calibracao-sem-sensor") { v -> content(v, true, CalUi(null, emptyList(), null), null)() }
        shootTall("calibracao-ativa") { v -> content(v, true, CalUi(sensor, pairs, fit), CalAddResult.Added(active, null))() }
        shootTall("calibracao-recusada") { v ->
            content(v, true, CalUi(sensor, pairs.take(1), Calibration.fit(pairs.take(1).map { it.pair }, now)),
                CalAddResult.Rejected(CalRejection.FAST_CHANGE))()
        }
    }

    // ── Perfil terapêutico e bolus ──
    private val profile = TherapyProfile(
        isf = Schedule(listOf(Block(0, 45.0), Block(360, 38.0), Block(1080, 50.0))),
        ic = Schedule(listOf(Block(0, 12.0), Block(720, 9.0)))
    )

    @Test fun perfilTerapeutico() {
        shootTall("perfil-terapeutico") { v -> TherapyProfileContent(profile, unit(v), savedMsg = true, {}, {}, {}) }
        shootTall("perfil-terapeutico-erros") { v ->
            TherapyProfileContent(profile.copy(insulin = InsulinPreset.CUSTOM, customPeakMin = 20.0, targetLow = Schedule.single(150.0)),
                unit(v), savedMsg = false, {}, {}, {})
        }
    }

    @Test fun bolus() {
        val snap = TherapySnapshot(
            nowMs = now, minuteOfDay = 12 * 60 + 30,
            doses = listOf(Dose(now - 100 * min, 4.0)), carbs = listOf(Carbs(now - 100 * min, 45.0)),
            glucose = CurrentGlucose(212.0, 3, 18.0), delta5 = 4.0, iob = null, cob = null
        )
        fun content(v: Variant, aaps: Boolean = false, enabled: Boolean = true, profile: TherapyProfile? = this.profile, saved: Boolean = false) =
            @Composable { BolusContent(aaps, enabled, true, profile, snap, unit(v), saved, {}, {}, {}, { _, _ -> }, {}, {}) }
        shoot("bolus-aviso") { v -> content(v, enabled = false)() }
        shoot("bolus-androidaps") { v -> content(v, aaps = true)() }
        shoot("bolus-sem-perfil") { v -> content(v, profile = null)() }
        shootTall("bolus-calculadora") { v -> content(v, saved = true)() }
        shootTall("bolus-glicemia-baixa") { v ->
            BolusContent(false, true, true, profile, snap.copy(glucose = CurrentGlucose(62.0, 2, -12.0), delta5 = -3.0),
                unit(v), false, {}, {}, {}, { _, _ -> }, {}, {})
        }
    }

    // ── Health Connect ──
    @Test fun healthConnect() {
        fun content(status: HealthConnectStatus, toggles: HealthConnectToggles, missing: Set<String>, lastSync: Long, error: String) =
            @Composable {
                HealthConnectContent(status, toggles, missing, 7, lastSync, error, false, TimeFormat.H24,
                    {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        val some = HealthConnectToggles(writeGlucose = true, readActivity = true, readSleep = true, readExercise = true)
        shootTall("hc-nao-instalado") { content(HealthConnectStatus.NOT_INSTALLED, HealthConnectToggles(), emptySet(), 0L, "")() }
        shootTall("hc-sem-permissao") { content(HealthConnectStatus.AVAILABLE, some, setOf("sono"), 0L, "")() }
        shootTall("hc-sincronizado") {
            content(HealthConnectStatus.AVAILABLE, some.copy(readNutrition = true, writeNutrition = true), emptySet(),
                now - 12 * min, "SecurityException: leitura negada")()
        }
    }

    // ── Espelho ──
    @Test fun espelho() {
        val none = object : MirrorActions {}
        val followed = listOf(
            FollowedView("aa11", "Maria Eduarda Albuquerque", MirrorReading(now - 2 * min, 132.0, "FortyFiveUp"), LinkStatus.OK,
                now - min, "192.168.0.20:17580", null, MirrorThresholds()),
            FollowedView("bb22", "Pedro", MirrorReading(now - 48 * min, 240.0, "Flat"), LinkStatus.DOWN,
                now - 45 * min, null, "connect timed out", MirrorThresholds())
        )
        val settings = MirrorSettings(
            shareEnabled = true, patientName = "Felipe",
            shared = listOf(SharedFollower("cc33", "k", "Mãe", now - 30 * day), SharedFollower("dd44", "k", "", now - day)),
            httpEnabled = true, httpOnWifi = true, httpSecret = "curta", publicHost = "felipe.duckdns.org"
        )
        val status = MirrorServerStatus(
            shareRunning = true, connectedFollowers = setOf("cc33"), httpRunning = true, wifiAddress = "192.168.0.12",
            candidates = listOf(
                MirrorCandidate(MirrorCandidate.Kind.LAN, "192.168.0.12", 17580),
                MirrorCandidate(MirrorCandidate.Kind.IPV6, "2804:14c:5b80:8a1c::1", 17580),
                MirrorCandidate(MirrorCandidate.Kind.PUBLIC, "felipe.duckdns.org", 17580)
            )
        )
        val requests = listOf(
            LocalHttpServer.RequestLog(now - min, "192.168.0.31", "/sgv.json", 200),
            LocalHttpServer.RequestLog(now - 6 * min, "192.168.0.31", "/api/v1/entries.json", 401)
        )
        shootTall("espelho-vazio") { MirrorContent(MirrorSettings(), emptyList(), MirrorServerStatus(), false, now, null, emptyList(), none, {}) }
        shootTall("espelho-completo") { MirrorContent(settings, followed, status, false, now, "192.168.0.12", requests, none, {}) }
        shootTall("espelho-seguidor") {
            MirrorContent(MirrorSettings(), followed, MirrorServerStatus(error = "Porta 17580 em uso"), true, now, null, emptyList(), none, {})
        }
    }

    // ── Lembretes ──
    @Test fun lembretes() {
        val insulins = listOf(InsulinEntity(name = "Tresiba", kind = "basal"), InsulinEntity(name = "Fiasp", kind = "rapid"))
        val meds = listOf(MedicationEntity(name = "Metformina", defaultDose = 850.0, unit = "mg"))
        val reminders = listOf(
            ReminderEntity(id = 1, title = "Tresiba 18 U", kind = "insulin", timesCsv = "1320"),
            ReminderEntity(id = 2, title = "", kind = "measure", timesCsv = "420,720,1140", daysMask = 0b0011111),
            ReminderEntity(id = 3, title = "Trocar a cânula e conferir o reservatório da bomba", kind = "custom",
                timesCsv = "540", daysMask = 0b1000001, enabled = false)
        )
        val log = listOf(
            ReminderLogEntity(reminderId = 2, scheduledAt = now - 5 * hour, action = "done", at = now - 5 * hour + 4 * min),
            ReminderLogEntity(reminderId = 1, scheduledAt = now - 2 * hour, action = "snoozed", at = now - 2 * hour),
            ReminderLogEntity(reminderId = 2, scheduledAt = now - hour, action = "suppressed", at = now - hour)
        )
        shoot("lembretes-vazio") {
            RemindersContent(emptyList(), emptyList(), emptyList(), emptyList(), false, exactAllowed = false, notificationsAllowed = false,
                TimeFormat.H24, {}, {}, {}, {}, { _, _ -> }, {}, {}, {})
        }
        shootTall("lembretes") {
            RemindersContent(reminders, insulins, meds, log, true, exactAllowed = true, notificationsAllowed = true,
                TimeFormat.H24, {}, {}, {}, {}, { _, _ -> }, {}, {}, {})
        }
    }

    // ── Refeição e cadastros do diário ──
    @Test fun refeicao() {
        val none = object : MealEditorActions {}
        val draft = MealDraft(
            occurredAt = now - 20 * min,
            items = listOf(
                MealItem("taco:arroz", "Arroz branco cozido", 150.0, 42.0, 192.0, portionText = "3 × colher de servir"),
                MealItem("user:pao", "Pão de queijo caseiro da vovó", 80.0, 27.2, 264.0)
            ),
            extraCarbsText = "10", notes = "Almoço no restaurante"
        )
        val results = listOf(
            FoodItem("taco:feijao", "Feijão carioca cozido", 13.6, 76.0, 4.8, 0.5, emptyList(), isUser = false),
            FoodItem("user:feijoada", "Feijoada completa da minha mãe", 11.0, 190.0, 12.0, 11.0, emptyList(), isUser = true)
        )
        val favorites = listOf(MealFavoriteEntity(name = "Café da manhã", carbsG = 45.0), MealFavoriteEntity(name = "Lanche", carbsG = 22.5))
        shoot("refeicao-nova") { MealEditorContent(MealDraft(occurredAt = now), "", emptyList(), favorites, TimeFormat.H24, {}, none) }
        shootTall("refeicao-busca") { MealEditorContent(draft, "feij", results, emptyList(), TimeFormat.H24, {}, none) }
        shoot("refeicao-nada-achado") { MealEditorContent(draft, "tapioca de chocolate", emptyList(), emptyList(), TimeFormat.H24, {}, none) }
    }

    @Test fun cadastrosDiario() {
        val none = object : DiaryCatalogActions {}
        shoot("cadastros-vazio") { DiaryCatalogContent(emptyList(), emptyList(), emptyList(), {}, none) }
        shootTall("cadastros") {
            DiaryCatalogContent(
                listOf(InsulinEntity(name = "Tresiba", kind = "basal"), InsulinEntity(name = "Fiasp", kind = "rapid"),
                    InsulinEntity(name = "Humalog Mix 25", kind = "mixed")),
                listOf(MedicationEntity(name = "Metformina", defaultDose = 850.0, unit = "mg"),
                    MedicationEntity(name = "Levotiroxina sódica", defaultDose = 1.0, unit = "comprimido")),
                listOf(FoodEntity(name = "Pão de queijo caseiro da vovó", carbsPer100 = 34.0, kcalPer100 = 330.0)),
                {}, none
            )
        }
    }

    // ── Nightscout: cuidados e relatórios ──
    @Test fun nightscoutCuidados() {
        val ages = CareAges(sensorSince = now - 10 * day, cannulaSince = now - 80 * hour, insulinSince = now - 50 * hour, batterySince = null)
        val aaps = AapsStatus(
            atMs = now - 4 * min, device = "openaps://samsung SM-S711B", reservoirU = 112.0, pumpBatteryPct = 64, pumpStatus = "normal",
            suspended = false, iob = 2.35, basalIob = 0.4, cob = 18.0, tempBasalRate = 1.15, tempBasalMin = 30, eventualBg = 138.0,
            loopAtMs = now - 4 * min, enacted = true, reason = "COB: 18, Dev: 12, BGI: -2.1, ISF: 45, CR: 10, Target: 100",
            uploaderBatteryPct = 81
        )
        shootTall("cuidados") { NightscoutHubContent(ages, aaps, false, now, {}, {}, { _, _ -> }) }
        shoot("cuidados-sem-bomba") { NightscoutHubContent(CareAges(null, null, null, null), null, false, now, {}, {}, { _, _ -> }) }
        shoot("cuidados-carregando") { NightscoutHubContent(null, null, true, now, {}, {}, { _, _ -> }) }
    }

    @Test fun nightscoutRelatorios() {
        // 14 dias de curva, a mesma forma do plano 24 (picos depois das refeições e uma hipo de madrugada às vezes).
        val zone = GlucoseFixtures.ZONE
        val points = (0 until 14 * 288).map { i ->
            val t = now - 14 * day + i * 300_000L
            val local = Instant.ofEpochMilli(t).atZone(zone)
            val minute = local.hour * 60 + local.minute
            var v = 115 + 15 * sin(minute / 1440.0 * 2 * PI) + ((i * 7919) % 21 - 10)
            for (meal in listOf(420, 750, 1170)) {
                val d = minute - meal
                if (d in 0..180) v += (if (i / 288 % 7 == 3) 150 else 85) * sin(d / 180.0 * PI)
            }
            if (i / 288 % 6 == 1 && minute in 120..160) v = 58.0
            RPoint(t, v)
        }
        val tabs = listOf("diario", "distribuicao", "por-hora", "semanal", "metas")
        tabs.forEachIndexed { i, tab ->
            shootTall("relatorios-$tab") { NightscoutReportsContent(points, RLimits(), 14, {}, {}, {}, initialTab = i) }
        }
        shoot("relatorios-carregando") { NightscoutReportsContent(null, RLimits(), 14, {}, {}, {}) }
        shoot("relatorios-vazio") { NightscoutReportsContent(emptyList(), RLimits(), 7, {}, {}, {}) }
    }

    // ── Cuidador ──
    @Test fun cuidador() {
        fun item(id: String, name: String, iAmFollower: Boolean) = CaregiverItem(
            CaregiverLinkViewDto(id, "p$id", "paciente@exemplo.com", null, "f$id", "seguidor@exemplo.com", null, "accepted", "patient"),
            name, "p$id", iAmFollower
        )
        fun content(ui: CaregiverUiState) = @Composable { CaregiverContent(ui, {}, { _, _ -> }, {}, { _, _ -> }, {}, { _, _ -> }, {}) }
        shoot("cuidador-carregando") { content(CaregiverUiState(loading = true))() }
        shoot("cuidador-erro") { content(CaregiverUiState(loading = false, error = UiText.Raw("Sem conexão com o servidor")))() }
        shoot("cuidador-vazio") { content(CaregiverUiState(loading = false))() }
        shootTall("cuidador") {
            content(CaregiverUiState(
                loading = false,
                invitesReceived = listOf(item("1", "maria.eduarda.albuquerque@exemplo.com.br", true), item("2", "João Pedro", false)),
                invitesSent = listOf(item("3", "ana@exemplo.com", false)),
                following = listOf(item("4", "Lucas", true)),
                followers = listOf(item("5", "Mãe", false), item("6", "Dra. Beatriz Nogueira", false))
            ))()
        }
    }

    // ── Atualizações, Início e janela flutuante ──
    @Test fun atualizacoes() {
        val latest = UpdatePreferences.KnownLatest(486600, "1.9.0", 31_500_000, 28, security = true)
        fun content(ui: UpdatesUi) = @Composable { UpdatesContent(ui, TimeFormat.H24, UpdatesActions(), onBack = {}) }
        val base = UpdatesUi(installedName = "1.8.1", installedCode = 486520, lastCheckMs = now - hour)
        shoot("atualizacoes-em-dia") { content(base.copy(checkMessage = CheckMessage.UP_TO_DATE))() }
        shoot("atualizacoes-disponivel") { content(base.copy(available = latest))() }
        shoot("atualizacoes-baixando") { content(base.copy(available = latest, install = UpdateInstaller.State.Downloading(12_000_000, 31_500_000)))() }
        shoot("atualizacoes-permissao") { content(base.copy(available = latest, install = UpdateInstaller.State.NeedsInstallPermission))() }
        shoot("atualizacoes-falhou") {
            content(base.copy(available = latest, install = UpdateInstaller.State.Failed(UpdateInstaller.FailReason.HASH_MISMATCH),
                lostPermissions = setOf("android.permission.POST_NOTIFICATIONS")))()
        }
        shoot("atualizacoes-sem-servidor") { content(base.copy(checkMessage = CheckMessage.NO_SERVER, localOnly = true))() }
    }

    @Test fun inicioEFlutuante() {
        shoot("ajustes-inicio") { HomeSettingsContent(true, false, {}, {}, {}) }
        shoot("flutuante-sem-permissao") { FloatingSettingsContent(FloatingConfig(), false, {}, {}, {}) }
        shootTall("flutuante") { FloatingSettingsContent(FloatingConfig(enabled = true, locked = true), true, {}, {}, {}) }
    }
}
