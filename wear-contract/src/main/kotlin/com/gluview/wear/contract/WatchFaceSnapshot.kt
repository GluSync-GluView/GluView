package com.gluview.wear.contract

import java.util.Locale
import kotlin.math.abs

/** Faixa da glicemia, calculada no celular com os limites do usuário (espelha o GlucoseZone do :app). */
enum class SnapshotZone {
    URGENT_LOW, LOW, NORMAL, HIGH, URGENT_HIGH, QUICK_DROP;

    companion object {
        /** Direção de queda rápida no formato da rede (↓↓). */
        const val FAST_DROP = "DoubleDown"

        /**
         * Mesma regra do GlucoseThresholds.classify do :app (limites inclusivos, a baixa antes da seta):
         * usada pelo relógio quando ele mesmo busca a leitura na nuvem (plano B), para nunca
         * divergir da cor que o celular daria ao mesmo valor.
         */
        fun classify(sgvMgdl: Int, urgentLow: Int, low: Int, high: Int, urgentHigh: Int, direction: String = ""): SnapshotZone = when {
            sgvMgdl <= urgentLow -> URGENT_LOW
            sgvMgdl <= low -> LOW
            direction == FAST_DROP -> QUICK_DROP
            sgvMgdl >= urgentHigh -> URGENT_HIGH
            sgvMgdl >= high -> HIGH
            else -> NORMAL
        }
    }
}

enum class SnapshotUnit { MG_DL, MMOL_L }

/** De onde o relógio recebeu a leitura — mostrado no tile ("via celular" / "via nuvem"). */
enum class SnapshotSource { PHONE, CLOUD }

/**
 * Leitura enviada do celular ao relógio em [WearPaths.READING] — o contrato de rede entre os dois.
 *
 * Valores sempre em mg/dL (inteiros); a conversão para mmol/L acontece só na hora de mostrar,
 * com o mesmo fator 18 do :app (util/GlucoseUnit). [measuredAtMs] é a hora da MEDIÇÃO, não a do
 * envio: é dela que sai a regra de dado velho, avaliada no relógio pelo relógio do próprio relógio
 * — o celular pode simplesmente parar de mandar, e aí ninguém avisaria que o valor envelheceu.
 */
data class WatchFaceSnapshot(
    val sgvMgdl: Int,
    val deltaMgdl: Int?,
    val direction: String,
    val measuredAtMs: Long,
    val zone: SnapshotZone,
    val urgentLowMgdl: Int,
    val lowMgdl: Int,
    val highMgdl: Int,
    val urgentHighMgdl: Int,
    val unit: SnapshotUnit,
    val use24h: Boolean,
    val source: SnapshotSource,
    val staleAfterMin: Int = DEFAULT_STALE_AFTER_MIN,
    // Opcionais (visor do relógio, componentes "sensor" e "bateria do celular"): só o celular sabe.
    // null = não veio (celular antigo ou leitura buscada na nuvem) → o relógio mostra "--".
    /** Início do sensor atual (epoch ms), para "Sensor 5d". */
    val sensorStartMs: Long? = null,
    /** O celular está conectado ao sensor agora ("Sensor ON/OFF"). */
    val sensorConnected: Boolean? = null,
    /** Bateria do celular (0–100). */
    val phoneBatteryPct: Int? = null,
    /** "LO"/"HI": o sensor não mediu um número; [sgvMgdl] é só o valor de apoio (39/401). */
    val rangeMark: String? = null,
    /** De quem é ([WearOwner]); null = celular antigo. */
    val owner: String? = null,
    /** Nome da pessoa acompanhada (modo seguidor), para o relógio dizer de quem é; null = de quem usa. */
    val subject: String? = null,
) {
    /**
     * O que o relógio guarda ao receber esta leitura tendo [current]. A do celular pode chegar atrasada, depois de a
     * nuvem já ter trazido uma mais nova: aí fica a mais nova, com os limites e a unidade que o celular mandou agora.
     */
    fun over(current: WatchFaceSnapshot?, nowMs: Long): WatchFaceSnapshot {
        if (current == null || current.source != SnapshotSource.CLOUD || source != SnapshotSource.PHONE) return this
        if (current.measuredAtMs <= measuredAtMs || current.measuredAtMs > nowMs + FUTURE_TOLERANCE_MS || current.owner != owner) return this
        return copy(sgvMgdl = current.sgvMgdl, deltaMgdl = current.deltaMgdl, direction = current.direction,
            measuredAtMs = current.measuredAtMs, rangeMark = current.rangeMark, source = SnapshotSource.CLOUD,
            zone = SnapshotZone.classify(current.sgvMgdl, urgentLowMgdl, lowMgdl, highMgdl, urgentHighMgdl, current.direction))
    }

    /** Dias de uso do sensor, ou null se o início não veio. */
    fun sensorAgeDays(nowMs: Long): Int? =
        sensorStartMs?.takeIf { it in 1..nowMs }?.let { ((nowMs - it) / 86_400_000L).toInt() }

    /** Velho = medição há mais de [staleAfterMin] min, ou no futuro além de 5 min (relógio errado). */
    fun isStale(nowMs: Long): Boolean {
        val age = nowMs - measuredAtMs
        return age > staleAfterMin * 60_000L || age < -FUTURE_TOLERANCE_MS
    }

    /** Valor para tela; [PLACEHOLDER] quando velho — dado velho nunca aparece como valor atual. */
    fun displayValue(nowMs: Long, locale: Locale = Locale.getDefault()): String =
        if (isStale(nowMs)) PLACEHOLDER else rangeMark ?: formatGlucose(sgvMgdl, unit, locale)

    /** Seta de tendência; vazia quando velho (uma seta sobre "--" daria a falsa ideia de dado vivo). */
    fun arrow(nowMs: Long): String = if (isStale(nowMs)) "" else arrowFor(direction)

    /** Delta com sinal ("+3", "-0,4", "0"); vazio quando velho ou sem leitura anterior. */
    fun deltaText(nowMs: Long, locale: Locale = Locale.getDefault()): String {
        val d = deltaMgdl ?: return ""
        if (isStale(nowMs)) return ""
        return when (unit) {
            SnapshotUnit.MG_DL -> if (d > 0) "+$d" else d.toString()
            SnapshotUnit.MMOL_L -> {
                if (d == 0) return "0"
                val text = String.format(locale, "%.1f", abs(d) / MMOL_FACTOR)
                (if (d > 0) "+" else "-") + text
            }
        }
    }

    /** Minutos desde a medição (para "há X min" ou para depuração); nunca negativo. */
    fun ageMinutes(nowMs: Long): Int = ((nowMs - measuredAtMs).coerceAtLeast(0) / 60_000L).toInt()

    /** Serializa para o DataMap (o :app copia cada par chave/valor para o DataMap do Data Layer). */
    fun toMap(): Map<String, Any> = buildMap {
        put(K_VERSION, VERSION)
        put(K_SGV, sgvMgdl)
        deltaMgdl?.let { put(K_DELTA, it) }
        put(K_DIRECTION, direction)
        put(K_MEASURED_AT, measuredAtMs)
        put(K_ZONE, zone.name)
        put(K_URGENT_LOW, urgentLowMgdl)
        put(K_LOW, lowMgdl)
        put(K_HIGH, highMgdl)
        put(K_URGENT_HIGH, urgentHighMgdl)
        put(K_UNIT, unit.name)
        put(K_USE_24H, use24h)
        put(K_SOURCE, source.name)
        put(K_STALE_AFTER, staleAfterMin)
        sensorStartMs?.let { put(K_SENSOR_START, it) }
        sensorConnected?.let { put(K_SENSOR_ON, it) }
        phoneBatteryPct?.let { put(K_PHONE_BATTERY, it) }
        rangeMark?.let { put(K_RANGE_MARK, it) }
        owner?.let { put(WearOwner.KEY, it) }
        subject?.let { put(K_SUBJECT, it) }
    }

    companion object {
        const val VERSION = 1
        const val DEFAULT_STALE_AFTER_MIN = 15
        const val PLACEHOLDER = "--"
        const val MMOL_FACTOR = 18.0
        private const val FUTURE_TOLERANCE_MS = 5 * 60_000L

        // Faixa fisicamente plausível de um sensor; fora disso o dado é tratado como corrompido.
        private const val SGV_MIN = 20
        private const val SGV_MAX = 600

        const val K_VERSION = "v"
        const val K_SGV = "sgv"
        const val K_DELTA = "delta"
        const val K_DIRECTION = "direction"
        const val K_MEASURED_AT = "measuredAt"
        const val K_ZONE = "zone"
        const val K_URGENT_LOW = "urgentLow"
        const val K_LOW = "low"
        const val K_HIGH = "high"
        const val K_URGENT_HIGH = "urgentHigh"
        const val K_UNIT = "unit"
        const val K_USE_24H = "use24h"
        const val K_SOURCE = "source"
        const val K_STALE_AFTER = "staleAfterMin"
        const val K_SENSOR_START = "sensorStart"
        const val K_SENSOR_ON = "sensorOn"
        const val K_PHONE_BATTERY = "phoneBattery"
        const val K_RANGE_MARK = "rangeMark"
        const val K_SUBJECT = "subject"
        private const val SUBJECT_MAX = 40
        private val RANGE_MARKS = setOf("LO", "HI")

        /**
         * Lê o que veio do Data Layer. Qualquer campo faltando, de tipo errado ou fora de faixa →
         * null, e o relógio mostra [PLACEHOLDER]: na dúvida, nenhum número em vez de um número errado.
         * Versão maior que a conhecida também é recusada (formato que este relógio não entende).
         */
        fun fromMap(map: Map<String, Any?>): WatchFaceSnapshot? {
            val version = map[K_VERSION] as? Int ?: return null
            if (version > VERSION) return null
            val sgv = map[K_SGV] as? Int ?: return null
            if (sgv !in SGV_MIN..SGV_MAX) return null
            val measuredAt = (map[K_MEASURED_AT] as? Number)?.toLong() ?: return null
            if (measuredAt <= 0) return null
            val urgentLow = map[K_URGENT_LOW] as? Int ?: return null
            val low = map[K_LOW] as? Int ?: return null
            val high = map[K_HIGH] as? Int ?: return null
            val urgentHigh = map[K_URGENT_HIGH] as? Int ?: return null
            if (!(urgentLow < low && low < high && high < urgentHigh)) return null
            return WatchFaceSnapshot(
                sgvMgdl = sgv,
                deltaMgdl = map[K_DELTA] as? Int,
                direction = map[K_DIRECTION] as? String ?: "NONE",
                measuredAtMs = measuredAt,
                zone = enumOrNull<SnapshotZone>(map[K_ZONE]) ?: return null,
                urgentLowMgdl = urgentLow,
                lowMgdl = low,
                highMgdl = high,
                urgentHighMgdl = urgentHigh,
                unit = enumOrNull<SnapshotUnit>(map[K_UNIT]) ?: SnapshotUnit.MG_DL,
                use24h = map[K_USE_24H] as? Boolean ?: true,
                source = enumOrNull<SnapshotSource>(map[K_SOURCE]) ?: SnapshotSource.PHONE,
                staleAfterMin = (map[K_STALE_AFTER] as? Int)?.takeIf { it in 1..120 } ?: DEFAULT_STALE_AFTER_MIN,
                // Opcionais: inválido vira null (nunca derruba a leitura inteira).
                sensorStartMs = (map[K_SENSOR_START] as? Number)?.toLong()?.takeIf { it > 0 },
                sensorConnected = map[K_SENSOR_ON] as? Boolean,
                phoneBatteryPct = (map[K_PHONE_BATTERY] as? Int)?.takeIf { it in 0..100 },
                rangeMark = (map[K_RANGE_MARK] as? String)?.takeIf { it in RANGE_MARKS },
                owner = WearOwner.parse(map[WearOwner.KEY]),
                subject = (map[K_SUBJECT] as? String)?.trim()?.take(SUBJECT_MAX)?.ifEmpty { null },
            )
        }

        fun formatGlucose(mgdl: Int, unit: SnapshotUnit, locale: Locale = Locale.getDefault()): String =
            when (unit) {
                SnapshotUnit.MG_DL -> mgdl.toString()
                SnapshotUnit.MMOL_L -> String.format(locale, "%.1f", mgdl / MMOL_FACTOR)
            }

        /** Mesmas setas do Nightscout (direction.js), para o relógio bater com os outros apps. */
        fun arrowFor(direction: String): String = when (direction) {
            "DoubleUp" -> "⇈"
            "SingleUp" -> "↑"
            "FortyFiveUp" -> "↗"
            "Flat" -> "→"
            "FortyFiveDown" -> "↘"
            "SingleDown" -> "↓"
            "DoubleDown" -> "⇊"
            else -> ""
        }

        /**
         * A direção chega ora como nome do Nightscout ("Flat"), ora como a seta ("→", "↓↓"). O contrato usa sempre o
         * nome: sem isto a leitura da nuvem ficava sem seta e sem a faixa de queda rápida.
         */
        fun directionName(raw: String): String = when (raw.trim().lowercase(Locale.ROOT)) {
            "doubleup", "↑↑", "⇈" -> "DoubleUp"
            "singleup", "↑" -> "SingleUp"
            "fortyfiveup", "↗" -> "FortyFiveUp"
            "flat", "→" -> "Flat"
            "fortyfivedown", "↘" -> "FortyFiveDown"
            "singledown", "↓" -> "SingleDown"
            "doubledown", "↓↓", "⇊" -> "DoubleDown"
            else -> "NONE"
        }

        /** Valor de apoio com que os sensores dizem "abaixo" (39) e "acima" (401) do que medem. */
        const val LO_MGDL = 39
        const val HI_MGDL = 401

        private inline fun <reified E : Enum<E>> enumOrNull(value: Any?): E? =
            (value as? String)?.let { name -> enumValues<E>().firstOrNull { it.name == name } }
    }
}
