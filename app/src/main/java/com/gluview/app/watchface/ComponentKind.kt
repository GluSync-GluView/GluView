package com.gluview.app.watchface

import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.ui.screen.watchface.WatchFaceRuntimeData
import com.gluview.app.util.epochMsToTimeOfDay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de tipos de componente — substitui o antigo `enum class WatchFaceComponentType`
 * (achado P3 do plano 06_watchfaces_v2_arquitetura.md: enum fechado exigia tocar 4 arquivos pra
 * adicionar um tipo novo). Um [ComponentKind] novo, do tipo [TextComponentKind], não exige
 * nenhuma mudança em WatchFaceRenderer/WatchFaceDesignGenerator/WatchFaceComponentLibrary — só
 * registrar em [ComponentRegistry.all]. Só tipos com desenho de verdade (não-texto), como o
 * gráfico, continuam exigindo código específico por renderer — isso é inerente (desenhar um
 * gráfico não dá pra generalizar em uma interface), não uma limitação da arquitetura.
 *
 * `sealed interface` nos 3 papéis (texto/gráfico/status) mantém o `when` de despacho exaustivo
 * (o compilador garante que os 3 casos são tratados), mas cada papel é livremente implementável
 * por quantos `object` quiser — só os 3 papéis em si são fechados, não os tipos concretos.
 */
data class SizeF(val width: Float, val height: Float)

sealed interface ComponentKind {
    val id: String
    val label: String
    /** Mostra a glicemia (ou algo tirado dela): parado na pulseira, passa por valor de agora. */
    val showsGlucose: Boolean get() = false
    fun baseSize(variation: Int): SizeF
}

fun WatchFaceDesign.showsGlucose(): Boolean = components.any { ComponentRegistry.byId(it.typeId).showsGlucose }

/**
 * A maioria dos tipos: um texto formatado a partir do runtime (e, quando o tipo precisar, do
 * próprio componente — ex.: FixedTextKind lê `component.customText`). Novo tipo = um object novo
 * aqui, registrado em [ComponentRegistry.all].
 */
interface TextComponentKind : ComponentKind {
    fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String
}

/** Tipos com desenho próprio (não é texto) — hoje só o gráfico de glicemia. */
interface ChartComponentKind : ComponentKind

/** Texto + cor derivados de um estado (não só formatação) — hoje só o status do sensor. */
interface StatusComponentKind : ComponentKind {
    fun statusText(runtime: WatchFaceRuntimeData): String
    fun statusColor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): Long
}

private fun now(runtime: WatchFaceRuntimeData) = Date(runtime.nowMs)
private fun locale() = Locale.getDefault()

/**
 * Palavras desenhadas no visor, já no idioma do app (o app monta com os recursos; ver
 * `watchFaceWords()` em WatchFaceLabels.kt). O padrão em português serve ao compiler-cli, que roda
 * em JVM puro, sem recursos do Android. "Sensor ON/OFF" e "Sensor 3d" são iguais nos três idiomas.
 */
data class WatchFaceWords(
    val now: String = "agora",
    /** Formato com um inteiro (minutos): "há %1$dmin". */
    val minutesAgo: String = "há %1\$dmin",
    val low: String = "⚠ Baixo",
    val high: String = "⚠ Alto",
    /** Texto fixo ainda sem texto escolhido. */
    val placeholderText: String = "Texto",
    val pumpOff: String = "Bomba OFF",
    val pumpOn: String = "Bomba ON",
    /**
     * Rótulo curto de cada componente (typeId → "Glicemia") para o estilo "labelled". Vazio = a
     * primeira palavra do rótulo gravado no visor, como era antes (compiler-cli).
     */
    val shortLabels: Map<String, String> = emptyMap()
)

/**
 * Texto do estilo "labelled": rótulo curto em cima, valor embaixo. Até a auditoria 28 o rótulo era a
 * primeira palavra do nome interno em português ("Hora,", "Variacao", "Grafico"), em qualquer idioma.
 */
fun labelledText(component: WatchFaceComponent, text: String, words: WatchFaceWords): String =
    "${words.shortLabels[component.typeId] ?: component.label.substringBefore(" ")}\n$text"

private const val NO_VALUE = "--"

private fun ageMinutes(reading: GlucoseReading, nowMs: Long): Int =
    if (reading.epochMs > 0L) ((nowMs - reading.epochMs) / 60_000L).toInt().coerceAtLeast(0) else reading.minutesAgo

/** A leitura que ainda vale; passado o tempo de "sem sinal", o visor mostra "--" e não o número velho. */
private fun freshReading(runtime: WatchFaceRuntimeData): GlucoseReading? =
    runtime.reading?.takeUnless { it.isStale || ageMinutes(it, runtime.nowMs) >= runtime.noSignalMin }

/** "há Xmin" / "agora" — usado por ReadingAgeKind. */
private fun ageText(minutesAgo: Int, words: WatchFaceWords): String = when {
    minutesAgo <= 0 -> words.now
    else -> String.format(Locale.ROOT, words.minutesAgo, minutesAgo)
}

object TimeHmsKind : TextComponentKind {
    override val id = "time_hms"
    override val label = "Hora, minuto e segundo"
    override fun baseSize(variation: Int) = SizeF(180f + variation * 4f, 54f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("HH:mm:ss", locale()).format(now(runtime))
}

object TimeHmKind : TextComponentKind {
    override val id = "time_hm"
    override val label = "Hora e minuto"
    override fun baseSize(variation: Int) = SizeF(150f + variation * 4f, 62f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("HH:mm", locale()).format(now(runtime))
}

object SecondsKind : TextComponentKind {
    override val id = "seconds"
    override val label = "Segundos"
    override fun baseSize(variation: Int) = SizeF(60f + variation * 2f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("ss", locale()).format(now(runtime))
}

object DateDmKind : TextComponentKind {
    override val id = "date_dm"
    override val label = "Dia/Mes"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 38f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("dd/MM", locale()).format(now(runtime))
}

object DateDmyKind : TextComponentKind {
    override val id = "date_dmy"
    override val label = "Dia/Mes/Ano"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 38f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("dd/MM/yyyy", locale()).format(now(runtime))
}

object DateYmdKind : TextComponentKind {
    override val id = "date_ymd"
    override val label = "Ano/Mes/Dia"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 38f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("yyyy/MM/dd", locale()).format(now(runtime))
}

object DateMdKind : TextComponentKind {
    override val id = "date_md"
    override val label = "Mes/Dia"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 38f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("MM/dd", locale()).format(now(runtime))
}

object MonthKind : TextComponentKind {
    override val id = "month"
    override val label = "Mes"
    override fun baseSize(variation: Int) = SizeF(70f + variation * 2f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("MM", locale()).format(now(runtime))
}

object YearKind : TextComponentKind {
    override val id = "year"
    override val label = "Ano"
    override fun baseSize(variation: Int) = SizeF(90f + variation * 2f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("yyyy", locale()).format(now(runtime))
}

object WeekdayKind : TextComponentKind {
    override val id = "weekday"
    override val label = "Dia da semana"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 38f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData) =
        SimpleDateFormat("EEEE", locale()).format(now(runtime)).replaceFirstChar { it.titlecase(locale()) }
}

object GlucoseCurrentKind : TextComponentKind {
    override val id = "glucose_current"
    override val showsGlucose = true
    override val label = "Glicemia atual"
    override fun baseSize(variation: Int) = SizeF(150f + variation * 5f, 70f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        freshReading(runtime)?.let { r -> with(runtime.unit) { r.valueText() } + " ${r.arrow}" } ?: NO_VALUE
}

object GlucoseDeltaKind : TextComponentKind {
    override val id = "glucose_delta"
    override val showsGlucose = true
    override val label = "Variacao (delta)"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        runtime.reading?.let { deltaText(it, runtime) } ?: NO_VALUE
}

object GlucoseUnitKind : TextComponentKind {
    override val id = "glucose_unit"
    override val label = "Unidade de glicemia"
    override fun baseSize(variation: Int) = SizeF(90f + variation * 2f, 28f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        runtime.unit.label
}

object LastReadingTimeKind : TextComponentKind {
    override val id = "last_reading_time"
    override val showsGlucose = true
    override val label = "Horario da ultima leitura"
    override fun baseSize(variation: Int) = SizeF(120f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String {
        val reading = runtime.reading ?: return "--"
        val measuredAtMs = if (reading.epochMs > 0L) reading.epochMs else runtime.nowMs - reading.minutesAgo * 60_000L
        return epochMsToTimeOfDay(measuredAtMs, runtime.timeFormat)
    }
}

object ReadingAgeKind : TextComponentKind {
    override val id = "reading_age"
    override val showsGlucose = true
    override val label = "Idade da leitura"
    override fun baseSize(variation: Int) = SizeF(110f + variation * 3f, 32f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String {
        val reading = freshReading(runtime) ?: return NO_VALUE
        return ageText(ageMinutes(reading, runtime.nowMs), runtime.words)
    }
}

object TargetRangeKind : TextComponentKind {
    override val id = "target_range"
    override val label = "Faixa de meta"
    override fun baseSize(variation: Int) = SizeF(110f + variation * 3f, 32f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        with(runtime.unit) { "${runtime.hipo.toDouble().toDisplay()}-${runtime.hiper.toDouble().toDisplay()}" }
}

object HipoAlertKind : TextComponentKind {
    override val id = "hipo_alert"
    override val showsGlucose = true
    override val label = "Alerta de hipoglicemia"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String {
        val r = freshReading(runtime) ?: return ""
        // A faixa da leitura, a mesma da cor e do alarme: no limite exato já é baixa.
        return if (r.zone == GlucoseZone.LOW || r.zone == GlucoseZone.URGENT_LOW || r.sgvMgDl <= runtime.hipo) runtime.words.low else ""
    }
}

object HiperAlertKind : TextComponentKind {
    override val id = "hiper_alert"
    override val showsGlucose = true
    override val label = "Alerta de hiperglicemia"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String {
        val r = freshReading(runtime) ?: return ""
        return if (r.sgvMgDl >= runtime.hiper) runtime.words.high else ""
    }
}

object FixedTextKind : TextComponentKind {
    override val id = "fixed_text"
    override val label = "Texto fixo"
    override fun baseSize(variation: Int) = SizeF(120f + variation * 4f, 36f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        component.customText ?: runtime.words.placeholderText
}

object SensorLifeKind : TextComponentKind {
    override val id = "sensor_life"
    override val label = "Tempo de vida do sensor"
    override fun baseSize(variation: Int) = SizeF(160f + variation * 3f, 42f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        runtime.sensorStatus.ageDays(runtime.nowMs)?.let { "Sensor ${it}d" } ?: "Sensor --"
}

object PhoneBatteryKind : TextComponentKind {
    override val id = "phone_battery"
    override val label = "Bateria do celular"
    override fun baseSize(variation: Int) = SizeF(120f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String = "${runtime.batteryPercent}%"
}

object GlucoseChartKind : ChartComponentKind {
    override val id = "glucose_chart"
    override val showsGlucose = true
    override val label = "Grafico de glicemia"
    override fun baseSize(variation: Int) = SizeF(230f + variation * 4f, 92f)
}

object SensorConnectedKind : StatusComponentKind {
    override val id = "sensor_connected"
    override val label = "Sensor conectado"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 42f)
    override fun statusText(runtime: WatchFaceRuntimeData): String =
        if (runtime.sensorStatus.connected) "Sensor ON" else "Sensor OFF"
    override fun statusColor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): Long =
        if (runtime.sensorStatus.connected) component.color else 0xFFFF5252L
}

// ── Bomba de insulina (pelo AndroidAPS) ──────────────────────────────────────────────────────────
// O GluView não fala com bomba: estes componentes mostram o que o AndroidAPS mandou ao celular
// (estado em [WatchFaceRuntimeData.aaps], a aba AAPS) e o último bolus do diário. Sem a integração,
// sem estado ou com estado de mais de 15 min, mostram "--"/desligado — nunca um número inventado
// nem um número velho como se fosse de agora. O visor Wear OS compilado (WFF) não recebe esse dado
// e continua com "--" (ver WffCompiler).

/** Estado do AAPS ainda valendo (até 15 min, o mesmo limite do aviso vermelho da Home e da aba). */
internal fun freshAaps(runtime: WatchFaceRuntimeData): com.gluview.app.nightscout.AapsStatus? =
    runtime.aaps?.takeIf { runtime.nowMs - it.atMs <= AAPS_FRESH_MS }

private const val AAPS_FRESH_MS = 15 * 60_000L

private fun units(v: Double, decimals: Int, unit: String) = String.format(locale(), "%.${decimals}f $unit", v)

object InsulinIobKind : TextComponentKind {
    override val id = "insulin_iob"
    override val label = "Insulina ativa (IOB)"
    override fun baseSize(variation: Int) = SizeF(120f + variation * 3f, 40f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        freshAaps(runtime)?.iob?.let { units(it, 2, "U") } ?: "--"
}

object InsulinBasalRateKind : TextComponentKind {
    override val id = "insulin_basal_rate"
    override val label = "Taxa basal atual"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        freshAaps(runtime)?.let { it.tempBasalRate ?: it.baseBasal }?.let { units(it, 2, "U/h") } ?: "--"
}

object InsulinLastBolusKind : TextComponentKind {
    override val id = "insulin_last_bolus"
    override val label = "Último bolus"
    override fun baseSize(variation: Int) = SizeF(120f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        runtime.lastBolusU?.let { units(it, 1, "U") } ?: "--"
}

object InsulinReservoirKind : TextComponentKind {
    override val id = "insulin_reservoir"
    override val label = "Reservatório restante"
    override fun baseSize(variation: Int) = SizeF(140f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        freshAaps(runtime)?.reservoirU?.let { units(it, 0, "U") } ?: "--"
}

object InsulinPumpBatteryKind : TextComponentKind {
    override val id = "insulin_pump_battery"
    override val label = "Bateria da bomba"
    override fun baseSize(variation: Int) = SizeF(120f + variation * 3f, 34f)
    override fun textFor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): String =
        freshAaps(runtime)?.pumpBatteryPct?.let { "$it%" } ?: "--"
}

/** "Bomba ON" = o AAPS mandou estado há até 15 min e a bomba não está suspensa. */
object InsulinPumpConnectedKind : StatusComponentKind {
    override val id = "insulin_pump_connected"
    override val label = "Bomba conectada"
    override fun baseSize(variation: Int) = SizeF(130f + variation * 3f, 42f)
    private fun on(runtime: WatchFaceRuntimeData) = freshAaps(runtime)?.let { !it.suspended } ?: false
    override fun statusText(runtime: WatchFaceRuntimeData): String =
        if (on(runtime)) runtime.words.pumpOn else runtime.words.pumpOff
    override fun statusColor(component: WatchFaceComponent, runtime: WatchFaceRuntimeData): Long =
        if (on(runtime)) component.color else 0xFFFF5252L
}

/** "+3 · 14:32" — usado só por [GlucoseDeltaKind]; antes duplicado em WatchFaceRenderer.kt e WatchFaceDesignGenerator.kt. */
private fun deltaText(reading: GlucoseReading, runtime: WatchFaceRuntimeData): String {
    val delta = freshReading(runtime)?.let { with(runtime.unit) { it.sgvMgDl.deltaToDisplay(it.delta) } } ?: NO_VALUE
    val measuredAtMs = if (reading.epochMs > 0L) reading.epochMs else runtime.nowMs - reading.minutesAgo * 60_000L
    return "$delta · ${epochMsToTimeOfDay(measuredAtMs, runtime.timeFormat)}"
}

object ComponentRegistry {
    val all: List<ComponentKind> = listOf(
        TimeHmsKind, TimeHmKind, SecondsKind,
        DateDmKind, DateDmyKind, DateYmdKind, DateMdKind, MonthKind, YearKind, WeekdayKind,
        GlucoseCurrentKind, GlucoseDeltaKind, GlucoseUnitKind,
        LastReadingTimeKind, ReadingAgeKind, TargetRangeKind, HipoAlertKind, HiperAlertKind,
        FixedTextKind, SensorLifeKind, PhoneBatteryKind,
        GlucoseChartKind,
        SensorConnectedKind,
        // Bomba pelo AndroidAPS — ver comentário acima de freshAaps.
        InsulinIobKind, InsulinBasalRateKind, InsulinLastBolusKind,
        InsulinReservoirKind, InsulinPumpBatteryKind, InsulinPumpConnectedKind
    )

    private val byIdMap: Map<String, ComponentKind> = all.associateBy { it.id }

    /** Mesmo fallback do antigo WatchFaceComponentType.fromId(): id desconhecido cai em "hora e minuto". */
    fun byId(id: String): ComponentKind = byIdMap[id] ?: TimeHmKind
}
