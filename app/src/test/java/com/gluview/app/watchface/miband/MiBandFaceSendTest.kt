package com.gluview.app.watchface.miband

import android.Manifest
import android.app.Application
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import com.gluview.app.ui.screen.watchface.WatchFaceMessageAction
import com.gluview.app.ui.screen.watchface.WatchFaceRuntimeData
import com.gluview.app.ui.screen.watchface.toMessage
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.watchface.ComponentKind
import com.gluview.app.watchface.GlucoseCurrentKind
import com.gluview.app.watchface.GlucoseDeltaKind
import com.gluview.app.watchface.HipoAlertKind
import com.gluview.app.watchface.ReadingAgeKind
import com.gluview.app.watchface.TargetRangeKind
import com.gluview.app.watchface.TextComponentKind
import com.gluview.app.watchface.TimeHmKind
import com.gluview.app.watchface.WatchFaceComponent
import com.gluview.app.watchface.WatchFaceDesign
import com.gluview.app.watchface.WearableCatalog
import com.gluview.app.watchface.apply.ApplyResult
import com.gluview.app.watchface.apply.MiBand5WatchFaceApplier
import com.gluview.app.watchface.apply.MiBand6WatchFaceApplier
import com.gluview.app.wearables.HuamiBandLink
import com.gluview.app.wearables.huami.HuamiLegacyModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** O visor da Mi Band 5/6 é uma imagem parada: o que vai nela, quando vai de novo e quando não pode ir. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiBandFaceSendTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var band: FakeUploader
    private lateinit var pusher: MiBandWatchFacePusher
    /** Meio-dia de ontem: de dia vale o intervalo curto, e o relógio do teste anda sem passar da hora de verdade. */
    private val t0 = LocalDate.now().minusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var now = t0
    private val min = 60_000L

    private class FakeUploader(app: Application) : MiBandUploader(app, HuamiBandLink()) {
        val sent = mutableListOf<Pair<HuamiProfile, ByteArray>>()
        var ok = true
        override suspend fun connectAndUpload(mac: String, key: ByteArray, fw: ByteArray, logger: (String) -> Unit, profile: HuamiProfile): Boolean {
            sent += profile to fw
            return ok
        }
    }

    @Before fun setUp() = runBlocking<Unit> {
        Locale.setDefault(Locale("pt", "BR"))
        FakeAndroidKeyStore.install()
        store = ReadingStore(tmp.root)
        shadowOf(store.context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        store.prefs.saveMiBandPairing("AA:BB:CC:DD:EE:FF", "0123456789abcdef0123456789abcdef")
        band = FakeUploader(store.context)
        pusher = MiBandWatchFacePusher(store.context, store.prefs, store.repo, band, SibionicsStatusHolder()) { now }
        measured(104.0, t0)
    }
    @After fun tearDown() = store.close()

    private fun reading(sgv: Double, at: Long, delta: Int = 3, stale: Boolean = false, mark: SensorRangeMark? = null) = GlucoseReading(
        sgvMgDl = sgv, direction = "→", arrow = "→", timestamp = "", zone = GlucoseZone.NORMAL, delta = delta, isStale = stale,
        minutesAgo = 0, epochMs = at, rangeMark = mark)
    private fun measured(sgv: Double, at: Long) = store.repo.updateReading(reading(sgv, at))

    private fun face(wearable: String, vararg kinds: ComponentKind) = WatchFaceDesign(wearable = WearableCatalog.find(wearable), components = kinds.map { component(it) })
    private fun component(kind: ComponentKind) = WatchFaceComponent(typeId = kind.id, variation = 1, label = kind.label,
        x = 0f, y = 0f, width = 100f, height = 40f, color = 0xFFFFFFFFL, font = "Sans")

    private suspend fun apply(design: WatchFaceDesign): ApplyResult =
        (if (design.wearable.id == "mi_band_5") MiBand5WatchFaceApplier(store.context, store.prefs, pusher)
        else MiBand6WatchFaceApplier(store.context, store.prefs, pusher)).apply(design)

    @Test fun `sem envio automatico, visor com glicemia e recusado`() = runBlocking {
        for (wearable in listOf("mi_band_5", "mi_band_6")) {
            val result = apply(face(wearable, TimeHmKind, GlucoseCurrentKind))
            assertTrue("$wearable: $result", result is ApplyResult.NeedsSetup)
            assertEquals("explica e leva ao ajuste", WatchFaceMessageAction.SETUP_MIBAND, result.toMessage().action)
        }
        assertEquals("nada foi para a pulseira", 0, band.sent.size)
        assertEquals("sem glicemia pode ir uma vez só", ApplyResult.Success, apply(face("mi_band_6", TimeHmKind)))
    }

    @Test fun `cada pulseira recebe o visor pelo protocolo dela`() = runBlocking {
        apply(face("mi_band_5", TimeHmKind)); apply(face("mi_band_6", TimeHmKind))
        assertEquals(listOf(HuamiLegacyModel.MI_BAND_5, HuamiLegacyModel.MI_BAND_6), band.sent.map { it.first.model })
    }

    @Test fun `a cada nova medicao manda uma vez por medicao`() = runBlocking {
        store.prefs.saveMiBandAutoSend(true); store.prefs.saveMiBandUpdateEveryReading(true)
        repeat(4) { pusher.maybeAutoSend() }
        assertEquals("a mesma medição não vai de novo", 1, band.sent.size)
        measured(108.0, t0 + 60_000)
        repeat(2) { pusher.maybeAutoSend() }
        assertEquals(2, band.sent.size)
    }

    @Test fun `o visor desenhado acompanha a leitura e vira tracos quando ela vence`() = runBlocking {
        store.prefs.saveMiBandAutoSend(true)
        assertEquals(ApplyResult.Success, apply(face("mi_band_5", TimeHmKind, GlucoseCurrentKind)))
        val first = band.sent.single().second
        pusher.maybeAutoSend(); assertEquals("a leitura já está lá", 1, band.sent.size)
        now = t0 + 6 * min; measured(180.0, now); pusher.maybeAutoSend()
        assertEquals(HuamiLegacyModel.MI_BAND_5, band.sent[1].first.model)
        assertEquals("o mesmo visor, com outro número", first.size, band.sent[1].second.size)
        assertFalse(first.contentEquals(band.sent[1].second))
        // A pulseira fica com o intervalo longo da noite: vencer não espera por ele.
        store.prefs.saveMiBandSchedule(180, 180, 0, 0)
        now += 19 * min; pusher.maybeAutoSend(); assertEquals("ainda vale", 2, band.sent.size)
        now += min; repeat(3) { pusher.maybeSendStaleRefresh(20); now += min }
        assertEquals("uma vez só, com --", 3, band.sent.size)
        // O botão manual traz o visor padrão de volta, e é ele que o automático passa a manter.
        assertTrue(pusher.send { }); assertEquals("", store.prefs.miBandDrawnFace.first())
        assertEquals(HuamiLegacyModel.MI_BAND_6, band.sent.last().first.model)
    }

    @Test fun `fora do modo a cada medicao respeita o intervalo, e a falha tambem`() = runBlocking {
        store.prefs.saveMiBandAutoSend(true)
        pusher.maybeAutoSend(); assertEquals(1, band.sent.size)
        now += min; measured(110.0, now); pusher.maybeAutoSend(); assertEquals("5 min de dia ou 30 à noite", 1, band.sent.size)
        now += 30 * min; measured(111.0, now); band.ok = false; pusher.maybeAutoSend(); assertEquals(2, band.sent.size)
        store.prefs.saveMiBandUpdateEveryReading(true)
        pusher.maybeAutoSend(); assertEquals("a que falhou espera o intervalo", 2, band.sent.size)
        now += 30 * min; band.ok = true; pusher.maybeAutoSend(); assertEquals(3, band.sent.size)
    }

    @Test fun `visor sem glicemia nao e trocado, e ligar o automatico traz o padrao`() = runBlocking {
        store.prefs.saveMiBandAutoSend(true); store.prefs.saveMiBandUpdateEveryReading(true)
        apply(face("mi_band_6", TimeHmKind)); pusher.maybeAutoSend()
        assertEquals(1, band.sent.size)
        pusher.dropFaceWithoutGlucose(); pusher.maybeAutoSend()
        assertEquals(2, band.sent.size)
    }

    @Test fun `trocou de pulseira, o visor desenhado da outra nao vai`() = runBlocking {
        store.prefs.saveMiBandAutoSend(true); store.prefs.saveMiBandUpdateEveryReading(true)
        apply(face("mi_band_5", GlucoseCurrentKind))
        store.prefs.saveMiBandPairing("AA:BB:CC:DD:EE:00", "0123456789abcdef0123456789abcdef")
        now += min; measured(120.0, now); pusher.maybeAutoSend()
        assertEquals("o visor padrão do modelo escolhido", HuamiLegacyModel.MI_BAND_6, band.sent.last().first.model)
    }

    @Test fun `quem sai da conta leva o numero da pulseira, e a falha se repete no intervalo`() = runBlocking {
        store.prefs.saveMiBandAutoSend(true)
        store.prefs.saveBaseUrl("https://exemplo"); store.prefs.saveUserEmail("a@x"); store.prefs.saveTokens("acesso", "renovacao", Long.MAX_VALUE)
        pusher.maybeAutoSend(); assertEquals(1, band.sent.size)
        pusher.blankIfOwed(); assertEquals("ninguém saiu", 1, band.sent.size)
        store.prefs.markBandsToBlank(); store.prefs.clearSession(); store.repo.clearCurrentReadingCache()
        now += 30 * min; band.ok = false; pusher.blankIfOwed(); assertEquals(2, band.sent.size)
        now += min; band.ok = true; pusher.blankIfOwed(); assertEquals("espera o intervalo", 2, band.sent.size)
        now += 30 * min; pusher.blankIfOwed(); assertEquals(3, band.sent.size)
        assertFalse("sem o número", band.sent[0].second.contentEquals(band.sent[2].second))
        now += 30 * min; pusher.blankIfOwed(); assertEquals("uma vez só", 3, band.sent.size)
    }

    private fun text(kind: TextComponentKind, r: GlucoseReading?, unit: GlucoseUnit = GlucoseUnit.MG_DL) = kind.textFor(component(kind),
        WatchFaceRuntimeData(nowMs = t0, reading = r, graphReadings = emptyList(), sensorStatus = SibionicsSensorStatus(), unit = unit))

    @Test fun `valor, variacao e meta seguem a unidade, e LO nao vira numero`() {
        val r = reading(104.0, t0, delta = -9)
        assertEquals("104 →", text(GlucoseCurrentKind, r))
        assertEquals("5,8 →", text(GlucoseCurrentKind, r, GlucoseUnit.MMOL_L))
        assertEquals("-0,5", text(GlucoseDeltaKind, r, GlucoseUnit.MMOL_L).substringBefore(" "))
        assertEquals("3,9-10,0", text(TargetRangeKind, r, GlucoseUnit.MMOL_L))
        assertEquals("LO →", text(GlucoseCurrentKind, reading(39.0, t0, mark = SensorRangeMark.LO)))
    }

    @Test fun `leitura vencida vira tracos`() {
        val old = reading(60.0, t0 - 40 * 60_000L, stale = true)
        assertEquals("--", text(GlucoseCurrentKind, old))
        assertEquals("--", text(GlucoseDeltaKind, old).substringBefore(" "))
        assertEquals("--", text(ReadingAgeKind, old))
        assertEquals("sem alerta de baixa por valor velho", "", text(HipoAlertKind, old))
    }
}
