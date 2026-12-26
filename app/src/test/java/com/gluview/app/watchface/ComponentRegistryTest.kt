package com.gluview.app.watchface

import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.nightscout.AapsStatus
import com.gluview.app.ui.screen.watchface.SHORT_LABELS
import com.gluview.app.ui.screen.watchface.WatchFaceRuntimeData
import com.gluview.app.util.GlucoseUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Regressão da troca do enum WatchFaceComponentType pelo registro ComponentKind/ComponentRegistry
 * (achado P3 do plano 06_watchfaces_v2_arquitetura.md) + os componentes de texto novos (seção 4
 * do pedido original: segundos, mês, ano, unidade, horário/idade da leitura, faixa de meta,
 * alertas hipo/hiper, texto fixo).
 */
class ComponentRegistryTest {

    private val allIds = setOf(
        "time_hms", "time_hm", "seconds",
        "date_dm", "date_dmy", "date_ymd", "date_md", "month", "year", "weekday",
        "glucose_current", "glucose_delta", "glucose_unit",
        "last_reading_time", "reading_age", "target_range", "hipo_alert", "hiper_alert",
        "fixed_text", "sensor_life", "phone_battery",
        "glucose_chart", "sensor_connected",
        // Bomba pelo AndroidAPS — ver comentário em ComponentKind.kt acima de freshAaps.
        "insulin_iob", "insulin_basal_rate", "insulin_last_bolus",
        "insulin_reservoir", "insulin_pump_battery", "insulin_pump_connected"
    )

    private fun runtimeWith(
        reading: GlucoseReading? = null,
        hipo: Float = 70f,
        hiper: Float = 180f,
        batteryPercent: Int = 0,
        unit: GlucoseUnit = GlucoseUnit.MG_DL,
        nowMs: Long = 0L
    ) = WatchFaceRuntimeData(
        nowMs = nowMs, reading = reading, graphReadings = emptyList(),
        sensorStatus = SibionicsSensorStatus(), hipo = hipo, hiper = hiper,
        batteryPercent = batteryPercent, unit = unit
    )

    private fun reading(sgv: Double, delta: Int = 0, minutesAgo: Int = 0, epochMs: Long = 0L) = GlucoseReading(
        sgvMgDl = sgv, direction = "flat", arrow = "→", timestamp = "", zone = GlucoseZone.NORMAL,
        delta = delta, isStale = false, minutesAgo = minutesAgo, epochMs = epochMs
    )

    private fun component(kind: ComponentKind, customText: String? = null) = WatchFaceComponent(
        typeId = kind.id, variation = 1, label = kind.label,
        x = 0f, y = 0f, width = 100f, height = 40f, color = 0xFFFFFFFFL, font = "Sans",
        customText = customText
    )

    @Test
    fun `todos os ids continuam registrados, incluindo os 10 componentes de texto novos`() {
        assertEquals(allIds, ComponentRegistry.all.map { it.id }.toSet())
    }

    // Auditoria 28: o estilo "labelled" desenhava a 1ª palavra do nome interno em pt em qualquer idioma.
    @Test
    fun `estilo labelled usa o rotulo curto do idioma e, sem ele, o rotulo gravado`() {
        assertEquals(allIds, SHORT_LABELS.keys)
        val c = component(GlucoseCurrentKind).copy(label = "Glicemia atual V7", styleTag = "labelled")
        val es = WatchFaceWords(shortLabels = mapOf("glucose_current" to "Glucosa"))
        assertEquals(listOf("Glucosa", "120"), labelledText(c, "120", es).lines())
        assertEquals(listOf("Glicemia", "120"), labelledText(c, "120", WatchFaceWords()).lines())
    }

    @Test
    fun `byId encontra cada kind pelo proprio id`() {
        ComponentRegistry.all.forEach { kind ->
            assertSame(kind, ComponentRegistry.byId(kind.id))
        }
    }

    @Test
    fun `byId com id desconhecido cai em TimeHmKind (mesmo fallback do antigo fromId)`() {
        assertSame(TimeHmKind, ComponentRegistry.byId("id_que_nao_existe"))
    }

    @Test
    fun `baseSize bate com as formulas antigas do WatchFaceComponentLibrary`() {
        assertEquals(SizeF(184f, 54f), TimeHmsKind.baseSize(1))
        assertEquals(SizeF(220f, 54f), TimeHmsKind.baseSize(10))
        assertEquals(SizeF(154f, 62f), TimeHmKind.baseSize(1))
        assertEquals(SizeF(133f, 38f), DateDmKind.baseSize(1))
        assertEquals(SizeF(133f, 38f), DateDmyKind.baseSize(1))
        assertEquals(SizeF(133f, 38f), DateYmdKind.baseSize(1))
        assertEquals(SizeF(133f, 38f), DateMdKind.baseSize(1))
        assertEquals(SizeF(133f, 38f), WeekdayKind.baseSize(1))
        assertEquals(SizeF(234f, 92f), GlucoseChartKind.baseSize(1))
        assertEquals(SizeF(155f, 70f), GlucoseCurrentKind.baseSize(1))
        assertEquals(SizeF(200f, 70f), GlucoseCurrentKind.baseSize(10))
        assertEquals(SizeF(133f, 34f), GlucoseDeltaKind.baseSize(1))
        assertEquals(SizeF(133f, 42f), SensorConnectedKind.baseSize(1))
        assertEquals(SizeF(163f, 42f), SensorLifeKind.baseSize(1))
    }

    @Test
    fun `WatchFaceComponentLibrary gera 10 definicoes por kind registrado`() {
        assertEquals(ComponentRegistry.all.size * 10, WatchFaceComponentLibrary.definitions.size)
    }

    @Test
    fun `definitionsFor filtra corretamente por kind`() {
        val defs = WatchFaceComponentLibrary.definitionsFor(GlucoseChartKind)
        assertEquals(10, defs.size)
        assertTrue(defs.all { it.kind === GlucoseChartKind })
    }

    @Test
    fun `PhoneBatteryKind formata o texto como porcentagem`() {
        val runtime = runtimeWith(batteryPercent = 42)
        assertEquals("42%", PhoneBatteryKind.textFor(component(PhoneBatteryKind), runtime))
    }

    @Test
    fun `GlucoseUnitKind mostra o rotulo da unidade configurada`() {
        assertEquals("mg/dL", GlucoseUnitKind.textFor(component(GlucoseUnitKind), runtimeWith(unit = GlucoseUnit.MG_DL)))
        assertEquals("mmol/L", GlucoseUnitKind.textFor(component(GlucoseUnitKind), runtimeWith(unit = GlucoseUnit.MMOL_L)))
    }

    @Test
    fun `TargetRangeKind formata hipo-hiper`() {
        val runtime = runtimeWith(hipo = 70f, hiper = 180f)
        assertEquals("70-180", TargetRangeKind.textFor(component(TargetRangeKind), runtime))
    }

    @Test
    fun `ReadingAgeKind mostra agora ou ha X min`() {
        assertEquals("agora", ReadingAgeKind.textFor(component(ReadingAgeKind), runtimeWith(reading = reading(100.0, minutesAgo = 0))))
        assertEquals("há 7min", ReadingAgeKind.textFor(component(ReadingAgeKind), runtimeWith(reading = reading(100.0, minutesAgo = 7))))
        assertEquals("--", ReadingAgeKind.textFor(component(ReadingAgeKind), runtimeWith(reading = null)))
    }

    @Test
    fun `HipoAlertKind so aparece abaixo do limiar`() {
        val runtime = runtimeWith(hipo = 70f, reading = reading(65.0))
        assertEquals("⚠ Baixo", HipoAlertKind.textFor(component(HipoAlertKind), runtime))
        assertEquals("", HipoAlertKind.textFor(component(HipoAlertKind), runtimeWith(hipo = 70f, reading = reading(75.0))))
        assertEquals("", HipoAlertKind.textFor(component(HipoAlertKind), runtimeWith(reading = null)))
        assertEquals("no limite exato", "⚠ Baixo", HipoAlertKind.textFor(component(HipoAlertKind), runtimeWith(hipo = 70f, reading = reading(70.0))))
        assertEquals("sem sinal", "", HipoAlertKind.textFor(component(HipoAlertKind), runtimeWith(hipo = 70f, reading = reading(65.0).copy(isStale = true))))
    }

    @Test
    fun `HiperAlertKind so aparece acima do limiar`() {
        val runtime = runtimeWith(hiper = 180f, reading = reading(210.0))
        assertEquals("⚠ Alto", HiperAlertKind.textFor(component(HiperAlertKind), runtime))
        assertEquals("", HiperAlertKind.textFor(component(HiperAlertKind), runtimeWith(hiper = 180f, reading = reading(150.0))))
    }

    @Test
    fun `FixedTextKind mostra o customText do componente ou um padrao`() {
        val runtime = runtimeWith()
        assertEquals("Feliz aniversário!", FixedTextKind.textFor(component(FixedTextKind, customText = "Feliz aniversário!"), runtime))
        assertEquals("Texto", FixedTextKind.textFor(component(FixedTextKind), runtime))
    }

    @Test
    fun `LastReadingTimeKind usa epochMs quando presente`() {
        val runtime = runtimeWith(reading = reading(100.0, epochMs = 1_700_000_000_000L))
        // Só confere que não cai no fallback "--" quando há leitura.
        assertTrue(LastReadingTimeKind.textFor(component(LastReadingTimeKind), runtime) != "--")
        assertEquals("--", LastReadingTimeKind.textFor(component(LastReadingTimeKind), runtimeWith(reading = null)))
    }

    // Bomba pelo AndroidAPS: sem estado (integração desligada), "--" e "Bomba OFF".
    @Test
    fun `componentes de bomba sem estado do AAPS mostram fallback`() {
        val runtime = runtimeWith()
        assertEquals("--", InsulinIobKind.textFor(component(InsulinIobKind), runtime))
        assertEquals("--", InsulinBasalRateKind.textFor(component(InsulinBasalRateKind), runtime))
        assertEquals("--", InsulinLastBolusKind.textFor(component(InsulinLastBolusKind), runtime))
        assertEquals("--", InsulinReservoirKind.textFor(component(InsulinReservoirKind), runtime))
        assertEquals("--", InsulinPumpBatteryKind.textFor(component(InsulinPumpBatteryKind), runtime))
        assertEquals("Bomba OFF", InsulinPumpConnectedKind.statusText(runtime))
        assertEquals(0xFFFF5252L, InsulinPumpConnectedKind.statusColor(component(InsulinPumpConnectedKind), runtime))
    }

    private fun aaps(atMs: Long, suspended: Boolean = false, temp: Double? = null) = AapsStatus(
        atMs = atMs, device = "AndroidAPS", reservoirU = 112.4, pumpBatteryPct = 64, pumpStatus = "Normal",
        suspended = suspended, iob = 1.234, basalIob = null, cob = 20.0, tempBasalRate = temp, tempBasalMin = null,
        eventualBg = null, loopAtMs = null, enacted = false, reason = null, uploaderBatteryPct = null, baseBasal = 0.85
    )

    private fun f(pattern: String, v: Double) = String.format(Locale.getDefault(), pattern, v)

    @Test
    fun `componentes de bomba mostram o estado recente do AAPS e o ultimo bolus`() {
        val now = 10_000_000L
        val runtime = runtimeWith(nowMs = now).copy(aaps = aaps(now - 5 * 60_000L, temp = 1.5), lastBolusU = 2.0)
        assertEquals(f("%.2f U", 1.234), InsulinIobKind.textFor(component(InsulinIobKind), runtime))
        // A basal temporária, quando houver, vale mais que a do perfil.
        assertEquals(f("%.2f U/h", 1.5), InsulinBasalRateKind.textFor(component(InsulinBasalRateKind), runtime))
        assertEquals(f("%.2f U/h", 0.85), InsulinBasalRateKind.textFor(component(InsulinBasalRateKind),
            runtime.copy(aaps = aaps(now, temp = null))))
        assertEquals(f("%.1f U", 2.0), InsulinLastBolusKind.textFor(component(InsulinLastBolusKind), runtime))
        assertEquals(f("%.0f U", 112.4), InsulinReservoirKind.textFor(component(InsulinReservoirKind), runtime))
        assertEquals("64%", InsulinPumpBatteryKind.textFor(component(InsulinPumpBatteryKind), runtime))
        assertEquals("Bomba ON", InsulinPumpConnectedKind.statusText(runtime))
        assertEquals(0xFFFFFFFFL, InsulinPumpConnectedKind.statusColor(component(InsulinPumpConnectedKind), runtime))
    }

    @Test
    fun `estado do AAPS velho ou bomba suspensa nao aparecem como se fossem de agora`() {
        val now = 10_000_000L
        val old = runtimeWith(nowMs = now).copy(aaps = aaps(now - 16 * 60_000L))
        assertEquals("--", InsulinIobKind.textFor(component(InsulinIobKind), old))
        assertEquals("--", InsulinReservoirKind.textFor(component(InsulinReservoirKind), old))
        assertEquals("Bomba OFF", InsulinPumpConnectedKind.statusText(old))
        val suspended = runtimeWith(nowMs = now).copy(aaps = aaps(now, suspended = true))
        assertEquals("Bomba OFF", InsulinPumpConnectedKind.statusText(suspended))
    }
}
